package com.aimon.domainhook;

import android.os.Build;

import com.sun.jna.Native;

import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 内置离线中文 STT（Vosk small-cn-0.22 + JNA + Aimon 自带 Concentus Opus 解码器）。
 *
 * 数据链路：
 *   Aimon 上行 Ogg/Opus 二进制帧 -> 解 Ogg 页取 Opus 包
 *   -> 反射 com.aimon.toys.ai.ConcentusOpusDecoder.decode(byte[]) 得 16kHz/mono short[]
 *   -> org.vosk.Recognizer.acceptWaveForm(short[], len) -> getFinalResult() -> 中文文本
 *
 * native 库与模型均已从 APK 剥离，改为按需导入 AimonSTT-Pack.zip：
 * 模块「语音」页导入后解压到 Aimon 私有目录 stt_pack/，本类从该目录加载
 * libjnidispatch.so / libvosk.so 与 vosk-model，纯离线、无需任何 API Key。
 */
public class LocalStt {

    public interface Logger {
        void log(String msg);
    }

    /** 导入包解压根目录（由模块设置页「导入 STT 包」写入） */
    public static final String STT_ROOT = "/data/user/0/com.aimon.toys/files/aimon_hook/stt_pack";
    private static final String MODEL_DIR = STT_ROOT + "/vosk-model";
    private static final String[] REQUIRED_FILES = {
            "vosk-model/am/final.mdl",
            "vosk-model/graph/Gr.fst",
            "vosk-model/graph/HCLr.fst"
    };

    private static volatile Model model;
    private static volatile String lastError = "未导入 STT 资源包";

    /** 检测当前设备 ABI 的 so 与模型文件是否齐全 */
    public static boolean isPackInstalled() {
        String libDir = STT_ROOT + "/lib/" + Build.CPU_ABI;
        if (!new File(libDir, "libvosk.so").exists()
                || !new File(libDir, "libjnidispatch.so").exists()) return false;
        for (String rel : REQUIRED_FILES) {
            File f = new File(STT_ROOT, rel);
            if (!f.exists() || f.length() < 1000) return false;
        }
        return true;
    }

    public static String getStatus() {
        if (model != null) return "离线中文 STT 已就绪 (Vosk small-cn-0.22)";
        if (!isPackInstalled()) {
            return "未就绪: 未导入 STT 资源包，请在模块「语音」页导入 AimonSTT-Pack.zip";
        }
        return "未就绪: " + lastError;
    }

    /** 预热加载 so 与模型；失败仅记录原因，不抛异常，便于回退云端 STT */
    public static synchronized boolean ensureReady(Logger logger) {
        if (model != null) return true;
        try {
            if (!isPackInstalled()) {
                lastError = "未导入 STT 资源包（AimonSTT-Pack.zip），请在模块「语音」页导入";
                if (logger != null) logger.log("离线 STT 初始化失败: " + lastError);
                return false;
            }
            String libDir = STT_ROOT + "/lib/" + Build.CPU_ABI;
            // JNA 通过 jna.library.path 在导入包 lib 目录定位 libvosk.so / libjnidispatch.so
            System.setProperty("jna.library.path", libDir);
            // 预先加载以防 JNA 在自己 classloader 下找不到库；若已被加载则忽略异常，JNA 仍可 register
            try { System.load(libDir + "/libjnidispatch.so"); } catch (Throwable ignored) {}
            try { System.load(libDir + "/libvosk.so"); } catch (Throwable ignored) {}
            if (logger != null) logger.log("离线 STT native 库目录: " + libDir);

            LibVosk.vosk_set_log_level(-1);
            model = new Model(MODEL_DIR);
            lastError = "";
            if (logger != null) logger.log("离线 STT 模型已加载: " + MODEL_DIR);
            return true;
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            if (logger != null) logger.log("离线 STT 初始化失败: " + t);
            return false;
        }
    }

