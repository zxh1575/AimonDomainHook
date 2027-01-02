package com.aimon.domainhook;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.List;

import de.robv.android.xposed.XposedHelpers;

/**
 * 本地音频 -> 玩具 BLE 播放（运行于 Aimon 进程）。
 *
 * 链路：
 *   任意 Android 可解码音频（mp3/wav/m4a/aac/ogg/amr 等）
 *   -> MediaCodec 解码并重采样为 48kHz/16bit/单声道 PCM
 *   -> 反射 Aimon 自带 Concentus OpusEncoder 编码为 20ms Opus 包（复用 DashScopeTts）
 *   -> 封装 Ogg/Opus（复用 DashScopeTts.muxOggPackets）
 *   -> SdkOggPlaybackCoordinator.enqueueSlice() / markSourceFinished()
 *   -> BLE MODEL_ID_AUDIO_FUNC 分片下发，玩具喇叭直接出声
 *
 * 完全绕过语音识别、WebSocket 与大模型，也不依赖阿里云 Key。
 */
public final class AudioPlayback {

    private static final int TARGET_RATE = 16000;
    private static final int MAX_SECONDS = 120;
    private static final String COORDINATOR = "com.aimon.toys.ai.SdkOggPlaybackCoordinator";

    private AudioPlayback() {}

    /** 解码并播放本地音频文件，返回可读结果日志 */
    public static String play(ClassLoader cl, String filePath) {
        try {
            File f = new File(filePath);
            if (!f.exists() || f.length() < 16) return "播放失败：音频文件不存在或为空";
            byte[] pcm = decodePcm(filePath);
            if (pcm == null || pcm.length < 2400) return "播放失败：未解出有效 PCM";
            List<byte[]> packets = DashScopeTts.encodeOpus(cl, pcm);
            if (packets == null || packets.isEmpty()) {
                return "播放失败：Opus 编码失败（" + DashScopeTts.lastEncodeError + "）";
            }
            byte[] ogg = DashScopeTts.muxOggPackets(packets);
            if (ogg.length == 0) return "播放失败：Ogg 封装失败";

            Object coordinator = XposedHelpers.getStaticObjectField(
                    XposedHelpers.findClass(COORDINATOR, cl), "INSTANCE");
            // 若上一段音频仍在播放，先中止旧流
            try { XposedHelpers.callMethod(coordinator, "abortStream", "aimonhook_new_play"); }
            catch (Throwable ignored) {}

            String trigger = "aimonhook_" + System.currentTimeMillis();
            int durationMs = (int) (pcm.length / 2L * 1000L / TARGET_RATE);
            XposedHelpers.callMethod(coordinator, "enqueueSlice", trigger, ogg, durationMs);
            XposedHelpers.callMethod(coordinator, "markSourceFinished", trigger);
            return "音频已下发 BLE | pcm=" + pcm.length + "B | ogg=" + ogg.length
                    + "B | 时长=" + (durationMs / 1000.0) + "s";
        } catch (Throwable t) {
            return "播放失败: " + t;
        }
    }

    /** 中止当前音频流 */
    public static String stop(ClassLoader cl) {
        try {
            Object coordinator = XposedHelpers.getStaticObjectField(
                    XposedHelpers.findClass(COORDINATOR, cl), "INSTANCE");
            XposedHelpers.callMethod(coordinator, "abortStream", "aimonhook_stop");
            return "已中止音频流";
        } catch (Throwable t) {
            return "停止失败: " + t;
        }
    }

    /** MediaCodec 解码任意音频 -> 48kHz mono 16bit LE PCM（最长 120 秒） */
    private static byte[] decodePcm(String path) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(path);
            int track = -1;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat fmt = extractor.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    break;
                }
            }
            if (track < 0) throw new IllegalStateException("文件中没有音频轨");

            extractor.selectTrack(track);
            MediaFormat fmt = extractor.getTrackFormat(track);
            int srcRate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int srcCh = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;

            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            ByteBuffer[] inBufs = codec.getInputBuffers();
            ByteBuffer[] outBufs = codec.getOutputBuffers();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int maxBytes = TARGET_RATE * 2 * MAX_SECONDS;
            boolean eos = false;

            while (!eos && pcm.size() < maxBytes) {
                int inIdx = codec.dequeueInputBuffer(10000);
                if (inIdx >= 0) {
                    ByteBuffer buf = inBufs[inIdx];
                    buf.clear();
                    int n = extractor.readSampleData(buf, 0);
                    if (n < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    } else {
                        codec.queueInputBuffer(inIdx, 0, n, extractor.getSampleTime(), 0);
                        extractor.advance();
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    ByteBuffer buf = outBufs[outIdx];
                    buf.position(info.offset);
                    buf.limit(info.offset + info.size);
                    short[] samples = new short[info.size / 2];
                    buf.asShortBuffer().get(samples);
                    resampleAppend(pcm, samples, srcRate, srcCh);
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos = true;
                } else if (outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    outBufs = codec.getOutputBuffers();
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat nf = codec.getOutputFormat();
                    srcRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    srcCh = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
            return pcm.toByteArray();
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) {}
                try { codec.release(); } catch (Throwable ignored) {}
            }
            try { extractor.release(); } catch (Throwable ignored) {}
        }
    }

    /** 线性插值重采样 + 多声道混音 -> 48kHz 单声道 16bit LE */
    private static void resampleAppend(ByteArrayOutputStream out, short[] src, int srcRate, int srcCh) {
        if (srcCh <= 0 || src.length < srcCh) return;
        int frames = src.length / srcCh;
        double ratio = (double) srcRate / TARGET_RATE;
        int outFrames = (int) Math.round(frames / ratio);
        for (int i = 0; i < outFrames; i++) {
            double pos = i * ratio;
            int f0 = (int) pos;
            int f1 = Math.min(f0 + 1, frames - 1);
            double frac = pos - f0;
            long sum0 = 0, sum1 = 0;
            for (int c = 0; c < srcCh; c++) {
                sum0 += src[f0 * srcCh + c];
                sum1 += src[f1 * srcCh + c];
            }
            double v = (sum0 / srcCh) * (1.0 - frac) + (sum1 / srcCh) * frac;
            int s = (int) Math.max(-32768, Math.min(32767, v));
            out.write(s & 0xff);
            out.write((s >> 8) & 0xff);
        }
    }
}
