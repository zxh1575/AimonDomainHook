package com.aimon.domainhook;

import android.util.Log;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 用 java.lang.reflect.Proxy 动态实现 okhttp3.Interceptor（模块无需依赖 okhttp3 类）。
 *
 * 目的：绕过服务端对设备的绑定校验：
 *   - POST /app-api/member/device/bind            -> 伪造成功 BaseResp<DeviceDO>
 *   - GET  /app-api/member/device/my-list         -> 伪造设备列表（含目标 MAC）
 *   - GET  /app-api/member/device/check/{deviceSn}-> 伪造成功 BaseResp<DeviceDO>
 *
 * 其余请求一律 chain.proceed(request) 原样放行，不影响正常业务。
 */
public class DeviceBypassInterceptor implements InvocationHandler {

    private static final String TAG = "[AimonDomainHook] ";
    private static final Pattern SN_PATTERN = Pattern.compile("\"deviceSn\"\\s*:\\s*\"([^\"]+)\"");

    private final ClassLoader cl;
    private final String fallbackMac;  // 解析不到请求 deviceSn 时的兜底值
    private final long fakeDeviceId;
    private static volatile String lastBoundSn = "";

    public DeviceBypassInterceptor(ClassLoader cl, String fallbackMac, long fakeDeviceId) {
        this.cl = cl;
        this.fallbackMac = fallbackMac == null ? "" : fallbackMac.trim();
        this.fakeDeviceId = fakeDeviceId;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if ("intercept".equals(name)) {
            return intercept(args[0]);
        }
        if ("toString".equals(name)) {
            return "AimonDeviceBypassInterceptor";
        }
        if ("hashCode".equals(name)) {
            return System.identityHashCode(proxy);
        }
        if ("equals".equals(name)) {
            return proxy == args[0];
        }
        return null;
    }

    private Object intercept(Object chain) throws Throwable {
        Object request = call(chain, "request");
        Object httpUrl = call(request, "url");
        String url = String.valueOf(httpUrl);
        String path = url;
        int q = path.indexOf('?');
        if (q > 0) path = path.substring(0, q);

        if (path.contains("/app-api/member/device/bind")) {
            String sn = readDeviceSnFromBody(request);
            if (sn == null || sn.isEmpty()) sn = fallbackMac.isEmpty() ? "UNKNOWN" : fallbackMac;
            lastBoundSn = sn;
            XposedBridge.log(TAG + "伪造 bind 成功 | deviceSn=" + sn);
            return fakeResponse(request, bindJson(sn));
        }

        if (path.contains("/app-api/member/device/my-list")) {
            String sn = lastBoundSn.isEmpty() ? (fallbackMac.isEmpty() ? "UNKNOWN" : fallbackMac) : lastBoundSn;
            XposedBridge.log(TAG + "伪造 my-list | deviceSn=" + sn);
            return fakeResponse(request, listJson(sn));
        }

        if (path.contains("/app-api/member/device/check/")) {
            String sn = path.substring(path.lastIndexOf('/') + 1);
            XposedBridge.log(TAG + "伪造 check 成功 | deviceSn=" + sn);
            return fakeResponse(request, bindJson(sn));
        }

        return call(chain, "proceed", request);
    }

    /** 从 okhttp3.RequestBody 中解析 deviceSn（body 为 JSON 或 form-urlencoded） */
    private String readDeviceSnFromBody(Object request) {
        try {
            Object body = call(request, "body");
            if (body == null) return null;
            Class<?> bufferCls = XposedHelpers.findClass("okio.Buffer", cl);
            Object buffer = XposedHelpers.newInstance(bufferCls);
            call(body, "writeTo", buffer);
            String text = String.valueOf(call(buffer, "readUtf8"));
            Matcher m = SN_PATTERN.matcher(text);
            if (m.find()) return m.group(1);
            // form 形式 deviceSn=BC%3AC4...
            int idx = text.indexOf("deviceSn=");
            if (idx >= 0) {
                String val = text.substring(idx + "deviceSn=".length()).split("[&\\r\\n]")[0];
                return java.net.URLDecoder.decode(val, "UTF-8");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "解析请求体失败: " + t);
        }
        return null;
    }

    private String bindJson(String sn) {
        return "{\"code\":0,\"msg\":\"ok\",\"data\":{"
                + "\"id\":" + fakeDeviceId + ","
                + "\"deviceSn\":\"" + sn + "\","
                + "\"bindStatus\":1,"
                + "\"battery\":80,"
                + "\"isVip\":1,"
                + "\"memberId\":1,"
                + "\"createTime\":\"2026-01-01 00:00:00\","
                + "\"updateTime\":\"2026-01-01 00:00:00\","
                + "\"creator\":\"\",\"updater\":\"\","
                + "\"deleted\":false,"
                + "\"lastActiveTime\":\"" + System.currentTimeMillis() + "\""
                + "}}";
    }

    private String listJson(String sn) {
        return "{\"code\":0,\"msg\":\"ok\",\"data\":[{"
                + "\"id\":" + fakeDeviceId + ","
                + "\"deviceSn\":\"" + sn + "\","
                + "\"bindStatus\":1,"
                + "\"battery\":80,"
                + "\"isVip\":1,"
                + "\"memberId\":1,"
                + "\"createTime\":\"2026-01-01 00:00:00\","
                + "\"updateTime\":\"2026-01-01 00:00:00\","
                + "\"creator\":\"\",\"updater\":\"\","
                + "\"deleted\":false,"
                + "\"lastActiveTime\":\"" + System.currentTimeMillis() + "\""
                + "}]}";
    }

    /** 反射构造 okhttp3.Response(200, JSON) */
    private Object fakeResponse(Object request, String json) throws Throwable {
        Class<?> mediaTypeCls = XposedHelpers.findClass("okhttp3.MediaType", cl);
        Object mediaType = XposedHelpers.callStaticMethod(mediaTypeCls, "parse", "application/json; charset=utf-8");

        Class<?> bodyCls = XposedHelpers.findClass("okhttp3.ResponseBody", cl);
        Method create = null;
        for (Method m : bodyCls.getDeclaredMethods()) {
            if (!m.getName().equals("create") || !Modifier.isStatic(m.getModifiers())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 2 && pt[0].getName().equals("okhttp3.MediaType")
                    && pt[1].getName().equals("java.lang.String")) {
                create = m;
                break;
            }
        }
        if (create == null) throw new IllegalStateException("ResponseBody.create(MediaType,String) not found");
        create.setAccessible(true);
        Object respBody = create.invoke(null, mediaType, json);

        Class<?> protocolCls = XposedHelpers.findClass("okhttp3.Protocol", cl);
        @SuppressWarnings({"unchecked", "rawtypes"})
        Object http11 = Enum.valueOf((Class) protocolCls, "HTTP_1_1");

        Class<?> builderCls = XposedHelpers.findClass("okhttp3.Response$Builder", cl);
        Object builder = XposedHelpers.newInstance(builderCls);
        call(builder, "request", request);
        call(builder, "protocol", http11);
        call(builder, "code", 200);
        call(builder, "message", "OK");
        call(builder, "body", respBody);
        return call(builder, "build");
    }

    private static Object call(Object target, String method, Object... args) {
        return XposedHelpers.callMethod(target, method, args);
    }
}
