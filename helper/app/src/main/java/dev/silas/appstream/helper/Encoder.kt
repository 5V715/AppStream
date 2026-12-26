package dev.silas.appstream.helper

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer

/**
 * H.264 encoder whose input Surface is handed to the virtual display, so the display's
 * composited output is encoded directly. Emits Annex-B access units; keyframes are prefixed
 * with the SPS/PPS (CODEC_CONFIG) so late browser joiners and the WebCodecs decoder can
 * (re)configure. Low-latency leaning: 1s GOP, CBR, realtime priority.
 */
class Encoder(
    private val width: Int,
    private val height: Int,
    bitRate: Int,
    frameRate: Int,
) {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val inputSurface: Surface
    private val thread = HandlerThread("encoder").apply { start() }
    private val handler = Handler(thread.looper)
    private var csd = ByteArray(0)
    private var onFrame: ((Boolean, Long, ByteArray) -> Unit)? = null
    private var frameCount = 0

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            // Best-effort low latency; ignored by encoders that don't support it.
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
        }
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, index: Int) {}
            override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val buf: ByteBuffer = c.getOutputBuffer(index) ?: return
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val bytes = ByteArray(info.size); buf.get(bytes)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    csd = bytes
                    Log.i("  encoder: got codec config (SPS/PPS, ${bytes.size}B)")
                } else {
                    val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    val payload = if (key) csd + bytes else bytes
                    frameCount++
                    if (key || frameCount <= 3 || frameCount % 120 == 0)
                        Log.i("  encoder frame #$frameCount key=$key bytes=${payload.size}")
                    onFrame?.invoke(key, info.presentationTimeUs, payload)
                }
                c.releaseOutputBuffer(index, false)
            }
            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                Log.e("encoder error: ${e.message}")
            }
            override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) {}
        }, handler)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
    }

    fun frames(): Int = frameCount

    fun start(onFrame: (Boolean, Long, ByteArray) -> Unit) {
        this.onFrame = onFrame
        codec.start()
    }

    /** Ask the encoder for an immediate keyframe (e.g. when a new browser connects). */
    fun requestKeyFrame() {
        try {
            val p = android.os.Bundle()
            p.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            codec.setParameters(p)
            Log.i("  requested sync frame")
        } catch (t: Throwable) { Log.e("  requestKeyFrame failed: ${t.message}") }
    }

    fun stop() {
        try { codec.stop() } catch (_: Throwable) {}
        try { codec.release() } catch (_: Throwable) {}
        try { inputSurface.release() } catch (_: Throwable) {}
        thread.quitSafely()
    }
}
