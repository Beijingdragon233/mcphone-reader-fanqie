import com.mcphone.audio.api.DecodedAudio;
import com.mcphone.audio.api.McphoneAudioApi;

import java.nio.file.Files;
import java.nio.file.Path;

/** 用 mcphone-audio 解我们产出的 Ogg Opus，看时长与响度是否正常。 */
public final class AudioLibProbe {

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        byte[] data = Files.readAllBytes(file);
        System.out.println("文件 " + data.length + " 字节");
        System.out.println("detectFormat = " + McphoneAudioApi.detectFormat(data, "ogg"));
        try {
            DecodedAudio decoded = McphoneAudioApi.decode(data, "ogg");
            byte[] pcm = decoded.pcm16Le();
            int rate = Math.round(decoded.toJavaAudioFormat().getSampleRate());
            int channels = decoded.toJavaAudioFormat().getChannels();
            long frames = pcm.length / (channels * 2);
            System.out.println("解码成功：" + decoded.sourceFormat()
                    + "，" + rate + "Hz，" + channels + " 声道，"
                    + String.format("%.1f", frames / (double) rate) + " 秒，PCM " + pcm.length + " 字节");
            long peak = 0;
            double sum = 0;
            int n = pcm.length / 2;
            int silentRuns = 0;
            int run = 0;
            for (int i = 0; i < n; i++) {
                short v = (short) (((pcm[i * 2 + 1] & 0xFF) << 8) | (pcm[i * 2] & 0xFF));
                peak = Math.max(peak, Math.abs(v));
                sum += (double) v * v;
                if (Math.abs(v) < 8) {
                    run++;
                } else {
                    if (run > rate / 2) {
                        silentRuns++;
                    }
                    run = 0;
                }
            }
            System.out.println("峰值 " + peak + " / 32767，RMS " + String.format("%.0f", Math.sqrt(sum / Math.max(1, n)))
                    + "，超过 0.5 秒的静音段 " + silentRuns + " 处");
        } catch (Throwable t) {
            System.out.println("解码失败：" + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }
}

