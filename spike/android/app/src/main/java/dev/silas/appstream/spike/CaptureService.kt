package dev.silas.appstream.spike

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import java.nio.ByteBuffer

/**
 * Foreground service that: gets the MediaProjection, routes a VirtualDisplay into a
 * MediaCodec H.264 encoder (surface input), and pushes Annex-B access units to connected
 * browsers via [H264WebSocketServer].
 *
 * Spike scope / known rough edges (fine for Phase 0, fix before anything real):
 *  - Fixed 1280x720 @ 30fps, 6 Mbps. Does not react to rotation or real display size.
 *  - Uses whatever AVC profile the device encoder defaults to; the browser derives the
 *    codec string from the SPS, so that's robust.
 *  - FLAG_SECURE content (banking, DRM video) will capture as black — expected, unavoidable
 *    without privilege.
 */
class CaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "code"
        const val EXTRA_RESULT_DATA = "data"
        const val PORT = 8080
        private const val TAG = "AppStreamSpike"
        private const val CH = "capture"
        private const val W = 1280
        private const val H = 720
        private const val BITRATE = 6_000_000
        private const val FPS = 30
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var server: H264WebSocketServer? = null
    private lateinit var encoderThread: HandlerThread
    private lateinit var encoderHandler: Handler

    /** csd (SPS+PPS, Annex-B) captured from the CODEC_CONFIG buffer; prepended to each keyframe. */
    private var csd: ByteArray = ByteArray(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()

        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (code == 0 || data == null) { stopSelf(); return START_NOT_STICKY }

        server = H264WebSocketServer(this, PORT).also { it.startSafely() }

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        projection = mp
        // Android 14+: a MediaProjection.Callback MUST be registered before createVirtualDisplay.
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { Log.i(TAG, "projection stopped"); stopSelf() }
        }, Handler(Looper.getMainLooper()))

        startEncoder()
        val dpi = resources.displayMetrics.densityDpi
        virtualDisplay = mp.createVirtualDisplay(
            "spike", W, H, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC,
            inputSurface, null, null
        )
        return START_NOT_STICKY
    }

    private fun startEncoder() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1) // 1s GOP; keyframe-prepended csd aids reconnect
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoderThread = HandlerThread("encoder").also { it.start() }
        encoderHandler = Handler(encoderThread.looper)
        enc.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, i: Int) { /* surface input, unused */ }
            override fun onOutputBufferAvailable(c: MediaCodec, i: Int, info: MediaCodec.BufferInfo) {
                val buf: ByteBuffer = c.getOutputBuffer(i) ?: return
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val bytes = ByteArray(info.size).also { buf.get(it) }
                when {
                    info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 -> csd = bytes
                    else -> {
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        val payload = if (key) csd + bytes else bytes
                        server?.broadcastFrame(key, info.presentationTimeUs, payload)
                    }
                }
                c.releaseOutputBuffer(i, false)
            }
            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { Log.e(TAG, "codec", e) }
            override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) { }
        }, encoderHandler)
        enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = enc.createInputSurface()
        enc.start()
        encoder = enc
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CH, "Capture", NotificationManager.IMPORTANCE_LOW))
        }
        val n: Notification = Notification.Builder(this, CH)
            .setContentTitle("AppStream spike")
            .setContentText("Streaming screen to browser")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    override fun onDestroy() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { encoder?.stop(); encoder?.release() } catch (_: Exception) {}
        try { inputSurface?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { server?.stop() } catch (_: Exception) {}
        if (this::encoderThread.isInitialized) encoderThread.quitSafely()
        super.onDestroy()
    }
}
