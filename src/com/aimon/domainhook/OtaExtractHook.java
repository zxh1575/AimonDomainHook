package com.aimon.domainhook;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * OTA 固件与下载链接提取：
 *  1) OkHttp 层拦截 GET /app-api/device/ota/task/record/check-latest，
 *     记录服务端下发的固件下载地址、版本号、文件大小、摘要与描述；
 *  2) 在 Aimon 调用 OTAViewModel.startOTA() 删除临时文件之前，
 *     把 <externalFilesDir>/<version>/update.zip 与 ota_file/ 解压内容
 *     复制到 aimon_hook/ota_extract/<version>/；
 *  3) 「只提取不刷机」开启时，拦截 startOTA() 的 BLE 固件推送，防止误升级。
 */
public class OtaExtractHook {

    private static final String TAG = "[AimonDomainHook][OTA] ";
    private static final String CHECK_PATH = "/app-api/device/ota/task/record/check-latest";
    public static final String HOOK_DIR = "/sdcard/Android/data/com.aimon.toys/files/aimon_hook";
    public static final String EXTRACT_DIR = HOOK_DIR + "/ota_extract";
    public static final String LOG_PATH = HOOK_DIR + "/ota_extract.log";
    public static final String TASK_JSON_PATH = HOOK_DIR + "/ota_task.json";
    public static final String URL_PATH = HOOK_DIR + "/ota_url.txt";

    private static volatile String latestUrl = "";
    private static volatile String latestVersion = "";

