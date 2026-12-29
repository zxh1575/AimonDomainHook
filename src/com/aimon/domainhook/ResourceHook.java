package com.aimon.domainhook;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 首页图片替换 hook：
 * Compose painterResource -> Resources.getDrawable(int, Theme) -> BitmapDrawable。
 * 按资源 ID 返回自定义 BitmapDrawable 即可替换，不改原 APK、不改 Aimon 主题配色。
 * 替换图来源优先级：
 *   a. /sdcard/Android/data/com.aimon.toys/files/aimon_hook/<name>.png （免重编译热替换）
 *   b. 模块自带 assets/<name>.png
 *   c. 找不到则使用原图
 */
public class ResourceHook {

    private static final String TAG = "[AimonDomainHook] ";
    private static final String TARGET_PKG = "com.aimon.toys";

    // 首页可替换图片资源 ID -> 文件名
    private static final Map<Integer, String> IMAGE_MAP = new HashMap<>();
    static {
        IMAGE_MAP.put(0x7f08008d, "home_top");           // 顶部倾斜卡片背景
        IMAGE_MAP.put(0x7f080072, "character_default");  // 已连接卡片蓝狐狸
        IMAGE_MAP.put(0x7f08008c, "home_experience_folder"); // 经验文件夹
        IMAGE_MAP.put(0x7f080073, "common_bg_top");      // 通用顶部背景
    }

    private static final Map<String, BitmapDrawable> CACHE = new HashMap<>();

    public static void install(final XC_LoadPackage.LoadPackageParam lpparam,
                               final boolean replaceImages) {
        if (replaceImages) {
            hookImages(lpparam);
        }
    }

    private static void hookImages(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(Resources.class, "getDrawable",
                    int.class, Resources.Theme.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int id = (Integer) param.args[0];
                            String name = IMAGE_MAP.get(id);
                            if (name == null) return;
                            BitmapDrawable replacement = loadReplacement((Resources) param.thisObject, name);
                            if (replacement != null) {
                                param.setResult(replacement);
                                XposedBridge.log(TAG + "替换图片 " + name + " (id=" + id + ")");
                            }
                        }
                    });
            XposedBridge.log(TAG + "图片替换 Hook 成功，可替换: " + IMAGE_MAP.values());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "图片替换 Hook 失败: " + t);
        }
    }

    /** 优先外部热替换文件，其次模块 assets，最后返回 null 使用原图 */
    private static BitmapDrawable loadReplacement(Resources res, String name) {
        synchronized (CACHE) {
            if (CACHE.containsKey(name)) {
                return CACHE.get(name); // 若为 null 表示无替换图
            }
            Bitmap bmp = null;
            File external = new File("/sdcard/Android/data/" + TARGET_PKG
                    + "/files/aimon_hook/" + name + ".png");
            try {
                if (external.exists()) {
                    bmp = BitmapFactory.decodeStream(new FileInputStream(external));
                    XposedBridge.log(TAG + "从外部文件加载替换图: " + external.getAbsolutePath());
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "读取外部替换图失败: " + t);
            }
            if (bmp == null) {
                try {
                    InputStream is = ResourceHook.class.getClassLoader()
                            .getResourceAsStream("assets/" + name + ".png");
                    if (is != null) {
                        bmp = BitmapFactory.decodeStream(is);
                        is.close();
                        XposedBridge.log(TAG + "从模块 assets 加载替换图: " + name + ".png");
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "读取模块 assets 替换图失败: " + t);
                }
            }
            BitmapDrawable drawable = bmp == null ? null : new BitmapDrawable(res, bmp);
            CACHE.put(name, drawable);
            return drawable;
        }
    }
}
