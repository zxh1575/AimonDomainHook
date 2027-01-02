package com.aimon.domainhook;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 让 Aimon 本体启用 Material You 动态取色（Android 12+）。
 *
 * 原包 com.aimon.toys.ui.theme.ThemeKt.GachamonTheme(darkTheme, dynamicColor, content, ...)
 * 已经内置 androidx.compose.material3.DynamicTonalPaletteKt.dynamicDarkColorScheme /
 * dynamicLightColorScheme 分支，只是入口调用时把 dynamicColor 固定传了 false。
 * 本 Hook 在开关打开时把第二个参数改为 true，即可跟随系统壁纸与深浅色动态取色，
 * 无需改动原包、无需替换资源。
 */
public final class MaterialYouHook {

    private static final String TAG = "[AimonDomainHook][MaterialYou] ";
    private static final String THEME_CLASS = "com.aimon.toys.ui.theme.ThemeKt";
    private static final String THEME_METHOD = "GachamonTheme";

    private MaterialYouHook() {}

    public static void install(XC_LoadPackage.LoadPackageParam lpparam, boolean enabled) {
        if (!enabled) {
            XposedBridge.log(TAG + "Aimon Material You 开关已关闭");
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(THEME_CLASS, lpparam.classLoader, THEME_METHOD,
                    boolean.class, boolean.class,
                    "kotlin.jvm.functions.Function2",
                    "androidx.compose.runtime.Composer",
                    int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.args[1] = Boolean.TRUE;
                        }
                    });
            XposedBridge.log(TAG + "Aimon Material You 已启用（GachamonTheme.dynamicColor=true）");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Hook 失败: " + t);
        }
    }
}
