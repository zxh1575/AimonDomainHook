package com.aimon.domainhook;


import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 抓取 Aimon 服务端下发的宠物角色设定（roleName / roleDesc / resourceUrl），
 * 写入 role_capture.log 供设置页终端查看，从而还原原版小狐狸的人设提示词。
 *
 * 两条路径：
 *  1) 直接 hook AppPetRoleInfo.<init>(long, String, String, String) —— 最直接准确
 *  2) OkHttp 只读拦截器：对含 roleDesc / roleName / persona / system_prompt 的 JSON 响应
 *     用 peekBody 无损读取原文，兜底覆盖服务端下发的其它角色配置接口
 *
 * 由设置页独立开关 capture_role 控制，与其它功能互不干扰。
 */
public class RoleCaptureHook {

    private static final String TAG = "[AimonDomainHook][RoleCapture] ";
    private static final String ROLE_INFO_CLS = "com.aimon.toys.auth.viewmodel.AppPetRoleInfo";
    private static final String LOG_FILE = "/sdcard/Android/data/com.aimon.toys/files/aimon_hook/role_capture.log";

    private static volatile String lastSignature = "";
    private static volatile String lastHttpSignature = "";
    private static final Object WRITE_LOCK = new Object();

    public static void install(final XC_LoadPackage.LoadPackageParam lpparam) {
        hookRoleInfo(lpparam);
        hookOkHttp(lpparam);
    }

    /** 路径 1：hook Kotlin data class 构造函数，参数顺序 (id, resourceUrl, roleName, roleDesc) */
    private static void hookRoleInfo(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> cls = XposedHelpers.findClass(ROLE_INFO_CLS, lpparam.classLoader);
            XposedHelpers.findAndHookConstructor(cls,
                    long.class, String.class, String.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                long id = (Long) param.args[0];
                                String resourceUrl = str(param.args[1]);
                                String roleName = str(param.args[2]);
                                String roleDesc = str(param.args[3]);
                                String sig = id + "|" + roleName + "|" + roleDesc + "|" + resourceUrl;
                                if (sig.equals(lastSignature)) return;
                                lastSignature = sig;
                                String out = "===== 服务端下发角色设定 ====="
                                        + "\nid         = " + id
                                        + "\nroleName   = " + roleName
                                        + "\nroleDesc   = " + roleDesc
                                        + "\nroleDescEscaped = \"" + esc(roleDesc) + "\""
                                        + "\nresourceUrl= " + resourceUrl
                                        + "\n";
                                appendLog(out);
                                XposedBridge.log(TAG + "捕获角色设定: " + roleName + " | " + roleDesc);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "解析角色信息失败: " + t);
                            }
                        }
                    });
            XposedBridge.log(TAG + "AppPetRoleInfo 构造函数 hook 成功");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "AppPetRoleInfo hook 失败: " + t);
        }
    }

    /** 路径 2：OkHttp 响应只读抓取（peekBody 不消耗原响应体） */
    private static void hookOkHttp(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            final Class<?> builderCls = XposedHelpers.findClass("okhttp3.OkHttpClient$Builder", lpparam.classLoader);
            final Class<?> interceptorCls = XposedHelpers.findClass("okhttp3.Interceptor", lpparam.classLoader);
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    interceptorCls.getClassLoader(),
                    new Class<?>[]{interceptorCls},
                    new RoleCaptureInterceptor(lpparam.classLoader));

            XposedHelpers.findAndHookMethod(builderCls, "build", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object interceptors = XposedHelpers.getObjectField(param.thisObject, "interceptors");
                        if (interceptors instanceof java.util.List) {
                            java.util.List<?> list = (java.util.List<?>) interceptors;
                            for (Object item : list) {
                                if (java.lang.reflect.Proxy.isProxyClass(item.getClass())
                                        && java.lang.reflect.Proxy.getInvocationHandler(item) instanceof RoleCaptureInterceptor) {
                                    return;
                                }
                            }
                            @SuppressWarnings("unchecked")
                            java.util.List<Object> mutable = (java.util.List<Object>) interceptors;
                            mutable.add(proxy);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "注入响应抓取拦截器失败: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "OkHttp 响应抓取 hook 成功");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "OkHttp 响应抓取 hook 失败: " + t);
        }
    }

    /** 只读拦截器：命中关键词时 dump 响应 JSON 原文 */
    private static class RoleCaptureInterceptor implements InvocationHandler {
        private final ClassLoader cl;

        RoleCaptureInterceptor(ClassLoader cl) {
            this.cl = cl;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("intercept".equals(name)) return intercept(args[0]);
            if ("toString".equals(name)) return "AimonRoleCaptureInterceptor";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) return proxy == args[0];
            return null;
        }

        private Object intercept(Object chain) throws Throwable {
            Object request = XposedHelpers.callMethod(chain, "request");
            Object response = XposedHelpers.callMethod(chain, "proceed", request);
            try {
                Object httpUrl = XposedHelpers.callMethod(request, "url");
                String url = String.valueOf(httpUrl);
                Object body = XposedHelpers.callMethod(response, "body");
                if (body == null) return response;
                // 仅处理 JSON 响应，避免读取图片等大体积二进制
                Object contentType = XposedHelpers.callMethod(body, "contentType");
                String ct = contentType == null ? "" : String.valueOf(contentType);
                if (ct.isEmpty() || (!ct.contains("json") && !ct.contains("text"))) return response;
                // peekBody 复用原 BufferedSource 但不消费，业务不受影响
                Object peek = XposedHelpers.callMethod(response, "peekBody", Long.MAX_VALUE);
                String text = String.valueOf(XposedHelpers.callMethod(peek, "string"));
                if (text.length() > 60000) text = text.substring(0, 60000);
                if (!text.contains("roleDesc") && !text.contains("roleName")
                        && !text.contains("systemPrompt") && !text.contains("system_prompt")
                        && !text.contains("persona")) {
                    return response;
                }
                String sig = url + "|" + text;
                if (sig.equals(lastHttpSignature)) return response;
                lastHttpSignature = sig;
                String out = "===== HTTP 响应命中角色字段 ====="
                        + "\nURL  = " + url
                        + "\nBODY = " + text
                        + "\n";
                appendLog(out);
                XposedBridge.log(TAG + "抓取到含角色字段的响应: " + url);
            } catch (Throwable t) {
                // 抓取失败绝不影响业务请求
                XposedBridge.log(TAG + "响应抓取异常（已忽略）: " + t);
            }
            return response;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    /** JSON 字符串转义，便于一键填入时无损解析多行 roleDesc */
    private static String esc(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String ts() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date());
    }

    /** 追加写入 role_capture.log（运行在 Aimon 进程内，对自身 Android/data 目录有写权限） */
    private static void appendLog(String content) {
        synchronized (WRITE_LOCK) {
            FileOutputStream fos = null;
            try {
                File f = new File(LOG_FILE);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                fos = new FileOutputStream(f, true);
                fos.write(("[" + ts() + "]\n" + content + "\n").getBytes("UTF-8"));
                fos.flush();
            } catch (Throwable t) {
                XposedBridge.log(TAG + "写日志失败: " + t);
            } finally {
                if (fos != null) try { fos.close(); } catch (Throwable ignored) {}
            }
        }
    }
}