    public static void install(XC_LoadPackage.LoadPackageParam lpparam,
                               boolean extractEnabled, boolean blockFlash, boolean blockAutoCheck) {
        if (!extractEnabled && !blockFlash && !blockAutoCheck) {
            XposedBridge.log(TAG + "OTA 提取与拦截均未开启");
            return;
        }
        try {
            installInterceptor(lpparam);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "安装 OTA 响应拦截器失败: " + t);
        }
        try {
            hookViewModel(lpparam, blockFlash);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Hook OTAViewModel 失败: " + t);
        }
        try {
            hookAutoCheck(lpparam, blockAutoCheck);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Hook OTA 自动检查失败: " + t);
        }
        XposedBridge.log(TAG + "安装完成 | 提取=" + extractEnabled
                + " | 只提取不刷机=" + blockFlash + " | 阻止自动检查=" + blockAutoCheck);
    }

    /**
     * 阻断 Aimon 的自动 OTA 版本检查。
     * OTARoute 的 LaunchedEffect 在进入设备升级页或连接状态变化时会自动调用
     * FissionOTAHelper.startCheckOta() → checkOtaTask() → GET check-latest，
     * 并非用户主动点升级。开启后在发起 HTTP 请求之前直接返回，彻底避免误触发。
     */
    private static void hookAutoCheck(final XC_LoadPackage.LoadPackageParam lpparam,
                                      final boolean blockAutoCheck) {
        if (!blockAutoCheck) return;
        final Class<?> helper = XposedHelpers.findClass("com.aimon.toys.ota.FissionOTAHelper", lpparam.classLoader);
        XposedHelpers.findAndHookMethod(helper, "startCheckOta", long.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                XposedBridge.log(TAG + "阻止自动 OTA 检查: startCheckOta(deviceId=" + param.args[0] + ")");
                param.setResult(null);
            }
        });
        XposedHelpers.findAndHookMethod(helper, "checkOtaTask", String.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                XposedBridge.log(TAG + "阻止自动 OTA 检查: checkOtaTask(fwVersion=" + param.args[0] + ")");
                param.setResult(null);
            }
        });
    }

    /** 与 DeviceBypassInterceptor 使用同一套 Builder.build() 注入方式，按 handler 类型去重 */
    private static void installInterceptor(final XC_LoadPackage.LoadPackageParam lpparam) {
        final Class<?> builderCls = XposedHelpers.findClass("okhttp3.OkHttpClient$Builder", lpparam.classLoader);
        final Class<?> interceptorCls = XposedHelpers.findClass("okhttp3.Interceptor", lpparam.classLoader);
        final Object proxy = Proxy.newProxyInstance(
                interceptorCls.getClassLoader(),
                new Class<?>[]{interceptorCls},
                new OtaExtractInterceptor());

        XposedHelpers.findAndHookMethod(builderCls, "build", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    Object interceptors = XposedHelpers.getObjectField(param.thisObject, "interceptors");
                    if (interceptors instanceof List) {
                        List<?> list = (List<?>) interceptors;
                        for (Object item : list) {
                            if (Proxy.isProxyClass(item.getClass())
                                    && Proxy.getInvocationHandler(item) instanceof OtaExtractInterceptor) {
                                return; // 已注入
                            }
                        }
                        @SuppressWarnings("unchecked")
                        List<Object> mutable = (List<Object>) interceptors;
                        mutable.add(proxy);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "注入拦截器失败: " + t);
                }
            }
        });
    }

    private static void hookViewModel(final XC_LoadPackage.LoadPackageParam lpparam, final boolean blockFlash) {
        final Class<?> vmCls = XposedHelpers.findClass("com.aimon.toys.ota.OTAViewModel", lpparam.classLoader);

        // 下载并解压完成后、BLE 推送之前执行备份；blockFlash 时顺带拦截刷机
        XposedHelpers.findAndHookMethod(vmCls, "startOTA", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                copyFromViewModel(param.thisObject);
                if (blockFlash) {
                    XposedBridge.log(TAG + "只提取不刷机：已拦截 BLE 固件推送，固件已保留在 " + EXTRACT_DIR);
                    appendLog("已拦截 OTA 刷机（仅提取），固件保留在本地目录");
                    param.setResult(null);
                }
            }
        });

        // 另一条路径：解压完成后同样先备份一份，防止后续流程异常丢失
        XposedHelpers.findAndHookMethod(vmCls, "downloadAndUnzipSuccess", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                copyFromViewModel(param.thisObject);
            }
        });

        // 兜底：BLE 固件推送的真正入口在 FissionOTAHelper.startOTA(File)，一并拦截
        if (blockFlash) {
            final Class<?> helper = XposedHelpers.findClass("com.aimon.toys.ota.FissionOTAHelper", lpparam.classLoader);
            XposedHelpers.findAndHookMethod(helper, "startOTA", File.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    XposedBridge.log(TAG + "只提取不刷机：已拦截 BLE 固件推送 startOTA(" + param.args[0] + ")");
                    param.setResult(null);
                }
            });
        }
    }

    /** 从 OTAViewModel.downloader 中取 update.zip 与 ota_file/ 并复制到提取目录 */
    private static void copyFromViewModel(Object viewModel) {
        try {
            Object downloader = XposedHelpers.getObjectField(viewModel, "downloader");
            if (downloader == null) return;
            File zip = (File) call(downloader, "getFile");
            File otaDir = (File) call(downloader, "getOtaPath");
            if (zip == null || !zip.exists()) return;

            String version = latestVersion;
            if (version.isEmpty()) {
                File parent = zip.getParentFile();
                version = parent != null ? parent.getName() : "unknown";
            }
            File outDir = new File(EXTRACT_DIR, version);
            ensureDir(outDir);

            File zipCopy = new File(outDir, "update.zip");
            copyFile(zip, zipCopy);
            appendLog("提取固件包: " + zipCopy.getAbsolutePath() + " (" + zipCopy.length() + " B)");

            if (otaDir != null && otaDir.exists() && otaDir.isDirectory()) {
                File outOta = new File(outDir, "ota_file");
                copyDir(otaDir, outOta);
                appendLog("提取解压内容: " + outOta.getAbsolutePath());
            }
            writeManifest(outDir);
            XposedBridge.log(TAG + "固件提取完成: " + outDir.getAbsolutePath());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "复制固件失败: " + t);
            appendLog("复制固件失败: " + t);
        }
    }

    private static void writeManifest(File outDir) {
        StringBuilder sb = new StringBuilder();
        sb.append("OTA 提取清单 ").append(now()).append('\n');
        if (!latestUrl.isEmpty()) sb.append("URL: ").append(latestUrl).append('\n');
        if (!latestVersion.isEmpty()) sb.append("Version: ").append(latestVersion).append('\n');
        sb.append("目录: ").append(outDir.getAbsolutePath()).append('\n');
        listFiles(outDir, sb, "");
        writeFile(new File(outDir, "ota_manifest.txt"), sb.toString());
    }

    private static void listFiles(File dir, StringBuilder sb, String prefix) {
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children);
        for (File f : children) {
            sb.append(prefix).append(f.getName());
            if (f.isDirectory()) {
                sb.append("/\n");
                listFiles(f, sb, prefix + "  ");
            } else {
                sb.append("  ").append(f.length()).append(" B\n");
            }
        }
    }

    /** 动态实现 okhttp3.Interceptor，无需依赖 okhttp3 类 */
    public static class OtaExtractInterceptor implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("intercept".equals(name)) {
                return intercept(args[0]);
            }
            if ("toString".equals(name)) return "AimonOtaExtractInterceptor";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) return proxy == args[0];
            return null;
        }

        private Object intercept(Object chain) throws Throwable {
            Object request = call(chain, "request");
            Object httpUrl = call(request, "url");
            String url = String.valueOf(httpUrl);

            Object response = call(chain, "proceed", request);
            try {
                if (url.contains(CHECK_PATH)) {
                    recordCheckResponse(response, url);
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "记录 OTA 响应失败: " + t);
                appendLog("记录 OTA 响应失败: " + t);
            }
            return response;
        }

        private void recordCheckResponse(Object response, String url) throws Exception {
            Object body = call(response, "peekBody", 1048576L);
            if (body == null) return;
            String json = String.valueOf(call(body, "string"));
            if (json == null || json.trim().isEmpty()) return;

            JSONObject root;
            try {
                root = new JSONObject(json);
            } catch (Exception ignored) {
                return; // 非 JSON（如 404 HTML）直接忽略，不刷屏
            }
            JSONObject data = root.optJSONObject("data");
            if (data == null) return; // data:null / 错误响应，没有有效固件任务
            String fwUrl = data.optString("url", "");
            if (fwUrl.isEmpty()) return; // 没有下载地址，不记录

            String version = data.optString("version", "");
            long fileSize = data.optLong("fileSize", 0L);
            String desc = data.optString("description", "");
            String digest = data.optString("fileDigestValue", "");
            String algo = data.optString("fileDigestAlgorithm", "");

            latestUrl = fwUrl;
            if (!version.isEmpty()) latestVersion = version;
            writeFile(new File(TASK_JSON_PATH), json);
            writeFile(new File(URL_PATH), fwUrl);

            appendLog("OTA 检查请求: " + url);
            appendLog("OTA 检查响应: " + json);
            appendLog("固件下载地址: " + fwUrl);
            appendLog("版本=" + version + " | 大小=" + fileSize + " B | 摘要=" + algo + ":" + digest
                    + " | 描述=" + desc);
            trimLog();
            XposedBridge.log(TAG + "抓取到 OTA 固件链接: " + fwUrl + " | version=" + version);
        }
    }

    private static Object call(Object target, String methodName, Object... args) throws Exception {
        if (target == null) return null;
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i].getClass();
        }
        Method m = findMethod(target.getClass(), methodName, types);
        if (m == null) return null;
        m.setAccessible(true);
        return m.invoke(target, args);
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>[] types) {
        Class<?> cur = cls;
        while (cur != null) {
            for (Method m : cur.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterTypes().length != types.length) continue;
                boolean match = true;
                for (int i = 0; i < types.length; i++) {
                    Class<?> p = m.getParameterTypes()[i];
                    if (p == long.class && types[i] == Long.class) continue;
                    if (p == int.class && types[i] == Integer.class) continue;
                    if (!p.isAssignableFrom(types[i])) {
                        match = false;
                        break;
                    }
                }
                if (match) return m;
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private static void ensureDir(File dir) {
        if (!dir.exists()) dir.mkdirs();
    }

    private static void writeFile(File file, String content) {
        try {
            ensureDir(file.getParentFile());
            FileOutputStream fos = new FileOutputStream(file, false);
            fos.write(content.getBytes(Charset.forName("UTF-8")));
            fos.close();
        } catch (IOException e) {
            XposedBridge.log(TAG + "写文件失败 " + file + ": " + e);
        }
    }

    private static void appendLog(String line) {
        try {
            ensureDir(new File(HOOK_DIR));
            FileOutputStream fos = new FileOutputStream(LOG_PATH, true);
            fos.write((now() + " " + line + "\n").getBytes(Charset.forName("UTF-8")));
            fos.close();
        } catch (IOException ignored) {
        }
    }

    /** 限制日志最多 200 行，避免长期运行无限增长 */
    private static void trimLog() {
        try {
            File f = new File(LOG_PATH);
            if (!f.exists()) return;
            byte[] all = java.nio.file.Files.readAllBytes(f.toPath());
            String text = new String(all, Charset.forName("UTF-8"));
            String[] lines = text.split("\n");
            if (lines.length <= 200) return;
            StringBuilder sb = new StringBuilder();
            for (int i = lines.length - 200; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            writeFile(f, sb.toString());
        } catch (Throwable ignored) {
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        ensureDir(dst.getParentFile());
        FileInputStream fis = new FileInputStream(src);
        FileOutputStream fos = new FileOutputStream(dst, false);
        byte[] buf = new byte[65536];
        int n;
        while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
        fis.close();
        fos.close();
    }

    private static void copyDir(File src, File dst) throws IOException {
        ensureDir(dst);
        File[] children = src.listFiles();
        if (children == null) return;
        for (File f : children) {
            File target = new File(dst, f.getName());
            if (f.isDirectory()) copyDir(f, target);
            else copyFile(f, target);
        }
    }

    private static String now() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
    }
}
