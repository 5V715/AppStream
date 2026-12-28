package dev.silas.appstream.helper

import fi.iki.elonen.NanoWSD
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Serves the browser client and streams H.264 over a WebSocket on "/stream", both behind the login.
 *
 * Server -> client (binary): [1 byte type: 1=key,2=delta][int64 BE pts µs][Annex-B payload],
 *                            or [3][int64 0][48 kHz stereo s16le PCM].
 * Client -> server (text):
 *   "<action>,<xNorm>,<yNorm>"  pointer: action 0=down 1=up 2=move, coords 0..1 of the display.
 *   "t,<chars>"                 type literal text (everything after the first comma).
 *   "k,<keycode>"               inject an Android keyevent (Backspace, Enter, arrows, …).
 */
class WsServer(
    port: Int,
    private val gate: LoginGate,
    private val onInput: (action: Int, xNorm: Float, yNorm: Float) -> Unit,
    private val onKey: (isText: Boolean, value: String) -> Unit,
    private val onClientConnect: () -> Unit,
) : NanoWSD(port) {

    private val clients = HashSet<FrameSocket>()          // guarded by itself, like gop
    private val gop = ArrayList<ByteArray>()              // latest keyframe and what followed it
    private val jmuxer = WsServer::class.java.classLoader!!.getResourceAsStream("web/jmuxer.min.js")!!.readBytes()

    fun startSafely() {
        start(60_000, false)
        // A viewer who only watches sends nothing; the browser's automatic pong keeps the socket alive.
        Thread {
            while (true) {
                Thread.sleep(20_000)
                synchronized(clients) { clients.toList() }.forEach { try { it.ping(ByteArray(1)) } catch (_: IOException) {} }
            }
        }.apply { isDaemon = true }.start()
    }

    // ---- HTTP ----

    private fun authorized(s: IHTTPSession) = gate.valid(s.cookies.read(COOKIE))

    private fun reply(status: Response.IStatus, type: String, body: String): Response =
        newFixedLengthResponse(status, type, body).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("X-Frame-Options", "DENY")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("Content-Security-Policy",
                "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; " +
                    "connect-src 'self' ws:; media-src blob:; form-action 'self'; base-uri 'none'")
        }

    override fun serve(session: IHTTPSession): Response {
        if (!isWebsocketRequested(session)) return serveHttp(session)
        val sameOrigin = session.headers["origin"]?.substringAfter("://") == session.headers["host"]
        if (session.uri != "/stream" || !sameOrigin || !authorized(session))
            return reply(Response.Status.UNAUTHORIZED, "text/plain", "login required")
        return super.serve(session)
    }

    override fun serveHttp(session: IHTTPSession): Response = when {
        session.uri == "/login" && session.method == Method.POST -> login(session)
        session.uri == "/session" ->
            if (authorized(session)) reply(Response.Status.OK, "text/plain", "ok")
            else reply(Response.Status.UNAUTHORIZED, "text/plain", "login required")
        !authorized(session) -> reply(Response.Status.OK, "text/html; charset=utf-8", BrowserPage.login(""))
        session.uri == "/jmuxer.js" ->
            newFixedLengthResponse(Response.Status.OK, "text/javascript", jmuxer.inputStream(), jmuxer.size.toLong())
        session.uri == "/" -> reply(Response.Status.OK, "text/html; charset=utf-8", BrowserPage.HTML)
        else -> reply(Response.Status.NOT_FOUND, "text/plain", "not found")
    }

    private fun login(s: IHTTPSession): Response {
        val length = s.headers["content-length"]?.toIntOrNull() ?: -1
        if (length !in 0..200) return reply(Response.Status.BAD_REQUEST, "text/plain", "bad request")
        s.parseBody(HashMap())
        val code = s.parms["code"].orEmpty().filter { it.isDigit() }
        fun again(status: Response.IStatus, msg: String) = reply(status, "text/html; charset=utf-8", BrowserPage.login(msg))
        return when (val r = gate.login(code)) {
            is LoginGate.Result.Ok -> {
                Log.i("  browser logged in from ${s.remoteIpAddress}")
                dropAll()      // one viewer at a time
                reply(Response.Status.REDIRECT_SEE_OTHER, "text/plain", "").apply {
                    addHeader("Location", "/")
                    addHeader("Set-Cookie", "$COOKIE=${r.session}; Path=/; HttpOnly; SameSite=Strict")
                }
            }
            LoginGate.Result.Wrong -> {
                Log.i("  wrong login code from ${s.remoteIpAddress}")
                again(Response.Status.UNAUTHORIZED, "That code didn't work. Each code works once and changes every minute.")
            }
            is LoginGate.Result.Wait -> again(Response.Status.UNAUTHORIZED, "Too many wrong codes. Try again in ${r.seconds} seconds.")
        }
    }

    /** One viewer at a time; 1008 tells the page not to reconnect by itself. */
    private fun dropAll(except: FrameSocket? = null) {
        val old = synchronized(clients) { clients.filter { it !== except }.also { clients.removeAll(it.toSet()) } }
        old.forEach { try { it.close(WebSocketFrame.CloseCode.PolicyViolation, "opened elsewhere", false) } catch (_: IOException) {} }
    }

    // ---- stream ----

    override fun openWebSocket(handshake: IHTTPSession): WebSocket = FrameSocket(handshake)

    fun broadcastFrame(key: Boolean, ptsUs: Long, payload: ByteArray) {
        val bytes = ByteBuffer.allocate(9 + payload.size).put((if (key) 1 else 2).toByte()).putLong(ptsUs).put(payload).array()
        synchronized(clients) {
            if (key) gop.clear()
            if (key || gop.isNotEmpty()) gop.add(bytes)
            if (gop.size > 600) gop.clear()               // no keyframe for long: start over at the next
            for (c in clients) {
                if (!c.ready) { if (key) c.ready = true else continue }   // decoding starts at a keyframe
                try { c.send(bytes) } catch (_: IOException) {}
            }
        }
    }

    fun viewers(): Int = synchronized(clients) { clients.size }

    fun broadcastAudio(pcm: ByteArray) {
        val bytes = ByteBuffer.allocate(9 + pcm.size).put(3).putLong(0).put(pcm).array()
        synchronized(clients) { for (c in clients) try { c.send(bytes) } catch (_: IOException) {} }
    }

    inner class FrameSocket(private val h: IHTTPSession) : WebSocket(h) {
        @Volatile var ready = false
        override fun onOpen() {
            synchronized(clients) {
                if (!authorized(h)) return@synchronized   // someone else logged in meanwhile
                // Replay the current picture: a still screen produces no new frames to start from.
                try { gop.forEach { send(it) } } catch (_: IOException) { return@synchronized }
                ready = gop.isNotEmpty()
                clients.add(this)
            }
            dropAll(except = this)
            onClientConnect()
        }
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, remote: Boolean) {
            synchronized(clients) { clients.remove(this) }
            Log.i("  browser disconnected: $code ${reason.orEmpty()} by ${if (remote) "browser" else "server"}")
        }
        override fun onMessage(message: WebSocketFrame?) {
            if (synchronized(clients) { this !in clients }) return
            val text = message?.textPayload ?: return
            when {
                text.startsWith("t,") -> onKey(true, text.substring(2))
                text.startsWith("k,") -> onKey(false, text.substring(2))
                else -> {
                    val p = text.split(',')
                    if (p.size == 3) onInput(p[0].toIntOrNull() ?: return, p[1].toFloatOrNull() ?: return, p[2].toFloatOrNull() ?: return)
                }
            }
        }
        override fun onPong(pong: WebSocketFrame?) {}
        override fun onException(exception: IOException?) {
            synchronized(clients) { clients.remove(this) }
            Log.i("  connection error: $exception")
        }
    }

    private companion object { const val COOKIE = "appstream" }
}