    /**
     * 把 Aimon 上行 Ogg/Opus 音频离线转成中文文本。
     * @param ogg Ogg/Opus 字节流（16kHz 单声道）
     * @param appLoader Aimon 进程 ClassLoader（用于加载 ConcentusOpusDecoder）
     * @return 识别文本；失败或无有效音频返回 null
     */
    public static String transcribe(byte[] ogg, ClassLoader appLoader, Logger logger) {
        if (ogg == null || ogg.length < 64) return null;
        try {
            if (!ensureReady(logger)) return null;
            List<byte[]> packets = extractOpusPackets(ogg);
            if (packets.isEmpty()) {
                if (logger != null) logger.log("离线 STT: Ogg 中未找到 Opus 音频包");
                return null;
            }
            Class<?> decCls = Class.forName("com.aimon.toys.ai.ConcentusOpusDecoder", true, appLoader);
            Constructor<?> ctor = decCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object decoder = ctor.newInstance();
            Method decode = decCls.getDeclaredMethod("decode", byte[].class);
            decode.setAccessible(true);

            Recognizer rec = new Recognizer(model, 16000.0f);
            try {
                int totalSamples = 0;
                for (byte[] pkt : packets) {
                    short[] pcm = (short[]) decode.invoke(decoder, (Object) pkt);
                    if (pcm != null && pcm.length > 0) {
                        rec.acceptWaveForm(pcm, pcm.length);
                        totalSamples += pcm.length;
                    }
                }
                if (logger != null) logger.log("离线 STT 解码 " + packets.size() + " 个 Opus 包 / "
                        + totalSamples + " 采样 (" + (totalSamples / 16) + " ms)");
                if (totalSamples < 1600) return null;
                String finalJson = rec.getFinalResult();
                String partial = rec.getPartialResult();
                if (logger != null && partial != null && partial.length() > 2) {
                    logger.log("离线 STT 中间结果: " + partial);
                }
                if (finalJson == null || finalJson.isEmpty()) return null;
                String text = new JSONObject(finalJson).optString("text", "").replace(" ", "").trim();
                if (text.isEmpty()) return null;
                if (logger != null) logger.log("离线 STT 结果: " + text);
                return text;
            } finally {
                rec.close();
            }
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            if (logger != null) logger.log("离线 STT 识别失败: " + t);
            return null;
        }
    }

    /** 解析 Ogg 页并从 lacing 段表重建 Opus 包，跳过 OpusHead / OpusTags */
    private static List<byte[]> extractOpusPackets(byte[] ogg) {
        List<byte[]> packets = new ArrayList<byte[]>();
        int pos = 0;
        int n = ogg.length;
        while (pos + 27 <= n) {
            if (ogg[pos] != 'O' || ogg[pos + 1] != 'g' || ogg[pos + 2] != 'g' || ogg[pos + 3] != 'S') {
                pos++;
                continue;
            }
            int segCount = ogg[pos + 26] & 0xff;
            int segStart = pos + 27;
            if (segStart + segCount > n) break;
            int dataLen = 0;
            for (int i = 0; i < segCount; i++) dataLen += ogg[segStart + i] & 0xff;
            int dataStart = segStart + segCount;
            if (dataStart + dataLen > n) break;
            int segCursor = 0;
            ByteArrayOutputStream packet = new ByteArrayOutputStream();
            for (int i = 0; i < segCount; i++) {
                int len = ogg[segStart + i] & 0xff;
                packet.write(ogg, dataStart + segCursor, len);
                segCursor += len;
                if (len == 255) continue; // 包跨段，继续累积
                byte[] pkt = packet.toByteArray();
                packet.reset();
                if (pkt.length >= 8 && pkt[0] == 'O' && pkt[1] == 'p' && pkt[2] == 'u' && pkt[3] == 's') {
                    continue; // OpusHead / OpusTags
                }
                if (pkt.length > 0) packets.add(pkt);
            }
            pos = dataStart + dataLen;
        }
        return packets;
    }
}
