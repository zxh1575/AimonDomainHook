# Aimon 模块 + 自建 AI 聊天服务端（v1.0.1）

## 文件说明
- `AimonDomainHook.apk`：LSPosed 模块（域名重定向 + 设备绑定校验绕过 + 首页图片替换 + 内置本机 AI 服务器 + 角色设定抓取 Hook + **OTA 固件与下载链接提取** + **强制控制（直发 BLE 动作 / 模拟打卡）** + 法务链接重定向 + 阿里云百炼 TTS 语音合成；**模块设置页采用 Material You 动态取色主题，并新增独立开关可让 Aimon 本体也启用 Material You**；主页狐狸已恢复原厂蓝色：`character_default.png` 为原厂蓝狐狸，`home_top.png` 为保留的暖橙倾斜卡片 + 原厂蓝狐狸；**APK 已瘦身至约 1.2MB，离线 STT 模型与 so 不再内置**）
- `AimonSTT-Pack.zip`：按需导入的离线中文 STT 资源包（约 50MB，解压后 83MB；含 Vosk small-cn-0.22 中文模型 66MB + arm64-v8a / armeabi-v7a 的 `libvosk.so`、`libjnidispatch.so` 17MB）。需要离线语音识别时在模块「语音」页点「导入 STT 包」选择本 zip，不需要时可一键删除释放空间
- `home_top.png`：顶部卡片成品（1206×1011，透明底，暖橙/奶油配色，舱内为原厂蓝狐狸）
- `character_default.png`：原厂蓝狐狸角色图（447×621，透明底）
- `original_home_top.png`：Aimon 原厂顶部卡片（四台设备 + 蓝狐狸），如需连卡片一起还原，把它改名为 `home_top.png` 放入热替换目录即可
- `AimonAIServer/`：自建 AI WebSocket 服务端（Python），用你自己的大模型 API Key 驱动 AI 聊天，含使用说明.md

