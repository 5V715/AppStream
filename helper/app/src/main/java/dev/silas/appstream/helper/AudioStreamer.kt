package dev.silas.appstream.helper

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder

/**
 * Captures everything the phone plays, as 48 kHz stereo 16-bit PCM in 20 ms packets. While this
 * runs Android routes playback into the capture instead of the speaker, so the phone is silent;
 * when it stops, sound returns to the phone. The shell uid may use REMOTE_SUBMIX, apps may not.
 *
 * PCM rather than AAC: 1.5 Mbit/s is small next to the video, there is no codec delay, and the
 * browser can play it on a plain http page, where WebCodecs and AudioWorklet are unavailable.
 */
class AudioStreamer(private val ctx: Context, private val out: (ByteArray) -> Unit) {
    @Volatile private var thread: Thread? = null
    val running get() = thread != null

    // Android keeps one volume per output. The capture route has its own, usually very low; it is set
    // to full (the viewer turns it down at the computer). The speaker's setting must stay as it was.
    private val am by lazy { FakeContext(ctx).getSystemService(AudioManager::class.java) }
    private var phoneVolume = -1
    private fun fullVolume() = try {
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
    } catch (t: Throwable) { Log.e("  sound: could not raise the stream volume: $t") }
    private fun restoreVolume() = try {
        if (phoneVolume >= 0 && am.getStreamVolume(AudioManager.STREAM_MUSIC) != phoneVolume)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, phoneVolume, 0)
        Log.i("  sound: phone volume $phoneVolume, now ${am.getStreamVolume(AudioManager.STREAM_MUSIC)}")
    } catch (t: Throwable) { Log.e("  sound: could not check the phone volume: $t") }

    @SuppressLint("MissingPermission")
    fun start() {
        if (thread != null) return
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder().setContext(FakeContext(ctx))
            .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
            .setAudioFormat(format).setBufferSizeInBytes(maxOf(min, PACKET) * 4).build()
        phoneVolume = try { am.getStreamVolume(AudioManager.STREAM_MUSIC) } catch (_: Throwable) { -1 }
        try {
            rec.startRecording()
            check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "recording did not start" }
        } catch (t: Throwable) { rec.release(); throw t }
        lateinit var me: Thread
        me = Thread {
            var silent = 0
            try {
                Thread.sleep(300)        // until playback has moved over to this route
                fullVolume()
                while (thread === me) {
                    val buf = ByteArray(PACKET)
                    val n = rec.read(buf, 0, PACKET, AudioRecord.READ_BLOCKING)
                    if (n < 0) { Log.e("  sound capture ended: error $n"); break }
                    // Nothing playing: send no packets, apart from a short tail.
                    silent = if (buf.all { it.toInt() == 0 }) silent + 1 else 0
                    if (n == PACKET && silent <= 10) out(buf)
                }
            } finally {
                try { rec.stop() } catch (_: IllegalStateException) {}
                rec.release()
                Thread.sleep(500)
                if (thread === me || thread == null) restoreVolume()
                if (thread === me) thread = null
            }
        }.apply { name = "audio"; isDaemon = true }
        thread = me
        me.start()
    }

    fun stop() { thread = null }

    companion object { const val RATE = 48_000; const val PACKET = RATE / 50 * 4 }
}
