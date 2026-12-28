import android.media.*;
/** Plays a 1 kHz tone as ordinary media playback. Test only, never shipped. */
public class Tone {
    public static void main(String[] a) throws Exception {
        int sec = Integer.parseInt(a[0]);
        AudioTrack t = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(48000).build();
        t.play();
        short[] b = new short[9600];
        for (int k = 0, n = 0; k < sec * 10; k++) {
            for (int i = 0; i < 4800; i++, n++) b[2 * i] = b[2 * i + 1] = (short) (16000 * Math.sin(2 * Math.PI * 1000 * n / 48000));
            t.write(b, 0, b.length);
        }
        System.out.println("played, device " + (t.getRoutedDevice() == null ? null : t.getRoutedDevice().getType()));
        t.release();
    }
}
