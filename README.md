# AimonDomainHook

> 预编译产物见 [Releases](https://github.com/zxh1575/AimonDomainHook/releases/latest)：`AimonDomainHook.apk`（v1.0.1，v2/v3 签名）与可选离线语音包 `AimonSTT-Pack.zip`（Vosk small-cn-0.22，按需导入）。源码可自行按下方步骤构建。

基于 **LSPosed / Xposed** 的 `com.aimon.toys`（Aimon）非侵入式功能模块：不修改、不重签目标 APK，通过 Hook 实现服务器切换、设备绑定校验绕过、内置本机 AI 服务、角色提示词抓取、OTA 固件提取、直连 BLE 动作控制等功能。

模块设置页采用 **Material You** 动态取色；「连接」页另提供独立开关，可让 **Aimon 本体**也启用 Material You（Android 12+，重启 Aimon 生效）。应用名为 `aimonhook`。

## 功能一览

| 分页 | 功能 |
|---|---|
| 连接 | 一键切换「原厂备用 ihuatek / 自制服务器」、自定义 HTTP 与 WebSocket 地址、设备绑定校验绕过、设备 MAC（**新设备默认留空，可自行填写；留空放行任意设备**）、首页图片热替换、**Aimon 本体 Material You 开关** |
| 内置 AI | 在 Aimon 进程内启动 `127.0.0.1` WebSocket 服务，对接 OpenAI 兼容 LLM API，实时终端日志、root 一键重启 Aimon |
| 语音 | 按需导入离线中文 STT 资源包（Vosk small-cn-0.22，模型与 APK 分离）、阿里云百炼 Sambert TTS |
| 抓取 | 抓取服务端下发的角色设定 `roleName` / `roleDesc` 到 `role_capture.log`，可一键填入内置 AI 提示词 |
| OTA | 默认阻止自动 OTA 检查与刷机，只提取固件下载链接、版本、摘要与 `update.zip` |
| 控制 | 直连 BLE 下发 8 个动作（绕过语音 / WS / LLM）、自定义动作 Key、**播放本地任意音频**（MediaCodec 解码 → Opus/Ogg → BLE 分片）、模拟打卡 |

详细功能说明见 [aimon_module_readme.md](aimon_module_readme.md)。

## 构建

需要 Android SDK（build-tools 34.0.0 + android-34）、JDK 8+、`zipalign` / `aapt2` / `d8` / `apksigner`。

```bash
# 可选：创建本地个人配置（不会提交到 Git）
cat > local.properties <<'EOF'
# 设置页「自制服务器」预设的地址
custom.server.url=https://your-server.example
# 法务三个链接的构建时注入值（留空则不 hook 对应 getter）
legal.terms.url=
legal.privacy.url=
legal.third.url=
# 签名口令；不填且无 keystore 时会自动生成随机口令并写入本文件
keystore.password=
EOF

./build.sh          # 生成 ../AimonDomainHook.apk（v1/v2/v3 签名）
./build_stt_pack.sh # 可选：在本地放入 vosk-model 后生成 ../AimonSTT-Pack.zip
```

仓库**不包含**签名私钥（`module-release.jks`）、个人 API Key、个人服务器地址、法务链接或 66MB 离线模型，这些均由构建者在本地提供：
- `custom.server.url` 注入 `BuildConfig.CUSTOM_SERVER_URL`，供设置页「自制服务器」一键切换使用
- `legal.*.url` 注入 `BuildConfig.LEGAL_TERMS_URL` 等三个常量；为空时跳过相应 hook，保留 Aimon 原行为
- 首次构建若无 keystore，会自动生成并写入随机口令到 `local.properties`（已 `.gitignore`）。**若需覆盖安装旧版 APK，请沿用原 keystore 与口令，否则签名不同需要先卸载**

## 安装与使用

1. Root + Magisk + LSPosed（Zygisk）
2. 安装 `AimonDomainHook.apk`，桌面打开 `aimonhook`
3. 在「连接」页切换服务器或填写自己的地址；**MAC 留空即可自动适配任意设备，需要固定时自行填写**
4. LSPosed → 启用模块 → 作用域勾选 `com.aimon.toys`
5. 强制停止 Aimon 后重开
6. 可选离线语音识别：把 `AimonSTT-Pack.zip` 传到手机 →「语音」页 →「导入 STT 包」→ 开启开关并重启 Aimon

> 自制服务器若不支持 WebSocket，请开启「内置 AI」接管 AI 对话，或手动填写可用的 WS 地址。

## 第三方组件许可

本仓库中随源码提供的第三方二进制文件遵循各自上游许可，不由本项目的 MIT 许可覆盖：

| 组件 | 文件 | 上游许可 |
|---|---|---|
| Xposed API | `xposed-api-82.jar` | LGPL-3.0（rovo89/XposedBridge） |
| Vosk Java API / native | `stt_jars/vosk-classes.jar`、`stt_libs/*/libvosk.so` | Apache-2.0（alphacep/vosk-api） |
| JNA | `stt_jars/jna-classes.jar`、`stt_libs/*/libjnidispatch.so` | Apache-2.0 / LGPL-2.1（java-native-access/jna） |
| Opus / Concentus | 运行时反射调用 Aimon 自带类 | 未随本仓库分发 |

离线中文模型 `vosk-model-small-cn-0.22` 来自 Alf Cepeda 的 Vosk 模型库（Apache-2.0），模型未包含在仓库内；可直接从 Releases 下载已打好的 `AimonSTT-Pack.zip`，或自行获取模型后用 `build_stt_pack.sh` 打包。

## 许可与免责声明

本项目自有代码采用 [MIT License](LICENSE)。

本项目仅面向**个人合法拥有的设备**做本地调试、自建服务对接与学习研究。使用本模块可能违反目标应用的服务条款；请勿用于绕过他人设备授权、批量控制他人设备或任何违法用途。Aimon 及其相关商标、图片、协议均归原权利人所有，作者不对使用后果承担任何责任。
