package com.aimon.domainhook;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 强制控制：在 Aimon 进程内注册动态广播接收器，直接调用 BLE SDK 与打卡管理器。
 *
 * 设置页运行在 com.aimon.domainhook 进程，无法直接反射 com.aimon.toys 的类；
 * 因此由本 Hook 在 com.aimon.toys.GachamonApp.onCreate 时注册接收器，
 * 设置页发送显式广播（setPackage("com.aimon.toys")）即可触发：
 *   cmd=action  key=act_*             -> FissionSdkBleManage.setOrderAnim(枚举)
 *   cmd=action  key=AI_PET_ORDER_*    -> 直接按枚举名下发
 *   cmd=checkin                       -> CheckInManager.handleOnStartCheckInEventDebug()
 *   cmd=play_audio  path=...          -> 任意本地音频转 Ogg/Opus 后经 BLE 播放
 *   cmd=stop_audio                    -> 中止当前音频流
 *   cmd=status                        -> 查询 BLE 连接与打卡会话状态
 *
 * 所有动作绕过语音识别、WebSocket 和大模型，但需要 Aimon 已连接玩具蓝牙。
 */
public final class ForceControlHook {

    static final String ACTION = "com.aimon.domainhook.FORCE_CONTROL";
    static final String LOG_PATH = "/sdcard/Android/data/com.aimon.toys/files/aimon_hook/force_control.log";

    private static final String TAG = "[AimonDomainHook][ForceControl] ";
    private static final String BLE_MANAGER = "com.fission.wear.sdk.v2.FissionSdkBleManage";
    private static final String ANIM_ENUM = "com.fission.wear.sdk.v2.proto.PbApi$ai_pet_order_anim_key_t";
    private static final String CHECKIN_MANAGER = "com.aimon.toys.ble.CheckInManager";

    /** 与 AiChatApi.handleACTMessage() 完全一致的 8 个动作映射 */
    static final String[] ACTION_KEYS = {
            "act_sit", "act_down", "act_good", "act_hi",
            "act_shake", "act_jump", "act_kiss", "act_wag"
    };

    static final String[] ACTION_LABELS = {
            "坐下", "趴下", "乖", "你好", "握手", "跳", "亲亲", "摇尾巴"
    };

    static final String[] ANIM_ENUMS = {
            "AI_PET_ORDER_ANIM_SIT_DOWN", "AI_PET_ORDER_ANIM_LIE_DOWN",
            "AI_PET_ORDER_ANIM_GOOD", "AI_PET_ORDER_ANIM_SAY_HI",
            "AI_PET_ORDER_ANIM_SHAKE_HAND", "AI_PET_ORDER_ANIM_JUMP",
            "AI_PET_ORDER_ANIM_KISS", "AI_PET_ORDER_ANIM_WAG_TAIL"
    };

    private static final Map<String, String> ACTION_MAP = new HashMap<String, String>();

    static {
        for (int i = 0; i < ACTION_KEYS.length; i++) {
            ACTION_MAP.put(ACTION_KEYS[i], ANIM_ENUMS[i]);
        }
    }

    private static boolean registered = false;

    public static void install(final ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("com.aimon.toys.GachamonApp", cl, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    super.afterHookedMethod(param);
                    registerReceiver((Context) param.thisObject, cl);
                }
            });
            XposedBridge.log(TAG + "强制控制 Hook 已安装，等待 Aimon 启动后注册接收器");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "安装失败: " + t);
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private static void registerReceiver(final Context ctx, final ClassLoader cl) {
        if (registered) return;
        try {
            IntentFilter filter = new IntentFilter(ACTION);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, final Intent intent) {
                    final String cmd = intent.getStringExtra("cmd");
                    final String key = intent.getStringExtra("key");
                    final String path = intent.getStringExtra("path");
                    if (cmd == null) return;
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            handle(cl, cmd, key, path);
                        }
                    }, "aimon-force-control").start();
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter);
            }
            registered = true;
            appendLog("强制控制接收器已注册（Aimon 进程）");
            XposedBridge.log(TAG + "接收器已注册");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "注册接收器失败: " + t);
            appendLog("接收器注册失败: " + t);
        }
    }

    private static void handle(ClassLoader cl, String cmd, String key, String path) {
        try {
            if ("status".equals(cmd)) {
                Object ble = XposedHelpers.callStaticMethod(XposedHelpers.findClass(BLE_MANAGER, cl), "getInstance");
                boolean connected = Boolean.TRUE.equals(XposedHelpers.callMethod(ble, "isConnected"));
                boolean running = false;
                try {
                    Object mgr = XposedHelpers.getStaticObjectField(
                            XposedHelpers.findClass(CHECKIN_MANAGER, cl), "INSTANCE");
                    running = Boolean.TRUE.equals(XposedHelpers.callMethod(mgr, "isCheckInRunning"));
                } catch (Throwable ignored) {
                }
                appendLog("状态查询: BLE=" + (connected ? "已连接" : "未连接")
                        + " | 打卡会话=" + (running ? "进行中" : "空闲")
                        + " | 动作枚举=" + ANIM_ENUMS.length + " 个");
                return;
            }

            if ("action".equals(cmd)) {
                String enumName = ACTION_MAP.get(key);
                if (enumName == null && key != null && key.startsWith("AI_PET_ORDER_ANIM_")) {
                    enumName = key;
                }
                if (enumName == null) {
                    appendLog("未知动作 key: " + key + "（可用 act_* 或 AI_PET_ORDER_ANIM_*）");
                    return;
                }
                Class<?> enumCls = XposedHelpers.findClass(ANIM_ENUM, cl);
                Object enumVal = XposedHelpers.getStaticObjectField(enumCls, enumName);
                Object ble = XposedHelpers.callStaticMethod(XposedHelpers.findClass(BLE_MANAGER, cl), "getInstance");
                boolean connected = Boolean.TRUE.equals(XposedHelpers.callMethod(ble, "isConnected"));
                XposedHelpers.callMethod(ble, "setOrderAnim", enumVal);
                appendLog("下发强制动作: " + key + " -> " + enumName
                        + (connected ? "（BLE 已连接）" : "（警告：BLE 未连接，指令可能无法送达）"));
                return;
            }

            if ("play_audio".equals(cmd)) {
                String result = AudioPlayback.play(cl, path);
                appendLog("播放本地音频: " + result);
                if (path != null) {
                    try { new File(path).delete(); } catch (Throwable ignored) {}
                }
                return;
            }

            if ("stop_audio".equals(cmd)) {
                appendLog("停止音频: " + AudioPlayback.stop(cl));
                return;
            }

            if ("checkin".equals(cmd)) {
                Object mgr = XposedHelpers.getStaticObjectField(
                        XposedHelpers.findClass(CHECKIN_MANAGER, cl), "INSTANCE");
                XposedHelpers.callMethod(mgr, "handleOnStartCheckInEventDebug");
                appendLog("已触发模拟打卡（CheckInManager.handleOnStartCheckInEventDebug，内置调试坐标）");
                return;
            }

            appendLog("未知控制指令: " + cmd);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "执行 " + cmd + " 失败: " + t);
            appendLog("执行 " + cmd + " 失败: " + t);
        }
    }

    private static void appendLog(String line) {
        try {
            File dir = new File(LOG_PATH).getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            File f = new File(LOG_PATH);
            if (f.length() > 100 * 1024) {
                FileOutputStream truncate = new FileOutputStream(f, false);
                truncate.write("(日志已自动截断)\n".getBytes("UTF-8"));
                truncate.close();
            }
            String stamp = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write(("[" + stamp + "] " + line + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
    }
}
