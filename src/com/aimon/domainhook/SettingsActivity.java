package com.aimon.domainhook;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 模块配置页：采用 Material You 动态取色主题（跟随系统壁纸与深浅色）。
 * 默认已填入实测可用的原厂备用环境 https://aimon.ihuatek.com，
 * 保存后把 SharedPreferences 文件设为全局可读，保证目标进程中的 hook 能读取到配置。
 */
public class SettingsActivity extends Activity {

    private static final String PREFS_NAME = "aimon_config";
    private static final String KEY_BASE_URL = "base_url";
    private static final String KEY_WS_URL = "ws_url";
    private static final String KEY_DISABLE = "disabled";
    private static final String KEY_BYPASS_DEVICE = "bypass_device";
    private static final String KEY_DEVICE_MAC = "device_mac";
    private static final String KEY_DEVICE_ID = "device_id";
    private static final String KEY_REPLACE_IMAGES = "replace_images";
    private static final String KEY_AIMON_MATERIAL_YOU = "aimon_material_you";
    private static final String KEY_CAPTURE_ROLE = "capture_role";
    private static final String KEY_OTA_EXTRACT = "ota_extract";
    private static final String KEY_OTA_BLOCK_FLASH = "ota_block_flash";
    private static final String KEY_OTA_BLOCK_AUTO_CHECK = "ota_block_auto_check";
    private static final String KEY_LOCAL_AI = "local_ai";
    private static final String KEY_LLM_BASE = "llm_base_url";
    private static final String KEY_LLM_KEY = "llm_api_key";
    private static final String KEY_LLM_MODEL = "llm_model";
    private static final String KEY_LOCAL_AI_PORT = "local_ai_port";
    private static final String KEY_SYSTEM_PROMPT = "system_prompt";
    private static final String KEY_STT_LOCAL = "stt_local";
    private static final String KEY_TTS_ENABLED = "tts_enabled";
    private static final String KEY_TTS_KEY = "tts_api_key";
    private static final String KEY_TTS_MODEL = "tts_model";
    private static final String DEFAULT_TTS_MODEL = "sambert-zhide-v1";

    private static final String DEFAULT_BASE = "https://aimon.ihuatek.com";
    private static final String DEFAULT_WS = "wss://aimon.ihuatek.com/ws";
    // 自制服务器地址由构建时 local.properties 注入，公开源码中不含个人域名
    private static final String CUSTOM_BASE = BuildConfig.CUSTOM_SERVER_URL;
    private static final String DEFAULT_MAC = "";
    private static final String DEFAULT_DEVICE_ID = "10001";
    private static final String DEFAULT_LLM_BASE = "https://api.openai.com/v1";
    private static final String DEFAULT_LLM_MODEL = "gpt-4o-mini";
    private static final String DEFAULT_AI_PORT = "8000";
    private static final String DEFAULT_SYSTEM_PROMPT =
            "你是一只可爱、活泼的橙色小狐狸宠物，说话简短、温柔、带点俏皮，每次回复不超过两句话。";
    private static final String AI_LOG_PATH = "/sdcard/Android/data/com.aimon.toys/files/aimon_hook/ai_server.log";
    private static final String ROLE_LOG_PATH = "/sdcard/Android/data/com.aimon.toys/files/aimon_hook/role_capture.log";
    private static final int REQ_IMPORT_STT = 4201;
    private static final int REQ_PICK_AUDIO = 4202;
    private static final String AUDIO_TMP_PATH = "/data/local/tmp/aimon_hook_audio.bin";
    private static final int MAX_AUDIO_BYTES = 20 * 1024 * 1024;
    private static final String STT_TMP_ZIP = "/data/local/tmp/aimon_stt_import.zip";
    private static final String STT_STAGE = "/data/local/tmp/aimon_stt_stage";

    /** 底部导航栏与分页一一对应（Material You 动态取色） */
    private static final int[] NAV_TAB_IDS = {
            R.id.nav_connection, R.id.nav_ai, R.id.nav_voice, R.id.nav_capture,
            R.id.nav_ota, R.id.nav_control
    };
    private static final int[] NAV_ICON_IDS = {
            R.id.nav_connection_icon, R.id.nav_ai_icon, R.id.nav_voice_icon,
            R.id.nav_capture_icon, R.id.nav_ota_icon, R.id.nav_control_icon
    };
    private static final int[] NAV_LABEL_IDS = {
            R.id.nav_connection_label, R.id.nav_ai_label, R.id.nav_voice_label,
            R.id.nav_capture_label, R.id.nav_ota_label, R.id.nav_control_label
    };
    private static final int[] NAV_PAGE_IDS = {
            R.id.page_connection, R.id.page_ai, R.id.page_voice, R.id.page_capture,
            R.id.page_ota, R.id.page_control
    };
    private static final int[] FORCE_ACTION_BTN_IDS = {
            R.id.btn_act_sit, R.id.btn_act_down, R.id.btn_act_good, R.id.btn_act_hi,
            R.id.btn_act_shake, R.id.btn_act_jump, R.id.btn_act_kiss, R.id.btn_act_wag
    };
    private int currentTab = 0;

