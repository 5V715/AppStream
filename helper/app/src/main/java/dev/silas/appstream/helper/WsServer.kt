package dev.silas.appstream.helper

import fi.iki.elonen.NanoWSD
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Collections

/**
 * Serves the browser client on GET "/" and streams H.264 over a WebSocket on "/stream".
 *
 * Server -> client (binary): [1 byte type: 1=key,2=delta][int64 BE pts µs][Annex-B payload].
 * Client -> server (text):
 *   "<action>,<xNorm>,<yNorm>"  pointer: action 0=down 1=up 2=move, coords 0..1 of the display.
 *   "t,<chars>"                 type literal text (everything after the first comma).
 *   "k,<keycode>"               inject an Android keyevent (Backspace, Enter, arrows, …).
 */
class WsServer(
    port: Int,
    private val onInput: (action: Int, xNorm: Float, yNorm: Float) -> Unit,
    private val onKey: (isText: Boolean, value: String) -> Unit,
    private val onClientConnect: () -> Unit,
) : NanoWSD(port) {

    private val clients: MutableSet<FrameSocket> = Collections.synchronizedSet(mutableSetOf())

    fun startSafely() {
        // 0 = no read timeout: a viewer who only watches sends nothing, and the 5 s default cut them off.
        try { start(0, false) } catch (e: IOException) { Log.e("ws start failed: ${e.message}") }
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket = FrameSocket(handshake)

    override fun serveHttp(session: IHTTPSession): Response =
        newFixedLengthResponse(Response.Status.OK, "text/html", BrowserPage.HTML)

    fun broadcastFrame(key: Boolean, ptsUs: Long, payload: ByteArray) {
        val msg = ByteBuffer.allocate(9 + payload.size)
        msg.put(if (key) 1 else 2)
        msg.putLong(ptsUs)
        msg.put(payload)
        val bytes = msg.array()
        synchronized(clients) {
            for (c in clients) {
                // A browser must start decoding at a keyframe. Until this client has seen one,
                // drop deltas; on the next keyframe mark it ready and start streaming.
                if (!c.ready) { if (key) c.ready = true else continue }
                try { c.send(bytes) } catch (_: IOException) {}
            }
        }
    }

    inner class FrameSocket(h: IHTTPSession) : WebSocket(h) {
        @Volatile var ready = false
        override fun onOpen() {
            clients.add(this)
            ready = false
            onClientConnect()   // force a fresh keyframe so this client can sync
        }
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, remote: Boolean) { clients.remove(this) }
        override fun onMessage(message: WebSocketFrame?) {
            val text = message?.textPayload ?: return
            when {
                text.startsWith("t,") -> onKey(true, text.substring(2))
                text.startsWith("k,") -> onKey(false, text.substring(2))
                else -> {
                    val p = text.split(',')
                    if (p.size == 3) {
                        val a = p[0].toIntOrNull() ?: return
                        val x = p[1].toFloatOrNull() ?: return
                        val y = p[2].toFloatOrNull() ?: return
                        onInput(a, x, y)
                    }
                }
            }
        }
        override fun onPong(pong: WebSocketFrame?) {}
        override fun onException(exception: IOException?) { clients.remove(this) }
    }
}
