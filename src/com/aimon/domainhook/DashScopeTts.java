package com.aimon.domainhook;

import de.robv.android.xposed.XposedBridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.net.ssl.SSLSocketFactory;

import android.util.Base64;

/**
 * 阿里云百炼 Sambert 语音合成 -> Ogg/Opus 转换器（纯 Java，无第三方依赖）。
 *
 * 链路：
 *   1) TLS WebSocket 连 wss://dashscope.aliyuncs.com/api-ws/v1/inference，
 *      run-task 带 payload.input.text，取回 48kHz/16bit/mono 裸 PCM；
 *   2) 反射调用 Aimon 进程内自带的 io.github.jaredmdobson.concentus.OpusEncoder
 *      把 PCM 按 960 samples/帧（20ms）编码为 Opus 包；
 *   3) 手写 Ogg 容器封装（OpusHead + OpusTags + Audio Pages + Ogg CRC32）；
 *   4) 输出可直接经 tts_slice 二进制帧下发给 Aimon 播放器的完整 OGG 字节。
 */
public class DashScopeTts {

    private static final String HOST = "dashscope.aliyuncs.com";
    private static final int PORT = 443;
    private static final String PATH = "/api-ws/v1/inference";
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset ISO = Charset.forName("ISO-8859-1");

    // 与 Aimon 官方 ServerSliceReceiver / AiAudioPlayer 完全一致：16kHz / mono / 960 samples(60ms) / preSkip=312
    private static final int SAMPLE_RATE = 16000;
    private static final int TTS_FETCH_RATE = 48000; // 百炼 Sambert 请求采样率
    private static final int FRAME_SAMPLES = 960;    // 60ms @16kHz
    private static final int PRE_SKIP = 312;
    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int j = 0; j < 8; j++) {
                r = ((r & 0x80000000) != 0) ? ((r << 1) ^ 0x04C11DB7) : (r << 1);
            }
            CRC_TABLE[i] = r;
        }
    }

    /** 最近一次 Opus 编码失败的异常详情，供控制日志展示 */
    static String lastEncodeError = "";

    /** 合成文本 -> Ogg/Opus 字节；失败返回 null 并记录日志 */
    public static byte[] synthesize(String apiKey, String model, String text) {
        return synthesize(null, apiKey, model, text);
    }

    /** 合成文本 -> Ogg/Opus 字节（传入 Aimon ClassLoader 以反射 Concentus） */
    public static byte[] synthesize(ClassLoader appCl, String apiKey, String model, String text) {
        if (apiKey == null || apiKey.trim().isEmpty()) return null;
        if (text == null || text.trim().isEmpty()) return null;
        if (model == null || model.trim().isEmpty()) model = "sambert-zhide-v1";
        try {
            byte[] pcm = fetchPcm(apiKey.trim(), model.trim(), text.trim());
            if (pcm == null || pcm.length < 2) {
                log("TTS 未取到 PCM 音频");
                return null;
            }
            pcm = resampleLinear(pcm, TTS_FETCH_RATE, SAMPLE_RATE);
            List<byte[]> packets = encodeOpus(appCl, pcm);
            if (packets == null || packets.isEmpty()) {
                log("TTS Opus 编码失败: " + lastEncodeError);
                return null;
            }
            byte[] ogg = muxOggPackets(packets);
            log("TTS 合成成功 | model=" + model + " | pcm=" + pcm.length + "B | ogg=" + ogg.length + "B");
            return ogg;
        } catch (Throwable t) {
            log("TTS 合成异常: " + t);
            return null;
        }
    }

    /** 连接 DashScope WebSocket 并收集二进制 PCM 载荷 */
    private static byte[] fetchPcm(String apiKey, String model, String text) throws Exception {
        SSLSocketFactory ssf = (SSLSocketFactory) SSLSocketFactory.getDefault();
        Socket socket = ssf.createSocket(HOST, PORT);
        socket.setSoTimeout(30000);
        InputStream in = socket.getInputStream();
        OutputStream out = socket.getOutputStream();
        try {
            byte[] nonce = new byte[16];
            new SecureRandom().nextBytes(nonce);
            String key = Base64.encodeToString(nonce, Base64.NO_WRAP);
            String req = "GET " + PATH + " HTTP/1.1\r\n"
                    + "Host: " + HOST + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "Authorization: Bearer " + apiKey + "\r\n\r\n";
            out.write(req.getBytes(ISO));
            out.flush();

            // 读握手响应头
            ByteArrayOutputStream hdr = new ByteArrayOutputStream();
            byte[] crlfcrlf = new byte[]{13, 10, 13, 10};
            int b;
            while ((b = in.read()) != -1) {
                hdr.write(b);
                byte[] arr = hdr.toByteArray();
                if (arr.length >= 4
                        && arr[arr.length - 4] == crlfcrlf[0]
                        && arr[arr.length - 3] == crlfcrlf[1]
                        && arr[arr.length - 2] == crlfcrlf[2]
                        && arr[arr.length - 1] == crlfcrlf[3]) break;
                if (hdr.size() > 8192) throw new IOException("TTS handshake header too large");
            }
            String header = new String(hdr.toByteArray(), ISO);
            if (!header.startsWith("HTTP/1.1 101")) {
                log("TTS 握手失败: " + header.substring(0, Math.min(200, header.length())));
                return null;
            }

            org.json.JSONObject run = new org.json.JSONObject();
            org.json.JSONObject hdrObj = new org.json.JSONObject();
            hdrObj.put("action", "run-task");
            hdrObj.put("task_id", UUID.randomUUID().toString().replace("-", ""));
            org.json.JSONObject payload = new org.json.JSONObject();
            payload.put("task_group", "audio");
            payload.put("task", "tts");
            payload.put("function", "SpeechSynthesizer");
            payload.put("model", model);
            org.json.JSONObject params = new org.json.JSONObject();
            params.put("format", "pcm");
            params.put("sample_rate", TTS_FETCH_RATE);
            payload.put("parameters", params);
            payload.put("input", new org.json.JSONObject().put("text", text));
            run.put("header", hdrObj);
            run.put("payload", payload);
            sendTextFrame(out, run.toString());

            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            while (true) {
                Frame f = readFrame(in);
                if (f == null) break;
                if (f.opcode == 0x2) {
                    pcm.write(f.payload, 0, f.payload.length);
                } else if (f.opcode == 0x1) {
                    String msg = new String(f.payload, UTF8);
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(msg);
                        String ev = o.optJSONObject("header") == null ? ""
                                : o.optJSONObject("header").optString("event", "");
                        if ("task-failed".equals(ev)) {
                            log("TTS task-failed: " + o.optJSONObject("payload"));
                            return null;
                        }
                        if ("task-finished".equals(ev)) break;
                    } catch (Throwable ignored) {}
                } else if (f.opcode == 0x8) {
                    break;
                }
            }
            return pcm.toByteArray();
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    static List<byte[]> encodeOpus(byte[] pcmBytes) {
        return encodeOpus(null, pcmBytes);
    }

    /**
     * 反射调用 Aimon 自带 Concentus OpusEncoder，把 48kHz PCM 编码为 Opus 包列表（保留每包边界）。
     * LSPosed 模块类与 Aimon 类可能不在同一 ClassLoader，必须用 Aimon 的 appClassLoader 显式加载。
     * 参数与 Aimon 自身 AiChatApi.ensureVoiceEncoder() 完全一致：48kHz / mono / OPUS_APPLICATION_VOIP。
     */
    static List<byte[]> encodeOpus(ClassLoader appCl, byte[] pcmBytes) {
        lastEncodeError = "";
        try {
            ClassLoader loader = findConcentusLoader(appCl);
            if (loader == null) {
                lastEncodeError = "找不到 Concentus 类（ClassLoader 隔离）";
                log("Opus 编码异常: " + lastEncodeError);
                return null;
            }
            Class<?> encoderCls = Class.forName("io.github.jaredmdobson.concentus.OpusEncoder", true, loader);
            Class<?> appCls = Class.forName("io.github.jaredmdobson.concentus.OpusApplication", true, loader);
            Object app = Enum.valueOf((Class<? extends Enum>) appCls, "OPUS_APPLICATION_AUDIO");
            Object encoder = encoderCls.getConstructor(int.class, int.class, appCls)
                    .newInstance(SAMPLE_RATE, 1, app);
            // 对齐 Aimon 官方 ServerSliceReceiver.initTranscoders 的编码器配置
            configureEncoder(loader, encoder);
            java.lang.reflect.Method encode = encoderCls.getMethod("encode",
                    short[].class, int.class, int.class, byte[].class, int.class, int.class);

            int totalSamples = pcmBytes.length / 2;
            int frames = (totalSamples + FRAME_SAMPLES - 1) / FRAME_SAMPLES;
            short[] pcm = new short[frames * FRAME_SAMPLES];
            for (int i = 0; i < totalSamples; i++) {
                int lo = pcmBytes[i * 2] & 0xff;
                int hi = pcmBytes[i * 2 + 1] & 0xff;
                pcm[i] = (short) ((hi << 8) | lo);
            }
            List<byte[]> packets = new ArrayList<byte[]>();
            byte[] outBuf = new byte[4000];
            for (int i = 0; i < frames; i++) {
                int n = (Integer) encode.invoke(encoder, pcm, i * FRAME_SAMPLES, FRAME_SAMPLES,
                        outBuf, 0, outBuf.length);
                if (n > 0) {
                    byte[] one = new byte[n];
                    System.arraycopy(outBuf, 0, one, 0, n);
                    packets.add(one);
                }
            }
            if (packets.isEmpty()) lastEncodeError = "编码器未输出任何包";
            return packets;
        } catch (Throwable t) {
            Throwable cause = t;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            lastEncodeError = String.valueOf(cause);
            log("Opus 编码异常: " + t + (cause != t ? " | cause=" + cause : ""));
            return null;
        }
    }

    /** 反射调用 Concentus 的调参方法，失败仅忽略，保证基础编码可用 */
    private static void configureEncoder(ClassLoader loader, Object encoder) {
        trySetEnum(loader, encoder, "setForceMode", "io.github.jaredmdobson.concentus.OpusMode", "MODE_CELT_ONLY");
        trySetEnum(loader, encoder, "setBandwidth", "io.github.jaredmdobson.concentus.OpusBandwidth", "OPUS_BANDWIDTH_WIDEBAND");
        trySetEnum(loader, encoder, "setExpertFrameDuration", "io.github.jaredmdobson.concentus.OpusFramesize", "OPUS_FRAMESIZE_10_MS");
        trySet(encoder, "setBitrate", new Class<?>[]{int.class}, new Object[]{16000});
        trySet(encoder, "setUseVBR", new Class<?>[]{boolean.class}, new Object[]{false});
        trySet(encoder, "setUseConstrainedVBR", new Class<?>[]{boolean.class}, new Object[]{false});
    }

    private static void trySetEnum(ClassLoader loader, Object encoder, String method, String enumName, String value) {
        try {
            Class<?> ec = Class.forName(enumName, true, loader);
            Object ev = Enum.valueOf((Class<? extends Enum>) ec, value);
            trySet(encoder, method, new Class<?>[]{ec}, new Object[]{ev});
        } catch (Throwable ignored) {
        }
    }

    private static void trySet(Object encoder, String method, Class<?>[] types, Object[] args) {
        try {
            encoder.getClass().getMethod(method, types).invoke(encoder, args);
        } catch (Throwable ignored) {
        }
    }

    /** 16bit 单声道 PCM 线性插值重采样 */
    private static byte[] resampleLinear(byte[] src, int fromRate, int toRate) {
        if (fromRate == toRate) return src;
        int inFrames = src.length / 2;
        if (inFrames == 0) return src;
        int outFrames = Math.max(1, (int) Math.round((double) inFrames * toRate / fromRate));
        byte[] out = new byte[outFrames * 2];
        double ratio = (double) fromRate / toRate;
        for (int i = 0; i < outFrames; i++) {
            double pos = i * ratio;
            int f0 = Math.min((int) pos, inFrames - 1);
            int f1 = Math.min(f0 + 1, inFrames - 1);
            double frac = pos - f0;
            int s0 = (short) ((src[f0 * 2 + 1] & 0xff) << 8 | (src[f0 * 2] & 0xff));
            int s1 = (short) ((src[f1 * 2 + 1] & 0xff) << 8 | (src[f1 * 2] & 0xff));
            int v = (int) Math.max(-32768, Math.min(32767, s0 * (1.0 - frac) + s1 * frac));
            out[i * 2] = (byte) (v & 0xff);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xff);
        }
        return out;
    }

    /** 依次尝试 Aimon ClassLoader、模块自身 ClassLoader、线程上下文 ClassLoader */
    private static ClassLoader findConcentusLoader(ClassLoader appCl) {
        ClassLoader[] candidates = new ClassLoader[] {
                appCl,
                DashScopeTts.class.getClassLoader(),
                Thread.currentThread().getContextClassLoader()
        };
        for (ClassLoader c : candidates) {
            if (c == null) continue;
            try {
                Class.forName("io.github.jaredmdobson.concentus.OpusEncoder", false, c);
                return c;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 将 Opus 包序列封装为标准 Ogg/Opus 容器（每帧 960 samples，granule 累加） */
    static byte[] muxOggPackets(List<byte[]> packets) {
        if (packets == null || packets.isEmpty()) return new byte[0];
        ByteArrayOutputStream ogg = new ByteArrayOutputStream();
        int serial = new SecureRandom().nextInt();
        int pageSeq = 0;

        // Page 0: OpusHead (BOS)
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        writeAscii(head, "OpusHead");
        head.write(1);                       // version
        head.write(1);                       // channels
        writeLe16(head, PRE_SKIP);
        writeLe32(head, SAMPLE_RATE);
        writeLe16(head, 0);                  // output gain
        head.write(0);                       // mapping family
        byte[] p0 = makePage(head.toByteArray(), 0, serial, pageSeq++, 0x02);
        ogg.write(p0, 0, p0.length);

        // Page 1: OpusTags
        ByteArrayOutputStream tags = new ByteArrayOutputStream();
        writeAscii(tags, "OpusTags");
        byte[] vendor = "AimonDomainHook".getBytes(UTF8);
        writeLe32(tags, vendor.length);
        tags.write(vendor, 0, vendor.length);
        writeLe32(tags, 0);                  // comment count
        byte[] p1 = makePage(tags.toByteArray(), 0, serial, pageSeq++, 0x00);
        ogg.write(p1, 0, p1.length);

        // Audio pages：每页最多 10 个包（600ms 一组），与 Aimon voiceFramesPerPage 一致，便于流式切片
        int granule = 0;
        List<byte[]> batch = new ArrayList<byte[]>();
        for (int i = 0; i < packets.size(); i++) {
            batch.add(packets.get(i));
            granule += FRAME_SAMPLES;
            boolean isLast = (i == packets.size() - 1);
            if (batch.size() >= 10 || isLast) {
                int type = isLast ? 0x04 : 0x00; // EOS on final page
                byte[] pa = makePageBatch(batch, granule, serial, pageSeq++, type);
                ogg.write(pa, 0, pa.length);
                batch.clear();
            }
        }
        return ogg.toByteArray();
    }

    private static byte[] makePage(byte[] body, long granule, int serial, int seq, int headerType) {
        List<byte[]> one = new ArrayList<byte[]>();
        one.add(body);
        return makePageBatch(one, granule, serial, seq, headerType);
    }

    private static byte[] makePageBatch(List<byte[]> packets, long granule, int serial, int seq, int headerType) {
        ByteArrayOutputStream seg = new ByteArrayOutputStream();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] p : packets) {
            int len = p.length;
            while (len >= 255) {
                seg.write(255);
                len -= 255;
            }
            seg.write(len);
            body.write(p, 0, p.length);
        }
        byte[] segArr = seg.toByteArray();
        byte[] bodyArr = body.toByteArray();
        int headerLen = 27 + segArr.length;
        byte[] page = new byte[headerLen + bodyArr.length];
        writeAscii(page, 0, "OggS");
        page[4] = 0;                    // version
        page[5] = (byte) headerType;
        writeLe64(page, 6, granule);
        writeLe32(page, 14, serial);
        writeLe32(page, 18, seq);
        // CRC 字段 22..25 先置 0
        page[22] = page[23] = page[24] = page[25] = 0;
        page[26] = (byte) segArr.length;
        System.arraycopy(segArr, 0, page, 27, segArr.length);
        System.arraycopy(bodyArr, 0, page, headerLen, bodyArr.length);
        int crc = oggCrc32(page, page.length);
        writeLe32(page, 22, crc);
        return page;
    }

    private static int oggCrc32(byte[] data, int len) {
        int crc = 0;
        for (int i = 0; i < len; i++) {
            crc = ((crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ (data[i] & 0xff)) & 0xff]);
        }
        return crc;
    }

    private static void writeAscii(ByteArrayOutputStream bos, String s) {
        byte[] b = s.getBytes(ISO);
        bos.write(b, 0, b.length);
    }
    private static void writeAscii(byte[] dst, int off, String s) {
        byte[] b = s.getBytes(ISO);
        System.arraycopy(b, 0, dst, off, b.length);
    }
    private static void writeLe16(ByteArrayOutputStream bos, int v) {
        bos.write(v & 0xff);
        bos.write((v >> 8) & 0xff);
    }
    private static void writeLe32(ByteArrayOutputStream bos, int v) {
        for (int i = 0; i < 4; i++) bos.write((v >> (8 * i)) & 0xff);
    }
    private static void writeLe32(byte[] dst, int off, int v) {
        for (int i = 0; i < 4; i++) dst[off + i] = (byte) ((v >> (8 * i)) & 0xff);
    }
    private static void writeLe64(byte[] dst, int off, long v) {
        for (int i = 0; i < 8; i++) dst[off + i] = (byte) ((v >> (8 * i)) & 0xff);
    }

    /** 客户端发帧必须加 4 字节掩码 */
    private static void sendTextFrame(OutputStream out, String text) throws IOException {
        byte[] data = text.getBytes(UTF8);
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        out.write(0x81);
        int len = data.length;
        if (len < 126) {
            out.write(0x80 | len);
        } else if (len <= 65535) {
            out.write(0x80 | 126);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        } else {
            out.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) out.write((len >> (8 * i)) & 0xff);
        }
        out.write(mask);
        for (int i = 0; i < len; i++) out.write(data[i] ^ mask[i & 3]);
        out.flush();
    }

    private static Frame readFrame(InputStream in) throws IOException {
        int b1 = in.read();
        if (b1 < 0) return null;
        int b2 = in.read();
        if (b2 < 0) return null;
        int opcode = b1 & 0x0f;
        boolean masked = (b2 & 0x80) != 0;
        long len = b2 & 0x7f;
        if (len == 126) {
            int hi = in.read(), lo = in.read();
            if (hi < 0 || lo < 0) return null;
            len = ((hi & 0xff) << 8) | (lo & 0xff);
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) {
                int v = in.read();
                if (v < 0) return null;
                len = (len << 8) | (v & 0xff);
            }
        }
        if (len > 8 * 1024 * 1024) throw new IOException("TTS frame too large: " + len);
        byte[] mask = masked ? readExact(in, 4) : null;
        byte[] payload = readExact(in, (int) len);
        if (masked) {
            for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
        }
        return new Frame(opcode, payload);
    }

    private static byte[] readExact(InputStream in, int n) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(n);
        byte[] buf = new byte[Math.min(n, 8192)];
        int remain = n;
        while (remain > 0) {
            int r = in.read(buf, 0, Math.min(remain, buf.length));
            if (r < 0) throw new IOException("unexpected EOF");
            bos.write(buf, 0, r);
            remain -= r;
        }
        return bos.toByteArray();
    }

    private static class Frame {
        final int opcode;
        final byte[] payload;
        Frame(int opcode, byte[] payload) {
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    private static void log(String msg) {
        try { XposedBridge.log("[AimonTTS] " + msg); } catch (Throwable ignored) {}
    }
}