    private Button btnServerIhuatek;
    private Button btnServerCustom;
    private TextView tvServerPresetHint;
    private EditText etBaseUrl;
    private EditText etWsUrl;
    private Switch cbDisable;
    private Switch cbBypassDevice;
    private EditText etDeviceMac;
    private Switch cbReplaceImages;
    private Switch swAimonMaterialYou;
    private Switch swCaptureRole;
    private Switch swOtaExtract;
    private Switch swOtaBlockAutoCheck;
    private Switch swOtaBlockFlash;
    private Switch swLocalAi;
    private EditText etLlmBase;
    private EditText etLlmKey;
    private EditText etLlmModel;
    private EditText etAiPort;
    private EditText etSystemPrompt;
    private Switch swSttLocal;
    private Switch swTtsEnabled;
    private EditText etTtsKey;
    private EditText etTtsModel;
    private TextView tvStatus;
    private TextView tvTerminal;
    private TextView tvRoleCapture;
    private TextView tvOtaInfo;
    private TextView tvControlStatus;
    private TextView tvControlLog;
    private EditText etForceKey;
    private TextView tvSttStatus;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        btnServerIhuatek = findViewById(R.id.btn_server_ihuatek);
        btnServerCustom = findViewById(R.id.btn_server_custom);
        tvServerPresetHint = findViewById(R.id.tv_server_preset_hint);
        etBaseUrl = findViewById(R.id.et_base_url);
        etWsUrl = findViewById(R.id.et_ws_url);
        cbDisable = findViewById(R.id.cb_disable);
        cbBypassDevice = findViewById(R.id.cb_bypass_device);
        etDeviceMac = findViewById(R.id.et_device_mac);
        cbReplaceImages = findViewById(R.id.cb_replace_images);
        swAimonMaterialYou = findViewById(R.id.sw_aimon_material_you);
        swCaptureRole = findViewById(R.id.sw_capture_role);
        swOtaExtract = findViewById(R.id.sw_ota_extract);
        swOtaBlockAutoCheck = findViewById(R.id.sw_ota_block_auto_check);
        swOtaBlockFlash = findViewById(R.id.sw_ota_block_flash);
        swLocalAi = findViewById(R.id.sw_local_ai);
        etLlmBase = findViewById(R.id.et_llm_base);
        etLlmKey = findViewById(R.id.et_llm_key);
        etLlmModel = findViewById(R.id.et_llm_model);
        etAiPort = findViewById(R.id.et_local_ai_port);
        etSystemPrompt = findViewById(R.id.et_system_prompt);
        swSttLocal = findViewById(R.id.sw_stt_local);
        swTtsEnabled = findViewById(R.id.sw_tts_enabled);
        etTtsKey = findViewById(R.id.et_tts_key);
        etTtsModel = findViewById(R.id.et_tts_model);
        tvStatus = findViewById(R.id.tv_status);
        tvTerminal = findViewById(R.id.tv_terminal);
        tvRoleCapture = findViewById(R.id.tv_role_capture);
        tvOtaInfo = findViewById(R.id.tv_ota_info);
        tvControlStatus = findViewById(R.id.tv_control_status);
        tvControlLog = findViewById(R.id.tv_control_log);
        etForceKey = findViewById(R.id.et_force_key);
        tvSttStatus = findViewById(R.id.tv_stt_status);

        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        etBaseUrl.setText(sp.getString(KEY_BASE_URL, DEFAULT_BASE));
        etWsUrl.setText(sp.getString(KEY_WS_URL, DEFAULT_WS));
        cbDisable.setChecked(sp.getBoolean(KEY_DISABLE, false));
        cbBypassDevice.setChecked(sp.getBoolean(KEY_BYPASS_DEVICE, true));
        etDeviceMac.setText(sp.getString(KEY_DEVICE_MAC, DEFAULT_MAC));
        cbReplaceImages.setChecked(sp.getBoolean(KEY_REPLACE_IMAGES, true));
        swAimonMaterialYou.setChecked(sp.getBoolean(KEY_AIMON_MATERIAL_YOU, false));
        swCaptureRole.setChecked(sp.getBoolean(KEY_CAPTURE_ROLE, false));
        swOtaExtract.setChecked(sp.getBoolean(KEY_OTA_EXTRACT, true));
        swOtaBlockAutoCheck.setChecked(sp.getBoolean(KEY_OTA_BLOCK_AUTO_CHECK, true));
        swOtaBlockFlash.setChecked(sp.getBoolean(KEY_OTA_BLOCK_FLASH, true));
        swLocalAi.setChecked(sp.getBoolean(KEY_LOCAL_AI, false));
        etLlmBase.setText(sp.getString(KEY_LLM_BASE, DEFAULT_LLM_BASE));
        etLlmKey.setText(sp.getString(KEY_LLM_KEY, ""));
        etLlmModel.setText(sp.getString(KEY_LLM_MODEL, DEFAULT_LLM_MODEL));
        etAiPort.setText(sp.getString(KEY_LOCAL_AI_PORT, DEFAULT_AI_PORT));
        etSystemPrompt.setText(sp.getString(KEY_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT));
        swSttLocal.setChecked(sp.getBoolean(KEY_STT_LOCAL, false));
        swTtsEnabled.setChecked(sp.getBoolean(KEY_TTS_ENABLED, false));
        etTtsKey.setText(sp.getString(KEY_TTS_KEY, ""));
        etTtsModel.setText(sp.getString(KEY_TTS_MODEL, DEFAULT_TTS_MODEL));
        setupServerPresets();
        refreshStatus();
        refreshTerminal();
        refreshRoleCapture();
        refreshOtaInfo();

