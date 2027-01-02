package com.aimon.domainhook;

import java.lang.reflect.Proxy;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Aimon (com.aimon.toys) 域名重定向模块。
 *
 * 目标类：com.aimon.toys.auth.ServerConfig
 *   - getBaseUrl() / getProdBaseUrl() / getIhuatekBaseUrl() / getTestBaseUrl()
 *   - getAIWSBaseUrl()  （注意：该方法内是硬编码字符串，不读静态字段，必须单独 hook）
 *   - 静态字段 prodBaseUrl / ihuatekBaseUrl / testBaseUrl
 *     （getPrivacyPolicyUrl / getTermsOfServiceUrl / getThirdInfoUrl 直接 sget 这些字段）
 *
 * 采用 LSPosed 注入方式，不修改目标 APK，因此完全不受原包签名与 so 页对齐限制影响。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "[AimonDomainHook] ";
    private static final String TARGET_PKG = "com.aimon.toys";
    private static final String SERVER_CONFIG = "com.aimon.toys.auth.ServerConfig";
    private static final String MODULE_PKG = "com.aimon.domainhook";
    private static final String PREFS_NAME = "aimon_config";
    private static final String KEY_BASE_URL = "base_url";
    private static final String KEY_WS_URL = "ws_url";

    // 实测可用的原厂备用环境（默认生产域名 aimon-cn.astraux-aimon.com 已 DNS 失效）
    // 2026-12-27 实测：https://aimon.ihuatek.com /actuator/health=UP，/app-api/member/auth/login 返回 401 账号未登录
    // 80 端口会 301 跳转到 https，因此 WS 使用 wss://
    private static final String DEFAULT_BASE_URL = "https://aimon.ihuatek.com";
    private static final String DEFAULT_WS_URL = "wss://aimon.ihuatek.com/ws";
    private static final String KEY_DISABLE = "disabled";

    // 设备绑定校验绕过：默认放行指定 MAC，伪造 bind / my-list / check 响应
    private static final String KEY_BYPASS_DEVICE = "bypass_device";
    private static final String KEY_DEVICE_MAC = "device_mac";
    private static final String KEY_DEVICE_ID = "device_id";
    // 新设备默认不预置 MAC，由用户在设置页自行填写；留空时由拦截器从请求体读取实际扫码设备 MAC
    private static final long DEFAULT_DEVICE_ID = 10001L;

    // 首页图片替换与 Aimon 本体 Material You 动态取色（独立开关）
    private static final String KEY_REPLACE_IMAGES = "replace_images";
    private static final String KEY_AIMON_MATERIAL_YOU = "aimon_material_you";

    // 角色设定抓取（独立开关：把服务端下发的 roleName / roleDesc 写入 role_capture.log）
    private static final String KEY_CAPTURE_ROLE = "capture_role";

    // OTA 固件与下载链接提取（独立开关 + 只提取不刷机）
    private static final String KEY_OTA_EXTRACT = "ota_extract";
    private static final String KEY_OTA_BLOCK_FLASH = "ota_block_flash";
    private static final String KEY_OTA_BLOCK_AUTO_CHECK = "ota_block_auto_check";

    // 法务链接重定向：目标网页由构建时本地配置 local.properties 注入，不写入公开源码；
    // 若未配置则跳过对应 hook，保持 Aimon 原行为
    private static final String LEGAL_TERMS_URL = BuildConfig.LEGAL_TERMS_URL;
    private static final String LEGAL_PRIVACY_URL = BuildConfig.LEGAL_PRIVACY_URL;
    private static final String LEGAL_THIRD_URL = BuildConfig.LEGAL_THIRD_URL;

    // 内置 AI 服务器（本机 127.0.0.1 WebSocket，对接自有大模型 API Key）
    private static final String KEY_LOCAL_AI = "local_ai";
    private static final String KEY_LLM_BASE = "llm_base_url";
    private static final String KEY_LLM_KEY = "llm_api_key";
    private static final String KEY_LLM_MODEL = "llm_model";
    private static final String KEY_LOCAL_AI_PORT = "local_ai_port";
    private static final String KEY_SYSTEM_PROMPT = "system_prompt";
    // 按需导入的离线中文 STT（Vosk small-cn）：资源包与 APK 分离，默认关，导入后开启
    private static final String KEY_STT_LOCAL = "stt_local";
    // 阿里云百炼 TTS（Sambert）：独立开关，与 LLM 对话解耦
    private static final String KEY_TTS_ENABLED = "tts_enabled";
    private static final String KEY_TTS_KEY = "tts_api_key";
    private static final String KEY_TTS_MODEL = "tts_model";
    private static final String DEFAULT_TTS_MODEL = "sambert-zhide-v1";
    private static final String DEFAULT_LLM_BASE = "https://api.openai.com/v1";
    private static final String DEFAULT_LLM_MODEL = "gpt-4o-mini";
    private static final String DEFAULT_SYSTEM_PROMPT =
            "你是一只可爱、活泼的橙色小狐狸宠物，说话简短、温柔、带点俏皮，每次回复不超过两句话。";
    private static final int DEFAULT_LOCAL_AI_PORT = 8000;
    private static final String AI_LOG_PATH = "/sdcard/Android/data/" + TARGET_PKG
            + "/files/aimon_hook/ai_server.log";

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }

        String baseUrl;
        String wsUrl;
        boolean disabled;
        boolean bypassDevice;
        String deviceMac;
        long deviceId;
        boolean replaceImages;
        boolean aimonMaterialYou;
        boolean captureRole;
        boolean otaExtract;
        boolean otaBlockFlash;
        boolean otaBlockAutoCheck;
        boolean localAi;
        String llmBase;
        String llmKey;
        String llmModel;
        int localAiPort;
        String systemPrompt;
        boolean sttLocal;
        boolean ttsEnabled;
        String ttsKey;
        String ttsModel;
        try {
            XSharedPreferences sp = new XSharedPreferences(MODULE_PKG, PREFS_NAME);
            disabled = sp.getBoolean(KEY_DISABLE, false);
            baseUrl = trim(sp.getString(KEY_BASE_URL, ""));
            wsUrl = trim(sp.getString(KEY_WS_URL, ""));
            bypassDevice = sp.getBoolean(KEY_BYPASS_DEVICE, true);
            deviceMac = trim(sp.getString(KEY_DEVICE_MAC, ""));
            replaceImages = sp.getBoolean(KEY_REPLACE_IMAGES, true);
            aimonMaterialYou = sp.getBoolean(KEY_AIMON_MATERIAL_YOU, false);
            captureRole = sp.getBoolean(KEY_CAPTURE_ROLE, false);
            otaExtract = sp.getBoolean(KEY_OTA_EXTRACT, true);
            otaBlockFlash = sp.getBoolean(KEY_OTA_BLOCK_FLASH, true);
            otaBlockAutoCheck = sp.getBoolean(KEY_OTA_BLOCK_AUTO_CHECK, true);
            localAi = sp.getBoolean(KEY_LOCAL_AI, false);
            llmBase = trim(sp.getString(KEY_LLM_BASE, DEFAULT_LLM_BASE));
            llmKey = trim(sp.getString(KEY_LLM_KEY, ""));
            llmModel = trim(sp.getString(KEY_LLM_MODEL, DEFAULT_LLM_MODEL));
            systemPrompt = trim(sp.getString(KEY_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT));
            sttLocal = sp.getBoolean(KEY_STT_LOCAL, false);
            ttsEnabled = sp.getBoolean(KEY_TTS_ENABLED, false);
            ttsKey = trim(sp.getString(KEY_TTS_KEY, ""));
            ttsModel = trim(sp.getString(KEY_TTS_MODEL, DEFAULT_TTS_MODEL));
            try {
                localAiPort = Integer.parseInt(trim(sp.getString(KEY_LOCAL_AI_PORT, "" + DEFAULT_LOCAL_AI_PORT)));
            } catch (NumberFormatException e) {
                localAiPort = DEFAULT_LOCAL_AI_PORT;
            }
            try {
                deviceId = Long.parseLong(trim(sp.getString(KEY_DEVICE_ID, "" + DEFAULT_DEVICE_ID)));
            } catch (NumberFormatException e) {
                deviceId = DEFAULT_DEVICE_ID;
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "读取配置失败，回退到内置默认值: " + t);
            disabled = false;
            baseUrl = "";
            wsUrl = "";
            bypassDevice = true;
            deviceMac = "";
            replaceImages = true;
            aimonMaterialYou = false;
            captureRole = false;
            otaExtract = true;
            otaBlockFlash = true;
            otaBlockAutoCheck = true;
            localAi = false;
            llmBase = DEFAULT_LLM_BASE;
            llmKey = "";
            llmModel = DEFAULT_LLM_MODEL;
            localAiPort = DEFAULT_LOCAL_AI_PORT;
            systemPrompt = DEFAULT_SYSTEM_PROMPT;
            sttLocal = false;
            ttsEnabled = false;
            ttsKey = "";
            ttsModel = DEFAULT_TTS_MODEL;
            deviceId = DEFAULT_DEVICE_ID;
        }

        // 内置 AI 服务器：开启时在本机 127.0.0.1 起 WS 服务，并把 WS 地址指向本机
        if (localAi) {
            String localWs = startLocalAi(lpparam.classLoader, llmBase, llmKey, llmModel, localAiPort,
                    systemPrompt, sttLocal, ttsEnabled, ttsKey, ttsModel);
            if (localWs != null) {
                wsUrl = localWs;
            }
        } else {
            XposedBridge.log(TAG + "内置 AI 服务器开关已关闭");
        }

        if (!disabled) {
            // 未自定义时使用实测可用的原厂备用域名
            if (baseUrl.isEmpty()) {
                baseUrl = DEFAULT_BASE_URL;
            }
            // 只填 HTTP 域名时，自动推导 WebSocket 地址（内置 AI 已覆盖则不再推导）
            if (wsUrl.isEmpty()) {
                wsUrl = deriveWsUrl(baseUrl);
            }

            final String finalBaseUrl = baseUrl;
            final String finalWsUrl = wsUrl;

            try {
                Class<?> configClass = XposedHelpers.findClass(SERVER_CONFIG, lpparam.classLoader);

                // 1) 覆盖静态字段：让 getPrivacyPolicyUrl / getTermsOfServiceUrl / getThirdInfoUrl 跟随
                if (!finalBaseUrl.isEmpty()) {
                    XposedHelpers.setStaticObjectField(configClass, "prodBaseUrl", finalBaseUrl);
                    XposedHelpers.setStaticObjectField(configClass, "ihuatekBaseUrl", finalBaseUrl);
                    XposedHelpers.setStaticObjectField(configClass, "testBaseUrl", finalBaseUrl);
                }

                // 2) hook 所有 HTTP baseUrl getter（无论当前 environment 是哪个）
                hookReturnString(configClass, "getBaseUrl", finalBaseUrl);
                hookReturnString(configClass, "getProdBaseUrl", finalBaseUrl);
                hookReturnString(configClass, "getIhuatekBaseUrl", finalBaseUrl);
                hookReturnString(configClass, "getTestBaseUrl", finalBaseUrl);

                // 3) hook WebSocket getter（方法内是硬编码常量，必须单独改返回值）
                hookReturnString(configClass, "getAIWSBaseUrl", finalWsUrl);

                XposedBridge.log(TAG + "域名 Hook 成功 | HTTP=" + finalBaseUrl + " | WS=" + finalWsUrl);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "域名 Hook 失败: " + t);
            }
        } else {
            // 域名替换关闭时，若内置 AI 开启，仍单独 hook WS 地址
            if (localAi && !wsUrl.isEmpty()) {
                try {
                    Class<?> configClass = XposedHelpers.findClass(SERVER_CONFIG, lpparam.classLoader);
                    hookReturnString(configClass, "getAIWSBaseUrl", wsUrl);
                    XposedBridge.log(TAG + "内置 AI 单独 hook WS=" + wsUrl);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "内置 AI WS Hook 失败: " + t);
                }
            }
            XposedBridge.log(TAG + "模块已在设置页关闭域名替换");
        }

        // 设备绑定校验绕过（与域名替换独立开关）
        if (bypassDevice) {
            hookDeviceBypass(lpparam, deviceMac, deviceId);
        } else {
            XposedBridge.log(TAG + "设备绑定校验绕过已关闭");
        }

        // 首页图片替换（不改 Aimon 主题配色）
        ResourceHook.install(lpparam, replaceImages);

        // Aimon 本体 Material You 动态取色（独立开关，默认关，重启 Aimon 生效）
        MaterialYouHook.install(lpparam, aimonMaterialYou);

        // 角色设定抓取（独立开关，与其它功能互不干扰）
        if (captureRole) {
            RoleCaptureHook.install(lpparam);
        } else {
            XposedBridge.log(TAG + "角色设定抓取开关已关闭");
        }

        // OTA 固件与下载链接提取（独立开关）
        OtaExtractHook.install(lpparam, otaExtract, otaBlockFlash, otaBlockAutoCheck);

        // 强制控制（游戏手柄页）：在 Aimon 进程内注册广播接收器，直发 BLE 动作 / 模拟打卡
        ForceControlHook.install(lpparam.classLoader);

        // 法务链接重定向（网页内置写死：三个 getter 原样拼接 baseUrl + /console/help/*.html，
        // 会落进后台管理系统 SPA；直接改返回值指向内置站点，始终生效，不受设置页与域名开关影响）
        try {
            Class<?> configClass = XposedHelpers.findClass(SERVER_CONFIG, lpparam.classLoader);
            hookReturnString(configClass, "getTermsOfServiceUrl", LEGAL_TERMS_URL);
            hookReturnString(configClass, "getPrivacyPolicyUrl", LEGAL_PRIVACY_URL);
            hookReturnString(configClass, "getThirdInfoUrl", LEGAL_THIRD_URL);
            XposedBridge.log(TAG + "法务链接重定向成功 | 条款=" + LEGAL_TERMS_URL
                    + " | 隐私=" + LEGAL_PRIVACY_URL + " | 第三方=" + LEGAL_THIRD_URL);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "法务链接重定向失败: " + t);
        }
    }

    /**
     * 在 OkHttpClient.Builder 的 interceptors 列表中注入自定义 Interceptor，
     * 伪造 /app-api/member/device/bind、my-list、check/{deviceSn} 的响应。
     * Builder.build() 会复制 interceptors 列表到 OkHttpClient，因此注入一次即可全局生效。
     */
    private static void hookDeviceBypass(final XC_LoadPackage.LoadPackageParam lpparam,
                                         final String deviceMac, final long deviceId) {
        try {
            final Class<?> builderCls = XposedHelpers.findClass("okhttp3.OkHttpClient$Builder", lpparam.classLoader);
            final Class<?> interceptorCls = XposedHelpers.findClass("okhttp3.Interceptor", lpparam.classLoader);
            final Object proxy = Proxy.newProxyInstance(
                    interceptorCls.getClassLoader(),
                    new Class<?>[]{interceptorCls},
                    new DeviceBypassInterceptor(lpparam.classLoader, deviceMac, deviceId));

            XposedHelpers.findAndHookMethod(builderCls, "build", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object interceptors = XposedHelpers.getObjectField(param.thisObject, "interceptors");
                        if (interceptors instanceof List) {
                            List<?> list = (List<?>) interceptors;
                            for (Object item : list) {
                                if (Proxy.isProxyClass(item.getClass())
                                        && Proxy.getInvocationHandler(item) instanceof DeviceBypassInterceptor) {
                                    return; // 已注入
                                }
                            }
                            @SuppressWarnings("unchecked")
                            List<Object> mutable = (List<Object>) interceptors;
                            mutable.add(0, proxy);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "注入拦截器失败: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "设备校验绕过 Hook 成功 | MAC=" + deviceMac + " | deviceId=" + deviceId);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "设备校验绕过 Hook 失败: " + t);
        }
    }

    private static volatile LocalAiServer localAiServer;

    /** 启动内置 AI 服务（进程内单例），返回本机 WS 基地址；失败返回 null */
    private static String startLocalAi(ClassLoader appLoader, String llmBase, String llmKey, String llmModel,
                                       int port, String prompt, boolean sttLocal,
                                       boolean ttsEnabled, String ttsKey, String ttsModel) {
        try {
            if (localAiServer != null && localAiServer.isRunning()) {
                XposedBridge.log(TAG + "内置 AI 服务已在运行，复用实例");
                return "ws://127.0.0.1:" + port;
            }
            LocalAiServer.Config cfg = new LocalAiServer.Config();
            cfg.port = port;
            cfg.llmBaseUrl = llmBase.isEmpty() ? DEFAULT_LLM_BASE : llmBase;
            cfg.llmApiKey = llmKey;
            cfg.llmModel = llmModel.isEmpty() ? DEFAULT_LLM_MODEL : llmModel;
            cfg.systemPrompt = prompt.isEmpty() ? DEFAULT_SYSTEM_PROMPT : prompt;
            cfg.sttLocal = sttLocal;
            cfg.appClassLoader = appLoader;
            cfg.ttsEnabled = ttsEnabled;
            cfg.ttsApiKey = ttsKey;
            cfg.ttsModel = ttsModel.isEmpty() ? DEFAULT_TTS_MODEL : ttsModel;
            cfg.logPath = AI_LOG_PATH;
            LocalAiServer server = new LocalAiServer(cfg);
            server.start();
            localAiServer = server;
            return "ws://127.0.0.1:" + port;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "内置 AI 服务启动失败: " + t);
            return null;
        }
    }

    private static void hookReturnString(Class<?> clazz, String methodName, final String replacement) {
        if (replacement == null || replacement.isEmpty()) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(clazz, methodName, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    param.setResult(replacement);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook " + methodName + " 失败: " + t);
        }
    }

    /** https://a.com -> wss://a.com/ws ; http://a.com -> ws://a.com/ws */
    private static String deriveWsUrl(String base) {
        String ws = base;
        if (ws.startsWith("https://")) {
            ws = "wss://" + ws.substring("https://".length());
        } else if (ws.startsWith("http://")) {
            ws = "ws://" + ws.substring("http://".length());
        }
        while (ws.endsWith("/")) {
            ws = ws.substring(0, ws.length() - 1);
        }
        return ws + "/ws";
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
