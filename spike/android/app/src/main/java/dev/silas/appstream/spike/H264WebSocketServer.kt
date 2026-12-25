package dev.silas.appstream.spike

import android.content.Context
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Collections

/**
 * Serves the one-page browser client on GET "/" and streams H.264 Annex-B access units
 * over a WebSocket on "/stream".
 *
 * Wire format of each binary WS message (little browser-side parsing):
 *   byte 0      : frame type  (1 = keyframe, 2 = delta)
 *   bytes 1..8  : presentation timestamp in microseconds, big-endian int64
 *   bytes 9..   : Annex-B payload (keyframes are prefixed with SPS/PPS so the decoder can
 *                 (re)configure and late joiners sync on the next keyframe)
 */
class H264WebSocketServer(private val ctx: Context, port: Int) : NanoWSD(port) {

    private val clients: MutableSet<FrameSocket> =
        Collections.synchronizedSet(mutableSetOf())

    fun startSafely() {
        try { start(SOCKET_READ_TIMEOUT, false) } catch (e: IOException) { Log.e("AppStreamSpike", "server", e) }
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket = FrameSocket(handshake)

    /** Non-WS requests fall through to here: serve the browser page. */
    override fun serveHttp(session: IHTTPSession): Response {
        val html = ctx.assets.open("index.html").bufferedReader().use { it.readText() }
        return newFixedLengthResponse(Response.Status.OK, "text/html", html)
    }

    fun broadcastFrame(key: Boolean, ptsUs: Long, payload: ByteArray) {
        val msg = ByteBuffer.allocate(9 + payload.size)
        msg.put(if (key) 1 else 2)
        msg.putLong(ptsUs)
        msg.put(payload)
        val bytes = msg.array()
        synchronized(clients) {
            clients.forEach { c ->
                try { c.send(bytes) } catch (_: IOException) { }
            }
        }
    }

    inner class FrameSocket(h: IHTTPSession) : WebSocket(h) {
        override fun onOpen() { clients.add(this) }
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, remote: Boolean) { clients.remove(this) }
        override fun onMessage(message: WebSocketFrame?) { /* control channel: unused in spike */ }
        override fun onPong(pong: WebSocketFrame?) { }
        override fun onException(exception: IOException?) { clients.remove(this) }
    }
}
