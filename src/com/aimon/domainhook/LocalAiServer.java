package com.aimon.domainhook;

import android.util.Base64;

import de.robv.android.xposed.XposedBridge;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 内置轻量 AI WebSocket 服务端（纯 Java，无第三方依赖，运行在 Aimon 进程内）。
 * 实现 com.aimon.toys.ai.AiChatApi 协议，对接 OpenAI 兼容 /chat/completions。
 * 监听 127.0.0.1:<port>，日志写入 ai_server.log 供设置页终端查看。
 */
public class LocalAiServer {

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset ISO = Charset.forName("ISO-8859-1");
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[。！？!?~～\n])");

    public static class Config {
        public int port = 8000;
        public String llmBaseUrl = "https://api.openai.com/v1";
        public String llmApiKey = "";
        public String llmModel = "gpt-4o-mini";
        public String systemPrompt = "你是一只可爱、活泼的橙色小狐狸宠物，说话简短、温柔、带点俏皮，每次回复不超过两句话。";
        public String sttApiKey = "";
        public String sttModel = "whisper-1";
        // 内置离线中文 STT（Vosk），优先于云端 /audio/transcriptions，无需任何 Key
        public boolean sttLocal = false;
        public ClassLoader appClassLoader = null;
        // 阿里云百炼 TTS（Sambert），开启后逐句合成 Ogg/Opus 经 tts_slice 下发，狐狸真正发声
        public boolean ttsEnabled = false;
        public String ttsApiKey = "";
        public String ttsModel = "sambert-zhide-v1";
        public String logPath = "";
    }

    private final Config cfg;
    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private Thread acceptThread;
    private final List<Socket> clients = Collections.synchronizedList(new ArrayList<Socket>());

    public LocalAiServer(Config cfg) {
        this.cfg = cfg;
    }

    public boolean isRunning() {
        return running && serverSocket != null && !serverSocket.isClosed();
    }

    public void start() throws IOException {
        if (isRunning()) return;
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("127.0.0.1", cfg.port));
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket s = serverSocket.accept();
                        clients.add(s);
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    handleClient(s);
                                } catch (Throwable t) {
                                    log("连接异常: " + t);
                                } finally {
                                    clients.remove(s);
                                    try { s.close(); } catch (Throwable ignored) {}
                                }
                            }
                        }, "aimon-ai-conn").start();
                    } catch (Throwable t) {
                        if (running) log("accept 异常: " + t);
                    }
                }
            }
        }, "aimon-ai-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        if (cfg.sttLocal) {
            // 异步预热，避免首次识别时加载 66MB 模型阻塞 WS 线程
            new Thread(new Runnable() {
                @Override
                public void run() {
                    LocalStt.ensureReady(new LocalStt.Logger() {
                        @Override
                        public void log(String msg) {
                            LocalAiServer.this.log("[STT] " + msg);
                        }
                    });
                }
            }, "aimon-stt-warmup").start();
        }
        log("内置 AI 服务已启动: ws://127.0.0.1:" + cfg.port + "  模型=" + cfg.llmModel
                + "  Key=" + (cfg.llmApiKey == null || cfg.llmApiKey.isEmpty() ? "未配置" : "已配置")
                + "  STT=" + (cfg.sttLocal ? "离线(Vosk中文)" : "云端")
                + "  TTS=" + (cfg.ttsEnabled ? "开(" + cfg.ttsModel + ")" : "关"));
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Throwable ignored) {}
        synchronized (clients) {
            for (Socket s : clients) {
                try { s.close(); } catch (Throwable ignored) {}
            }
            clients.clear();
        }
        log("内置 AI 服务已停止");
    }

    private void handleClient(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        OutputStream out = socket.getOutputStream();

        // 1) 读取 HTTP Upgrade 请求头
        ByteArrayOutputStream hdr = new ByteArrayOutputStream();
        int b;
        byte[] crlfcrlf = new byte[]{13, 10, 13, 10};
        while ((b = in.read()) != -1) {
            hdr.write(b);
            byte[] arr = hdr.toByteArray();
            if (arr.length >= 4
                    && arr[arr.length - 4] == crlfcrlf[0]
                    && arr[arr.length - 3] == crlfcrlf[1]
                    && arr[arr.length - 2] == crlfcrlf[2]
                    && arr[arr.length - 1] == crlfcrlf[3]) {
                break;
            }
            if (hdr.size() > 16384) throw new IOException("HTTP header too large");
        }
        String header = new String(hdr.toByteArray(), ISO);
        String key = null;
        for (String line : header.split("\r\n")) {
            if (line.toLowerCase(Locale.US).startsWith("sec-websocket-key:")) {
                key = line.substring(line.indexOf(':') + 1).trim();
                break;
            }
        }
        if (key == null) {
            out.write("HTTP/1.1 400 Bad Request\r\n\r\n".getBytes(ISO));
            out.flush();
            return;
        }
        String accept;
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            accept = Base64.encodeToString(sha1.digest((key + WS_GUID).getBytes(ISO)), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IOException("SHA-1 unavailable", e);
        }
        String handshake = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(handshake.getBytes(ISO));
        out.flush();

        Session session = new Session(socket, out);
        log("WS 已连接 " + socket.getRemoteSocketAddress() + " session=" + session.sessionId);

        // 2) WebSocket 帧循环
        while (running && !socket.isClosed()) {
            Frame frame = readFrame(in);
            if (frame == null) break;
            if (frame.opcode == 0x8) { // close
                log("WS close");
                break;
            }
            if (frame.opcode == 0x9) { // ping -> pong
                session.sendRaw(0xA, frame.payload);
                continue;
            }
            if (frame.opcode == 0xA) continue; // pong
            if (frame.opcode == 0x2) {
                session.onVoice(frame.payload);
                continue;
            }
            if (frame.opcode == 0x1) {
                final String text = new String(frame.payload, UTF8);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try { session.onText(text); }
                        catch (Throwable t) { log("消息处理异常: " + t); }
                    }
                }, "aimon-ai-msg").start();
            }
        }
        log("WS 断开 session=" + session.sessionId);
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
        if (len > 16 * 1024 * 1024) throw new IOException("frame too large: " + len);
        byte[] mask = masked ? readExact(in, 4) : null;
        byte[] payload = readExact(in, (int) len);
        if (masked) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= mask[i & 3];
            }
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

    private class Session {
        final Socket socket;
        final OutputStream out;
        final String sessionId = UUID.randomUUID().toString().replace("-", "");
        final List<JSONObject> history = Collections.synchronizedList(new ArrayList<JSONObject>());
        final ByteArrayOutputStream voiceBuf = new ByteArrayOutputStream();
        boolean inVoice = false;

        Session(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }

        synchronized void sendRaw(int opcode, byte[] payload) throws IOException {
            if (socket.isClosed()) return;
            int len = payload.length;
            out.write(0x80 | opcode);
            if (len < 126) {
                out.write(len);
            } else if (len <= 65535) {
                out.write(126);
                out.write((len >> 8) & 0xff);
                out.write(len & 0xff);
            } else {
                out.write(127);
                for (int i = 7; i >= 0; i--) {
                    out.write((int) ((len >> (8 * i)) & 0xff));
                }
            }
            out.write(payload);
            out.flush();
        }

        void sendText(String text) throws IOException {
            sendRaw(0x1, text.getBytes(UTF8));
        }

        void onVoice(byte[] chunk) {
            if (inVoice) {
                voiceBuf.write(chunk, 0, chunk.length);
            }
        }

        void onText(String msg) throws Exception {
            JSONObject obj;
            try {
                obj = new JSONObject(msg);
            } catch (Exception e) {
                log("非 JSON 文本: " + msg.substring(0, Math.min(200, msg.length())));
                return;
            }
            String type = obj.optString("type", "");
            String state = obj.optString("state", "");
            log("收到: " + msg.substring(0, Math.min(300, msg.length())));

            if ("listen".equals(type) && "start".equals(state)) {
                inVoice = true;
                voiceBuf.reset();
                return;
            }

            String userText = obj.optString("text", "");
            if ("listen".equals(type) && "stop".equals(state)) {
                inVoice = false;
                byte[] ogg = voiceBuf.toByteArray();
                voiceBuf.reset();
                if (ogg.length > 0) {
                    if (cfg.sttLocal) {
                        userText = LocalStt.transcribe(ogg, cfg.appClassLoader, new LocalStt.Logger() {
                            @Override
                            public void log(String msg) {
                                LocalAiServer.this.log("[STT] " + msg);
                            }
                        });
                    }
                    if (userText == null || userText.isEmpty()) {
                        String sttKey = cfg.sttApiKey.isEmpty() ? cfg.llmApiKey : cfg.sttApiKey;
                        if (sttKey != null && !sttKey.isEmpty()) {
                            log("离线 STT 未出结果，回退云端 /audio/transcriptions");
                            userText = callStt(ogg, sttKey);
                            if (userText == null || userText.isEmpty()) return;
                        } else {
                            sendText(json("tts", "sentence_start",
                                    "收到你的语音啦，但我还没配置语音识别，暂时听不懂哦～"));
                            return;
                        }
                    }
                } else {
                    return;
                }
                state = "detect";
            }

            if ("abort".equals(type) || ("listen".equals(type) && "abort".equals(state))) {
                log("会话中止");
                return;
            }

            if ("listen".equals(type)
                    && ("detect".equals(state) || "manual".equals(state) || "text".equals(state))
                    && !userText.isEmpty()) {
                if ("detect".equals(state)) {
                    sendText(new JSONObject().put("type", "stt").put("text", userText).toString());
                }
                String reply = callLlm(userText);
                synchronized (history) {
                    history.add(new JSONObject().put("role", "user").put("content", userText));
                    history.add(new JSONObject().put("role", "assistant").put("content", reply));
                    while (history.size() > 20) history.remove(0);
                }
                sendReply(reply);
            }
        }

        private String json(String type, String state, String text) throws Exception {
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("state", state);
            o.put("session_id", sessionId);
            o.put("text", text);
            return o.toString();
        }

        private void sendReply(String text) throws Exception {
            String action = pickAction(text);
            if (action != null) {
                JSONObject a = new JSONObject();
                a.put("type", "llm");
                a.put("action", action);
                a.put("emotion", "happy");
                sendText(a.toString());
            }
            boolean useTts = cfg.ttsEnabled
                    && cfg.ttsApiKey != null && !cfg.ttsApiKey.trim().isEmpty();
            sendText(json("tts", "start", ""));

            String[] parts = SENTENCE_SPLIT.split(text.trim());
            if (parts.length == 0) parts = new String[]{text};
            List<String> sentences = new ArrayList<String>();
            for (String p : parts) {
                if (!p.trim().isEmpty()) sentences.add(p.trim());
            }
            if (sentences.isEmpty()) sentences.add(text.trim());

            int sliceIndex = 0;
            for (int i = 0; i < sentences.size(); i++) {
                String sentence = sentences.get(i);
                boolean isLast = (i == sentences.size() - 1);
                if (useTts) {
                    byte[] ogg = DashScopeTts.synthesize(cfg.appClassLoader, cfg.ttsApiKey, cfg.ttsModel, sentence);
                    if (ogg != null && ogg.length > 0) {
                        // 1) tts_slice 文本元数据（必须先于二进制帧，配对 pendingIncomingTtsSlice）
                        JSONObject meta = new JSONObject();
                        meta.put("type", "tts_slice");
                        meta.put("state", "slice");
                        meta.put("session_id", sessionId);
                        meta.put("sentence_id", sessionId + "_" + i);
                        meta.put("slice_index", sliceIndex);
                        meta.put("duration_ms", 400 + sentence.length() * 160);
                        meta.put("is_last", isLast);
                        meta.put("text", sentence);
                        sendText(meta.toString());
                        // 2) 二进制 Ogg/Opus 音频帧（opcode 0x2）
                        sendRaw(0x2, ogg);
                        sliceIndex++;
                        // 3) 字幕文本事件（供 UI 显示，不触发重复朗读）
                        sendText(json("tts", "sentence_start", sentence));
                        if (!isLast) Thread.sleep(60);
                        continue;
                    }
                    log("TTS 合成失败，本句回退为纯文字: " + sentence.substring(0, Math.min(60, sentence.length())));
                }
                sendText(json("tts", "sentence_start", sentence));
                Thread.sleep(50);
            }
            if (useTts && sliceIndex > 0) {
                JSONObject end = new JSONObject();
                end.put("type", "tts_slice");
                end.put("state", "end");
                end.put("session_id", sessionId);
                sendText(end.toString());
            }
            sendText(json("tts", "stop", ""));
            log("回复: " + text.substring(0, Math.min(200, text.length())));
        }

        private String callLlm(String userText) {
            if (cfg.llmApiKey == null || cfg.llmApiKey.isEmpty()) {
                return "我还没配置大模型 API Key 呢，请在模块设置页的「内置 AI 服务器」里填好～";
            }
            HttpURLConnection conn = null;
            try {
                JSONArray messages = new JSONArray();
                messages.put(new JSONObject().put("role", "system").put("content", cfg.systemPrompt));
                synchronized (history) {
                    int start = Math.max(0, history.size() - 10);
                    for (int i = start; i < history.size(); i++) {
                        messages.put(history.get(i));
                    }
                }
                messages.put(new JSONObject().put("role", "user").put("content", userText));
                JSONObject body = new JSONObject();
                body.put("model", cfg.llmModel);
                body.put("messages", messages);
                body.put("temperature", 0.7);
                body.put("max_tokens", 200);

                String base = cfg.llmBaseUrl == null ? "https://api.openai.com/v1" : cfg.llmBaseUrl.trim();
                while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
                URL url = new URL(base + "/chat/completions");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Authorization", "Bearer " + cfg.llmApiKey);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] data = body.toString().getBytes(UTF8);
                OutputStream os = conn.getOutputStream();
                os.write(data);
                os.close();

                int code = conn.getResponseCode();
                InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                String resp = is == null ? "" : readAll(is);
                if (code != 200) {
                    log("LLM HTTP " + code + " " + resp.substring(0, Math.min(300, resp.length())));
                    return "抱歉，我连接大模型出错了（HTTP " + code + "）";
                }
                JSONObject r = new JSONObject(resp);
                JSONArray choices = r.optJSONArray("choices");
                if (choices == null || choices.length() == 0) return "……嗯？我一时没想好怎么回答～";
                return choices.getJSONObject(0).optJSONObject("message").optString("content", "");
            } catch (Throwable t) {
                log("LLM 异常: " + t);
                return "抱歉，我暂时连不上大模型服务：" + String.valueOf(t).substring(0,
                        Math.min(80, String.valueOf(t).length()));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }

        private String callStt(byte[] ogg, String key) {
            HttpURLConnection conn = null;
            try {
                String base = cfg.llmBaseUrl.trim();
                while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
                URL url = new URL(base + "/audio/transcriptions");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setDoOutput(true);
                String boundary = "----AimonBoundary" + UUID.randomUUID().toString().replace("-", "");
                conn.setRequestProperty("Authorization", "Bearer " + key);
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                String head = "--" + boundary + "\r\n"
                        + "Content-Disposition: form-data; name=\"file\"; filename=\"voice.ogg\"\r\n"
                        + "Content-Type: audio/ogg\r\n\r\n";
                String tail = "\r\n--" + boundary + "\r\n"
                        + "Content-Disposition: form-data; name=\"model\"\r\n\r\n"
                        + cfg.sttModel + "\r\n--" + boundary + "--\r\n";
                bos.write(head.getBytes(UTF8));
                bos.write(ogg);
                bos.write(tail.getBytes(UTF8));
                OutputStream os = conn.getOutputStream();
                os.write(bos.toByteArray());
                os.close();
                int code = conn.getResponseCode();
                InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                String resp = is == null ? "" : readAll(is);
                if (code == 200) {
                    String text = new JSONObject(resp).optString("text", "");
                    log("STT: " + text);
                    return text;
                }
                log("STT HTTP " + code + " " + resp.substring(0, Math.min(200, resp.length())));
            } catch (Throwable t) {
                log("STT 异常: " + t);
            } finally {
                if (conn != null) conn.disconnect();
            }
            return "";
        }
    }

    private static String pickAction(String text) {
        String t = (text == null ? "" : text).toLowerCase(Locale.US);
        // 与 Aimon 原厂 AiChatApi.handleACTMessage 的 8 个动作一一对应
        String[][] map = {
                {"act_sit", "坐下", "坐好", "坐", "sit"},
                {"act_down", "趴下", "趴好", "躺下", "趴着", "down"},
                {"act_good", "真乖", "好乖", "乖", "真棒", "good"},
                {"act_hi", "你好", "嗨", "hello", "hi", "招手", "打招呼"},
                {"act_shake", "握手", "伸手", "握个手", "shake"},
                {"act_jump", "跳", "开心", "高兴", "蹦", "jump"},
                {"act_kiss", "亲亲", "亲", "爱", "抱抱", "么么", "kiss"},
                {"act_wag", "摇尾巴", "尾巴", "摇摇", "摸摸", "喜欢", "wag"},
        };
        for (String[] row : map) {
            for (int i = 1; i < row.length; i++) {
                if (t.contains(row[i])) return row[0];
            }
        }
        return null;
    }

    private static String readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = is.read(buf)) != -1) {
            bos.write(buf, 0, r);
            if (bos.size() > 2 * 1024 * 1024) break;
        }
        return new String(bos.toByteArray(), UTF8);
    }

    /** 同时写 Xposed 日志与 ai_server.log（供设置页终端读取） */
    private void log(String msg) {
        String line = "[" + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "] " + msg;
        try { XposedBridge.log("[AimonAI] " + msg); } catch (Throwable ignored) {}
        if (cfg.logPath == null || cfg.logPath.isEmpty()) return;
        try {
            File f = new File(cfg.logPath);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((line + "\n").getBytes(UTF8));
            fos.close();
            if (f.length() > 512 * 1024) {
                String all = readAll(new java.io.FileInputStream(f));
                int idx = all.indexOf('\n', all.length() / 2);
                if (idx > 0) {
                    fos = new FileOutputStream(f, false);
                    fos.write(all.substring(idx + 1).getBytes(UTF8));
                    fos.close();
                }
            }
        } catch (Throwable ignored) {}
    }
}