        findViewById(R.id.btn_save).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveConfig();
                Toast.makeText(SettingsActivity.this, "已保存，请强制停止 Aimon 后重新打开", Toast.LENGTH_LONG).show();
            }
        });

        findViewById(R.id.btn_reset).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                etBaseUrl.setText(DEFAULT_BASE);
                etWsUrl.setText(DEFAULT_WS);
                cbDisable.setChecked(false);
                cbBypassDevice.setChecked(true);
                etDeviceMac.setText(DEFAULT_MAC);
                cbReplaceImages.setChecked(true);
                swAimonMaterialYou.setChecked(false);
                swCaptureRole.setChecked(false);
                swOtaExtract.setChecked(true);
                swOtaBlockAutoCheck.setChecked(true);
                swOtaBlockFlash.setChecked(true);
        swLocalAi.setChecked(false);
        swSttLocal.setChecked(false);
        etLlmBase.setText(DEFAULT_LLM_BASE);
                etLlmKey.setText("");
                etLlmModel.setText(DEFAULT_LLM_MODEL);
                etAiPort.setText(DEFAULT_AI_PORT);
                etSystemPrompt.setText(DEFAULT_SYSTEM_PROMPT);
                swTtsEnabled.setChecked(false);
                etTtsKey.setText("");
                etTtsModel.setText(DEFAULT_TTS_MODEL);
                saveConfig();
                Toast.makeText(SettingsActivity.this, "已恢复默认配置，请强制停止 Aimon 后重新打开", Toast.LENGTH_SHORT).show();
            }
        });

        cbDisable.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_DISABLE, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
            }
        });

        swLocalAi.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_LOCAL_AI, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
            }
        });

        swSttLocal.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_STT_LOCAL, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
            }
        });

        swTtsEnabled.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_TTS_ENABLED, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
            }
        });

        swCaptureRole.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_CAPTURE_ROLE, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
                if (isChecked) {
                    Toast.makeText(SettingsActivity.this, "已开启，请重启 Aimon 并进入主页面后点「刷新抓取」", Toast.LENGTH_LONG).show();
                }
            }
        });

        findViewById(R.id.btn_refresh_role).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshRoleCapture();
            }
        });

        findViewById(R.id.btn_clear_role).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSuInBackground(": > \"" + ROLE_LOG_PATH + "\"; echo cleared", new SuCallback() {
                    @Override
                    public void onDone(String out) {
                        tvRoleCapture.setText("抓取日志已清空");
                    }
                });
            }
        });

        findViewById(R.id.btn_apply_role).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyCapturedRole();
            }
        });

        findViewById(R.id.btn_refresh_log).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshTerminal();
            }
        });

        findViewById(R.id.btn_clear_log).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSuInBackground(": > \"" + AI_LOG_PATH + "\"; echo cleared", new SuCallback() {
                    @Override
                    public void onDone(String out) {
                        tvTerminal.setText("日志已清空");
                    }
                });
            }
        });

        findViewById(R.id.btn_restart_aimon).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveConfig();
                Toast.makeText(SettingsActivity.this, "正在用 root 重启 Aimon…", Toast.LENGTH_SHORT).show();
                runSuInBackground("am force-stop com.aimon.toys; sleep 1; monkey -p com.aimon.toys -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; echo restarted",
                        new SuCallback() {
                            @Override
                            public void onDone(String out) {
                                Toast.makeText(SettingsActivity.this, "已重启 Aimon，稍等片刻后点「刷新日志」", Toast.LENGTH_LONG).show();
                                refreshTerminal();
                            }
                        });
            }
        });

        swOtaExtract.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_OTA_EXTRACT, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
            }
        });

        swOtaBlockAutoCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_OTA_BLOCK_AUTO_CHECK, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
            }
        });

        swOtaBlockFlash.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putBoolean(KEY_OTA_BLOCK_FLASH, isChecked).apply();
                makePrefsReadable();
                refreshStatus();
            }
        });

        findViewById(R.id.btn_refresh_ota).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshOtaInfo();
            }
        });

        findViewById(R.id.btn_export_ota).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String cmd = "mkdir -p /sdcard/Download/aimon_ota && cp -r \""
                        + OtaExtractHook.EXTRACT_DIR + "/.\" /sdcard/Download/aimon_ota/ && echo ok";
                runSuInBackground(cmd, new SuCallback() {
                    @Override
                    public void onDone(String out) {
                        Toast.makeText(SettingsActivity.this,
                                "已导出到 /sdcard/Download/aimon_ota/", Toast.LENGTH_LONG).show();
                    }
                });
            }
        });

        findViewById(R.id.btn_clear_ota).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String cmd = "rm -rf \"" + OtaExtractHook.EXTRACT_DIR + "\"; : > \""
                        + OtaExtractHook.LOG_PATH + "\"; rm -f \"" + OtaExtractHook.TASK_JSON_PATH
                        + "\" \"" + OtaExtractHook.URL_PATH + "\"; echo cleared";
                runSuInBackground(cmd, new SuCallback() {
                    @Override
                    public void onDone(String out) {
                        tvOtaInfo.setText("提取记录已清空");
                    }
                });
            }
        });

        setupSttImport();
        setupForceControls();

        setupBottomNav();
    }

    /** 离线 STT 资源包按需导入/删除（APK 不含 66MB 模型与 17MB so） */
    private void setupSttImport() {
        findViewById(R.id.btn_import_stt).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent picker = new Intent(Intent.ACTION_GET_CONTENT);
                picker.setType("application/zip");
                picker.addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(Intent.createChooser(picker, "选择 AimonSTT-Pack.zip"), REQ_IMPORT_STT);
                } catch (Throwable t) {
                    Toast.makeText(SettingsActivity.this, "无法打开文件选择器: " + t, Toast.LENGTH_LONG).show();
                }
            }
        });

        findViewById(R.id.btn_remove_stt).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSuInBackground("rm -rf \"" + LocalStt.STT_ROOT + "\"; echo removed", new SuCallback() {
                    @Override
                    public void onDone(String out) {
                        Toast.makeText(SettingsActivity.this, "已删除 STT 包，建议同时关闭离线 STT 开关", Toast.LENGTH_LONG).show();
                        refreshSttStatus();
                    }
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == REQ_PICK_AUDIO) {
            importAndPlayAudio(uri);
            return;
        }
        if (requestCode != REQ_IMPORT_STT) return;
        tvSttStatus.setText("资源包状态：正在解压导入，请稍候…");
        runInBackground(new Runnable() {
            @Override
            public void run() {
                final String err = importSttZip(uri);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (err == null) {
                            Toast.makeText(SettingsActivity.this,
                                    "STT 包导入完成，请开启「离线中文 STT」并重启 Aimon", Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(SettingsActivity.this,
                                    "导入失败：" + err, Toast.LENGTH_LONG).show();
                        }
                        refreshSttStatus();
                    }
                });
            }
        });
    }

    /** 复制选中的 zip -> 在 /data/local/tmp 解压 -> 用 root 安装到 Aimon 私有目录 */
    private String importSttZip(Uri uri) {
        InputStream is = null;
        OutputStream os = null;
        try {
            File tmpZip = new File(STT_TMP_ZIP);
            is = getContentResolver().openInputStream(uri);
            if (is == null) return "无法读取所选文件";
            os = new FileOutputStream(tmpZip, false);
            byte[] buf = new byte[65536];
            int n;
            long total = 0;
            while ((n = is.read(buf)) > 0) {
                os.write(buf, 0, n);
                total += n;
            }
            os.close();
            os = null;
            is.close();
            is = null;
            if (total < 10 * 1024 * 1024 || total > 300 * 1024 * 1024) {
                tmpZip.delete();
                return "文件体积异常（" + (total / 1024 / 1024) + "MB），请选择 AimonSTT-Pack.zip";
            }

            File stage = new File(STT_STAGE);
            deleteRecursive(stage);
            if (!stage.mkdirs()) return "无法创建临时解压目录";
            ZipInputStream zis = new ZipInputStream(new FileInputStream(tmpZip));
            try {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (name.startsWith("/") || name.contains("..")) continue;
                    File out = new File(stage, name);
                    if (entry.isDirectory()) {
                        out.mkdirs();
                    } else {
                        File parent = out.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        FileOutputStream fos = new FileOutputStream(out, false);
                        try {
                            while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                        } finally {
                            fos.close();
                        }
                    }
                    zis.closeEntry();
                }
            } finally {
                zis.close();
            }
            if (!new File(stage, "vosk-model/am/final.mdl").exists()
                    || !new File(stage, "lib/" + Build.CPU_ABI + "/libvosk.so").exists()) {
                return "zip 内容不完整或缺少当前设备 ABI（" + Build.CPU_ABI + "）的 so";
            }

            String cmd = "mkdir -p \"" + LocalStt.STT_ROOT + "\" && "
                    + "rm -rf \"" + LocalStt.STT_ROOT + "/vosk-model\" \"" + LocalStt.STT_ROOT + "/lib\" && "
                    + "cp -r \"" + STT_STAGE + "/vosk-model\" \"" + STT_STAGE + "/lib\" \""
                    + LocalStt.STT_ROOT + "/\" && chmod -R 755 \"" + LocalStt.STT_ROOT + "\" && echo ok";
            String res = runSu(cmd);
            deleteRecursive(stage);
            tmpZip.delete();
            if (res == null || !res.contains("ok")) {
                return "写入 Aimon 私有目录失败，请确认已授予 root 权限";
            }
            return null;
        } catch (Throwable t) {
            return String.valueOf(t);
        } finally {
            if (is != null) try { is.close(); } catch (Throwable ignored) {}
            if (os != null) try { os.close(); } catch (Throwable ignored) {}
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private void refreshSttStatus() {
        runInBackground(new Runnable() {
            @Override
            public void run() {
                final String status = readSttStatus();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        tvSttStatus.setText(status);
                    }
                });
            }
        });
    }

    private String readSttStatus() {
        String exists = runSu("[ -f \"" + LocalStt.STT_ROOT + "/vosk-model/am/final.mdl\" ] && "
                + "[ -f \"" + LocalStt.STT_ROOT + "/lib/" + Build.CPU_ABI + "/libvosk.so\" ] && echo YES || echo NO");
        if ("YES".equals(exists)) {
            String size = runSu("du -sh \"" + LocalStt.STT_ROOT + "\" 2>/dev/null | cut -f1");
            String suffix = (size == null || size.trim().isEmpty()) ? "" : "（" + size.trim() + "）";
            return "资源包状态：已导入" + suffix + "，ABI=" + Build.CPU_ABI;
        }
        return "资源包状态：未导入（APK 已瘦身，不含 STT 模型与 so）";
    }

    /** 强制控制页：动作按钮、自定义 key、状态查询、模拟打卡、日志操作 */
    private void setupForceControls() {
        for (int i = 0; i < FORCE_ACTION_BTN_IDS.length; i++) {
            final String key = ForceControlHook.ACTION_KEYS[i];
            final String label = ForceControlHook.ACTION_LABELS[i];
            findViewById(FORCE_ACTION_BTN_IDS[i]).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    sendForceCommand("action", key);
                    Toast.makeText(SettingsActivity.this, "已下发：" + label + " (" + key + ")", Toast.LENGTH_SHORT).show();
                }
            });
        }

        findViewById(R.id.btn_force_key).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String key = etForceKey.getText().toString().trim();
                if (key.isEmpty()) {
                    Toast.makeText(SettingsActivity.this, "请输入 act_* 或 AI_PET_ORDER_ANIM_*", Toast.LENGTH_SHORT).show();
                    return;
                }
                sendForceCommand("action", key);
                Toast.makeText(SettingsActivity.this, "已下发：" + key, Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btn_control_status).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendForceCommand("status", null);
                Toast.makeText(SettingsActivity.this, "已发送状态查询，请查看控制日志", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btn_force_checkin).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendForceCommand("checkin", null);
                Toast.makeText(SettingsActivity.this, "已触发模拟打卡（会写入服务器打卡记录）", Toast.LENGTH_LONG).show();
            }
        });

        findViewById(R.id.btn_play_audio).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent picker = new Intent(Intent.ACTION_GET_CONTENT);
                picker.setType("audio/*");
                picker.addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(Intent.createChooser(picker, "选择要播放的音频"), REQ_PICK_AUDIO);
                } catch (Throwable t) {
                    Toast.makeText(SettingsActivity.this, "无法打开文件选择器: " + t, Toast.LENGTH_LONG).show();
                }
            }
        });

        findViewById(R.id.btn_stop_audio).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendForceCommand("stop_audio", null, null);
                Toast.makeText(SettingsActivity.this, "已发送停止播放指令", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btn_refresh_control_log).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshControlLog();
            }
        });

        findViewById(R.id.btn_clear_control_log).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSuInBackground(": > \"" + ForceControlHook.LOG_PATH + "\"; echo cleared", new SuCallback() {
                    @Override
                    public void onDone(String out) {
                        tvControlLog.setText("控制日志已清空");
                        tvControlStatus.setText("尚未查询");
                    }
                });
            }
        });
    }

    /** 发送显式广播到 Aimon 进程，由 ForceControlHook 注册的接收器执行 */
    private void sendForceCommand(final String cmd, final String key) {
        sendForceCommand(cmd, key, null);
    }

    private void sendForceCommand(final String cmd, final String key, final String path) {
        Intent intent = new Intent(ForceControlHook.ACTION).setPackage("com.aimon.toys");
        intent.putExtra("cmd", cmd);
        if (key != null) intent.putExtra("key", key);
        if (path != null) intent.putExtra("path", path);
        sendBroadcast(intent);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshControlLog();
            }
        }, 600);
    }

    /** 读取选中的音频并用 root 写入 /data/local/tmp，再通知 Aimon 进程解码播放 */
    private void importAndPlayAudio(final Uri uri) {
        Toast.makeText(this, "正在读取音频并转码下发，请稍候…", Toast.LENGTH_SHORT).show();
        runInBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream is = getContentResolver().openInputStream(uri);
                    if (is == null) throw new IllegalStateException("无法读取所选音频");
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        if (bos.size() + n > MAX_AUDIO_BYTES) {
                            is.close();
                            throw new IllegalStateException("音频超过 20MB 限制");
                        }
                        bos.write(buf, 0, n);
                    }
                    is.close();
                    byte[] data = bos.toByteArray();
                    if (data.length < 16) throw new IllegalStateException("音频文件为空");

                    Process p = Runtime.getRuntime().exec(new String[]{
                            "su", "-c", "cat > \"" + AUDIO_TMP_PATH + "\" && chmod 644 \"" + AUDIO_TMP_PATH + "\""
                    });
                    OutputStream os = p.getOutputStream();
                    os.write(data);
                    os.close();
                    int rc = p.waitFor();
                    if (rc != 0) throw new IllegalStateException("写入临时音频失败（需要 root）");

                    sendForceCommand("play_audio", null, AUDIO_TMP_PATH);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(SettingsActivity.this,
                                    "已下发播放指令，请查看控制日志", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Throwable t) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(SettingsActivity.this,
                                    "播放失败：" + t, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        });
    }

    /** 刷新强制控制日志，并把最后一行同步到状态栏 */
    private void refreshControlLog() {
        runInBackground(new Runnable() {
            @Override
            public void run() {
                final String text = readControlLog();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        tvControlLog.setText(text);
                        String[] lines = text.split("\n");
                        if (lines.length > 0) {
                            String last = lines[lines.length - 1].trim();
                            if (!last.isEmpty() && !last.startsWith("等待操作")) {
                                tvControlStatus.setText(last);
                            }
                        }
                    }
                });
            }
        });
    }

    private String readControlLog() {
        String direct = readFile(ForceControlHook.LOG_PATH, 6000);
        if (direct != null) return direct;
        String su = runSu("cat \"" + ForceControlHook.LOG_PATH + "\" 2>/dev/null");
        if (su != null && !su.trim().isEmpty()) return su;
        return "等待操作…\n重启 Aimon 后点上方按钮，执行结果会显示在这里。\n（若读取不到，请确认已授予 root 权限）";
    }

    /** 初始化底部导航栏并默认选中「连接」页 */
    private void setupBottomNav() {
        for (int i = 0; i < NAV_TAB_IDS.length; i++) {
            final int index = i;
            findViewById(NAV_TAB_IDS[i]).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab(index);
                }
            });
        }
        selectTab(0);
    }

    /** 切换导航页，并同步 Material You 选中态（胶囊背景 + 图标/文字取色） */
    private void selectTab(int index) {
        if (index < 0 || index >= NAV_TAB_IDS.length) return;
        currentTab = index;
        if (getCurrentFocus() != null) getCurrentFocus().clearFocus();
        int activeColor = getResources().getColor(R.color.md_on_secondary_container);
        int inactiveColor = getResources().getColor(R.color.md_on_surface_variant);
        for (int i = 0; i < NAV_TAB_IDS.length; i++) {
            boolean selected = (i == index);
            findViewById(NAV_TAB_IDS[i]).setBackgroundResource(selected ? R.drawable.bg_nav_active : 0);
            findViewById(NAV_PAGE_IDS[i]).setVisibility(selected ? View.VISIBLE : View.GONE);
            ImageView icon = findViewById(NAV_ICON_IDS[i]);
            TextView label = findViewById(NAV_LABEL_IDS[i]);
            if (icon != null) icon.setColorFilter(selected ? activeColor : inactiveColor);
            if (label != null) label.setTextColor(selected ? activeColor : inactiveColor);
        }
    }

    @Override
    public void onBackPressed() {
        if (currentTab != 0) {
            selectTab(0);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshTerminal();
        refreshRoleCapture();
        refreshOtaInfo();
        refreshControlLog();
        refreshSttStatus();
    }

    private void saveConfig() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString(KEY_BASE_URL, etBaseUrl.getText().toString().trim())
                .putString(KEY_WS_URL, etWsUrl.getText().toString().trim())
                .putBoolean(KEY_DISABLE, cbDisable.isChecked())
                .putBoolean(KEY_BYPASS_DEVICE, cbBypassDevice.isChecked())
                .putString(KEY_DEVICE_MAC, etDeviceMac.getText().toString().trim())
                .putString(KEY_DEVICE_ID, DEFAULT_DEVICE_ID)
                .putBoolean(KEY_REPLACE_IMAGES, cbReplaceImages.isChecked())
                .putBoolean(KEY_AIMON_MATERIAL_YOU, swAimonMaterialYou.isChecked())
                .putBoolean(KEY_CAPTURE_ROLE, swCaptureRole.isChecked())
                .putBoolean(KEY_OTA_EXTRACT, swOtaExtract.isChecked())
                .putBoolean(KEY_OTA_BLOCK_AUTO_CHECK, swOtaBlockAutoCheck.isChecked())
                .putBoolean(KEY_OTA_BLOCK_FLASH, swOtaBlockFlash.isChecked())
                .putBoolean(KEY_LOCAL_AI, swLocalAi.isChecked())
                .putString(KEY_LLM_BASE, etLlmBase.getText().toString().trim())
                .putString(KEY_LLM_KEY, etLlmKey.getText().toString().trim())
                .putString(KEY_LLM_MODEL, etLlmModel.getText().toString().trim())
                .putString(KEY_LOCAL_AI_PORT, etAiPort.getText().toString().trim())
                .putString(KEY_SYSTEM_PROMPT, etSystemPrompt.getText().toString().trim())
                .putBoolean(KEY_STT_LOCAL, swSttLocal.isChecked())
                .putBoolean(KEY_TTS_ENABLED, swTtsEnabled.isChecked())
                .putString(KEY_TTS_KEY, etTtsKey.getText().toString().trim())
                .putString(KEY_TTS_MODEL, etTtsModel.getText().toString().trim())
                .apply();
        makePrefsReadable();
        refreshStatus();
    }

    /** 服务器预设切换：原厂备用 ihuatek / 自制服务器（地址由构建时 local.properties 注入） */
    private void setupServerPresets() {
        String base = etBaseUrl.getText().toString().trim();
        String preset = (!CUSTOM_BASE.isEmpty() && normUrl(base).equals(normUrl(CUSTOM_BASE)))
                ? "custom" : "ihuatek";
        updateServerPresetUI(preset);
        btnServerIhuatek.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyServerPreset("ihuatek");
            }
        });
        btnServerCustom.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (CUSTOM_BASE.isEmpty()) {
                    Toast.makeText(SettingsActivity.this,
                            "未内置自制服务器地址：请在下方手动填写，或编译时在 local.properties 设置 custom.server.url",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                applyServerPreset("custom");
            }
        });
    }

    private void applyServerPreset(String preset) {
        boolean ihuatek = "ihuatek".equals(preset);
        etBaseUrl.setText(ihuatek ? DEFAULT_BASE : CUSTOM_BASE);
        etWsUrl.setText(ihuatek ? DEFAULT_WS : deriveWsUrl(CUSTOM_BASE));
        updateServerPresetUI(preset);
        saveConfig();
        Toast.makeText(this, "已切换至" + (ihuatek ? "原厂备用服务器" : "自制服务器")
                + "，请强制停止 Aimon 后重新打开", Toast.LENGTH_LONG).show();
    }

    private void updateServerPresetUI(String preset) {
        boolean ihuatek = "ihuatek".equals(preset);
        boolean custom = "custom".equals(preset);
        btnServerIhuatek.setBackgroundResource(ihuatek ? R.drawable.bg_button_primary : R.drawable.bg_button_tonal);
        btnServerIhuatek.setTextColor(getResources().getColor(
                ihuatek ? R.color.md_on_primary : R.color.md_on_secondary_container));
        btnServerCustom.setBackgroundResource(custom ? R.drawable.bg_button_primary : R.drawable.bg_button_tonal);
        btnServerCustom.setTextColor(getResources().getColor(
                custom ? R.color.md_on_primary : R.color.md_on_secondary_container));
        String hint = "原厂备用 = " + DEFAULT_BASE + "（HTTP 可用，AI WS 502）\n";
        hint += CUSTOM_BASE.isEmpty()
                ? "自制服务器地址未内置：可在下方手动填写，或编译时在 local.properties 设置 custom.server.url"
                : "自制服务器 = " + CUSTOM_BASE
                        + "（若不支持 WebSocket，请开启「内置 AI」接管 WS 或手动填写 WS）";
        tvServerPresetHint.setText(hint);
    }

    private static String normUrl(String s) {
        String v = s == null ? "" : s.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private static String deriveWsUrl(String base) {
        String ws = normUrl(base);
        if (ws.startsWith("https://")) {
            ws = "wss://" + ws.substring("https://".length());
        } else if (ws.startsWith("http://")) {
            ws = "ws://" + ws.substring("http://".length());
        }
        return ws + "/ws";
    }

    private void refreshStatus() {
        if (cbDisable.isChecked() && !swLocalAi.isChecked() && !swCaptureRole.isChecked()) {
            tvStatus.setText("当前：域名替换已关闭且内置 AI 未开启，将使用原厂失效域名");
            return;
        }
        String base = etBaseUrl.getText().toString().trim();
        String ws = etWsUrl.getText().toString().trim();
        if (base.isEmpty()) base = DEFAULT_BASE;
        if (swLocalAi.isChecked()) {
            String port = etAiPort.getText().toString().trim();
            if (port.isEmpty()) port = DEFAULT_AI_PORT;
            ws = "ws://127.0.0.1:" + port;
        } else if (ws.isEmpty()) {
            ws = base.startsWith("https://") ? "wss://" + base.substring(8) + "/ws"
                    : base.startsWith("http://") ? "ws://" + base.substring(7) + "/ws" : "(自动推导)";
        }
        String mac = etDeviceMac.getText().toString().trim();
        if (mac.isEmpty()) mac = "任意设备";
        String dev = cbBypassDevice.isChecked() ? "已开启（MAC=" + mac + "）" : "已关闭";
        tvStatus.setText("HTTP = " + base + "\nWS   = " + ws
                + "\n设备校验绕过 = " + dev
                + "\n首页图片替换 = " + (cbReplaceImages.isChecked() ? "开" : "关")
                + "\nAimon Material You = " + (swAimonMaterialYou.isChecked() ? "开（重启 Aimon 生效）" : "关")
                + "\n角色设定抓取 = " + (swCaptureRole.isChecked() ? "开（role_capture.log）" : "关")
                + "\nOTA 自动检查 = " + (swOtaBlockAutoCheck.isChecked() ? "已阻止" : "放行")
                + "\nOTA 提取 = " + (swOtaExtract.isChecked()
                        ? "开（" + (swOtaBlockFlash.isChecked() ? "只提取不刷机" : "提取并允许升级") + "）" : "关")
                + "\n法务链接重定向 = " + (BuildConfig.LEGAL_TERMS_URL.isEmpty()
                        ? "关（未配置）" : "开（构建时内置）")
                + "\n内置 AI 服务器 = " + (swLocalAi.isChecked() ? "开（本机 " + ws + "）" : "关")
                + "\n离线中文 STT = " + (swSttLocal.isChecked() ? "开（需已导入 STT 包）" : "关（资源包按需导入）")
                + "\n阿里云百炼 TTS = " + (swTtsEnabled.isChecked()
                        ? "开（" + (etTtsModel.getText().toString().trim().isEmpty() ? DEFAULT_TTS_MODEL : etTtsModel.getText().toString().trim()) + "）"
                        : "关"));
    }

    /** 读取服务日志：优先直接读，失败则用 su（Android/data 跨应用限制） */
    private void refreshTerminal() {
        runInBackground(new Runnable() {
            @Override
            public void run() {
                String text = readLog();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        tvTerminal.setText(text);
                    }
                });
            }
        });
    }

    private String readLog() {
        String direct = readFile(AI_LOG_PATH, 6000);
        if (direct != null) return direct;
        String su = runSu("cat \"" + AI_LOG_PATH + "\" 2>/dev/null");
        if (su != null && !su.trim().isEmpty()) return su;
        return "暂无日志。\n开启「内置 AI 服务器」并重启 Aimon 后，服务日志会显示在这里。\n（若读取不到，请确认已授予 root 权限）";
    }

    /** 刷新角色设定抓取窗口 */
    private void refreshRoleCapture() {
        runInBackground(new Runnable() {
            @Override
            public void run() {
                final String text = readRoleLog();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        tvRoleCapture.setText(text);
                    }
                });
            }
        });
    }

    private String readRoleLog() {
        String direct = readFile(ROLE_LOG_PATH, 20000);
        if (direct != null) return direct;
        String su = runSu("cat \"" + ROLE_LOG_PATH + "\" 2>/dev/null");
        if (su != null && !su.trim().isEmpty()) return su;
        return "暂无抓取结果。\n开启上方开关、重启 Aimon 并进入主页面后，点「刷新抓取」。\n（若读取不到，请确认已授予 root 权限）";
    }

    /** 刷新 OTA 固件链接、抓取日志和已提取文件清单 */
    private void refreshOtaInfo() {
        runInBackground(new Runnable() {
            @Override
            public void run() {
                final String text = readOtaInfo();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        tvOtaInfo.setText(text);
                    }
                });
            }
        });
    }

    private String readOtaInfo() {
        String log = readFile(OtaExtractHook.LOG_PATH, 6000);
        if (log == null || log.trim().isEmpty()) {
            log = runSu("cat \"" + OtaExtractHook.LOG_PATH + "\" 2>/dev/null");
        }
        String url = readFile(OtaExtractHook.URL_PATH, 2000);
        if (url == null || url.trim().isEmpty()) {
            url = runSu("cat \"" + OtaExtractHook.URL_PATH + "\" 2>/dev/null");
        }
        String list = runSu("find \"" + OtaExtractHook.EXTRACT_DIR + "\" -type f -printf '%p %s B\\n' 2>/dev/null | head -60");
        StringBuilder sb = new StringBuilder();
        if (url != null && !url.trim().isEmpty()) sb.append("固件链接: ").append(url.trim()).append("\n\n");
        if (log != null && !log.trim().isEmpty()) sb.append(log.trim()).append("\n\n");
        if (list != null && !list.trim().isEmpty()) sb.append("已提取文件:\n").append(list.trim());
        if (sb.length() == 0) {
            return "等待抓取…\n默认已阻止自动 OTA 检查。需要抓取时：关闭「阻止自动 OTA 检查」→ 重启 Aimon → 在「设置 → 设备升级」检查下载 → 点「刷新」。\n（若读取不到，请确认已授予 root 权限）";
        }
        return sb.toString();
    }

    /** 从抓取日志中提取 roleDesc 并填入角色提示词输入框 */
    private void applyCapturedRole() {
        String log = readFile(ROLE_LOG_PATH, 60000);
        if (log == null) {
            log = runSu("cat \"" + ROLE_LOG_PATH + "\" 2>/dev/null");
        }
        if (log == null || log.trim().isEmpty()) {
            Toast.makeText(this, "还没有抓取结果，请先开启开关、重启 Aimon 并进入主页面", Toast.LENGTH_LONG).show();
            return;
        }
        String desc = null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("roleDescEscaped\\s*=\\s*(\"(?:[^\"\\\\]|\\\\.)*\")")
                .matcher(log);
        if (m.find()) {
            desc = unescape(m.group(1).substring(1, m.group(1).length() - 1));
        }
        if (desc == null || desc.trim().isEmpty()) {
            m = java.util.regex.Pattern
                    .compile("\"roleDesc\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")")
                    .matcher(log);
            if (m.find()) {
                desc = unescape(m.group(1).substring(1, m.group(1).length() - 1));
            }
        }
        if (desc == null || desc.trim().isEmpty()) {
            m = java.util.regex.Pattern.compile("(?m)^\\s*roleDesc\\s*=\\s*(.+)$").matcher(log);
            if (m.find()) desc = m.group(1).trim();
        }
        if (desc == null || desc.trim().isEmpty()) {
            Toast.makeText(this, "未解析到 roleDesc，请确认已抓取到服务端角色设定", Toast.LENGTH_LONG).show();
            return;
        }
        etSystemPrompt.setText(desc);
        saveConfig();
        Toast.makeText(this, "已填入抓取到的原版角色描述，重启 Aimon 后生效", Toast.LENGTH_LONG).show();
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    default: sb.append('\\').append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String readFile(String path, int maxLen) {
        try {
            File f = new File(path);
            if (!f.exists()) return null;
            FileInputStream fis = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            fis.close();
            String all = new String(bos.toByteArray(), Charset.forName("UTF-8"));
            if (all.length() > maxLen) all = all.substring(all.length() - maxLen);
            return all.isEmpty() ? null : all;
        } catch (Throwable t) {
            return null;
        }
    }

    private interface SuCallback {
        void onDone(String out);
    }

    private void runSuInBackground(final String cmd, final SuCallback cb) {
        runInBackground(new Runnable() {
            @Override
            public void run() {
                final String out = runSu(cmd);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) cb.onDone(out == null ? "" : out);
                    }
                });
            }
        });
    }

    private static void runInBackground(Runnable r) {
        new Thread(r, "aimon-settings-bg").start();
    }

    private static String runSu(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream is = p.getInputStream();
            InputStream err = p.getErrorStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            if (err != null) while ((n = err.read(buf)) != -1) out.write(buf, 0, n);
            p.waitFor();
            return new String(out.toByteArray(), Charset.forName("UTF-8")).trim();
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    /** 让目标进程能读取模块 shared_prefs（LSPosed 下必须） */
    private void makePrefsReadable() {
        try {
            File dir = new File(getFilesDir().getParentFile(), "shared_prefs");
            File spFile = new File(dir, PREFS_NAME + ".xml");
            dir.setReadable(true, false);
            dir.setExecutable(true, false);
            if (spFile.exists()) {
                spFile.setReadable(true, false);
            }
        } catch (Throwable ignored) {
        }
    }
}