## 模块功能（设置页均可开关）
1. 域名重定向与一键切换：默认 `https://aimon.ihuatek.com` + `wss://aimon.ihuatek.com/ws`（原厂生产域名已失效）；「连接」页提供「原厂备用 · ihuatek / 自制服务器」两个预设按钮，一键切换 HTTP + WS 地址，也可手动编辑
2. 设备绑定校验绕过：伪造 `/app-api/member/device/bind`、my-list、check 响应，解决「服务器绑定失败」；**新设备默认 MAC 留空，可自行填写，留空即放行任意设备（自动读取扫码设备的 MAC）**
3. 首页图片替换：模块 assets 已内置顶部卡片与「已连接」角色图，安装即生效；也可把同名 PNG 放到 `/sdcard/Android/data/com.aimon.toys/files/aimon_hook/` 免重编译热替换，支持 `home_top`、`character_default`、`home_experience_folder`、`common_bg_top`
4. 角色设定抓取（独立开关）：Aimon 原版小狐狸人设由服务端下发，开启该 hook 后抓取 `roleName`/`roleDesc`/`resourceUrl` 及命中角色字段的响应原文到 `role_capture.log`，可一键把 `roleDesc` 填入内置 AI 的角色提示词
5. 法务链接重定向（构建时注入、始终生效，设置页不暴露）：服务条款/隐私政策/第三方清单原指向 `/console/help/*.html` 会跳进后台管理系统，模块内直接重定向：服务条款→`https://<your-server.example>/`、隐私政策→小红书主页、第三方清单→B站空间；地址由本地 `local.properties` 在编译时注入，公开源码不含个人链接
6. 语音合成 TTS（独立开关）：阿里云百炼 Sambert 合成语音→Opus→Ogg，经 tts_slice 下发让狐狸真正出声；填入百炼 API Key 与音色模型名（默认 sambert-zhide-v1），需先开启内置 AI 服务器
7. 内置 AI 服务器（独立开关）：在 Aimon 进程内本机 127.0.0.1 起 WebSocket 服务，自动接管 AI 对话，设置页填 Base URL / API Key / 模型名即可，配实时终端日志与 root 一键重启 Aimon，无需 Termux 或外部服务器
8. 离线语音识别 STT（资源包与 APK 分离，独立开关默认关）：APK 不含 66MB 模型与 17MB native 库；需要时先在「语音」页点「导入 STT 包」选择 `AimonSTT-Pack.zip`，模块自动解压到 `/data/user/0/com.aimon.toys/files/aimon_hook/stt_pack/`（可随时点「删除 STT 包」释放空间）。导入后开启开关并重启 Aimon，Vosk small-cn-0.22 + Aimon 自带 Opus 解码器把上传的 Ogg/Opus 语音在本机识别成中文，无需任何 Key 或联网；识别失败时自动回退云端 `/audio/transcriptions`
9. Material You：模块设置页始终采用动态取色（Android 12+ 跟随系统壁纸与深浅色变化，低版本静态回退）；「连接」页新增独立开关 `sw_aimon_material_you`（默认关），打开后 Hook `com.aimon.toys.ui.theme.ThemeKt.GachamonTheme` 的 `dynamicColor` 参数为 `true`，让 Aimon 本体也用上系统 Material You 动态配色，需强制停止并重启 Aimon 生效
10. 底部导航栏：设置页 6 个 Material You 底部导航分页——「连接」（域名/设备/首页外观/当前生效配置）、「内置 AI」（服务器配置与终端日志）、「语音」（STT 资源包导入/删除 + 离线 STT 开关 + 百炼 TTS）、「抓取」（角色设定抓取）、「OTA」（固件与下载链接提取）、「控制」（强制动作、播放本地音频与模拟打卡）；保存/重置按钮常驻在导航栏上方，切换分页不丢失未保存内容，按返回键先回「连接」页
11. 强制控制（「控制」页）：在 `com.aimon.toys.GachamonApp.onCreate` 注册进程内广播接收器，设置页发显式广播后直接反射调用 `FissionSdkBleManage.getInstance().setOrderAnim(PbApi$ai_pet_order_anim_key_t)`，完全绕过语音识别、WebSocket 与大模型，需 BLE 已连接且启用模块后重启 Aimon 一次。内置 8 个动作一键按钮：坐下 `act_sit`、趴下 `act_down`、乖 `act_good`、你好 `act_hi`、握手 `act_shake`、跳 `act_jump`、亲亲 `act_kiss`、摇尾巴 `act_wag`；也支持输入 `act_*` 或 `AI_PET_ORDER_ANIM_*` 直接下发，并可查询 BLE 连接状态。新增「播放本地音频」：选择手机上的 mp3/wav/m4a/aac/ogg/amr 等音频（最长 120 秒、≤20MB），用 Android MediaCodec 解码并重采样为 16kHz 单声道 PCM，复用 Aimon 官方 Concentus OpusEncoder 参数（16kHz / mono / 960 samples / CELT-only / 16kbps）与 Ogg/Opus 封装，经 `SdkOggPlaybackCoordinator.enqueueSlice()` / `markSourceFinished()` 分片推送玩具喇叭播放，完全绕过语音识别、WebSocket、LLM 与云端 Key，支持「停止播放」。另有「触发模拟打卡」调用原包 `CheckInManager.handleOnStartCheckInEventDebug()`（内置调试坐标 31.979383, 118.763625），会真实向服务器写打卡记录，请谨慎使用。所有执行结果写入 `force_control.log`
12. OTA 固件与下载链接提取（独立开关，默认开）：**默认开启「阻止自动 OTA 检查」**，直接拦截 `FissionOTAHelper.startCheckOta()` / `checkOtaTask()`，避免进入设备升级页或蓝牙重连时自动请求 `GET /app-api/device/ota/task/record/check-latest` 导致误触发与日志刷屏；仅记录含有效下载 URL 的响应（404 / `data:null` 不再写入），日志上限 200 行。抓取固件时先关闭「阻止自动 OTA 检查」并重启 Aimon，再到「设置 → 设备升级」检查下载；模块把固件 URL/版本/大小/摘要/描述写入 `ota_url.txt`、`ota_task.json`、`ota_extract.log`，并在 Aimon 删除临时文件前把 `<version>/update.zip` 与解压后的 `ota_file/` 复制到 `aimon_hook/ota_extract/<version>/`，设置页可一键导出到 `/sdcard/Download/aimon_ota/`。「只提取不刷机」默认开，同时拦截 `OTAViewModel.startOTA()` 与 `FissionOTAHelper.startOTA(File)` 的 BLE 固件推送；需要正常 OTA 时再关闭该开关

## 安装
1. root + Magisk + LSPosed（Zygisk）
2. 安装 `AimonDomainHook.apk`，桌面出现 `aimonhook`
3. 在「连接」页点「原厂备用 · ihuatek」或「自制服务器」切换服务器；设备 MAC 留空即可，需要固定时自行填写
4. LSPosed → 启用模块 → 作用域勾选 Aimon (`com.aimon.toys`)
5. 强制停止 Aimon 后重开
5. （可选，需离线语音识别时）把 `AimonSTT-Pack.zip` 传到手机 → 打开模块「语音」页 →「导入 STT 包」→ 开启「离线中文 STT」→ 再次重启 Aimon

## AI 聊天修复
原厂 AI 后端已停服（502）。部署 `AimonAIServer/`：
```bash
pip3 install aiohttp websockets
python3 server.py   # 先在 config.json 填 llm_api_key / llm_base_url / llm_model
```
模块设置页 WebSocket 地址填 `ws://你的服务器IP:8000`，HTTP 域名保持 `https://aimon.ihuatek.com`，重启 Aimon 生效。详见 `AimonAIServer/使用说明.md`。

## 备注
- 完整分析报告见同资料库《Aimon-APK-分析报告.md》第九、十节
- 仅建议对自己的设备做本地调试，勿用于绕过他人设备授权
- 源码已以 MIT 许可开源，签名私钥、个人服务器与法务链接均通过本地 `local.properties` 注入，不进入公开仓库
