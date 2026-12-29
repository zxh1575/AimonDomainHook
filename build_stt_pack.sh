#!/bin/bash
# 生成按需导入的离线 STT 资源包 -> ../AimonSTT-Pack.zip
# 与 AimonDomainHook.apk 分离，避免 APK 常年占用 83MB
set -e
cd "$(dirname "$0")"
SRC=./stt_pack_src
OUT=../AimonSTT-Pack.zip

[ -f "$SRC/vosk-model/am/final.mdl" ] || { echo "缺少 Vosk 模型: $SRC/vosk-model（需自行下载 small-cn-0.22）"; exit 1; }
# native 库统一取自仓库内 stt_libs，避免重复存储
rm -rf "$SRC/lib"
cp -r ./stt_libs "$SRC/lib"
[ -f "$SRC/lib/arm64-v8a/libvosk.so" ] || { echo "缺少 native 库: ./stt_libs"; exit 1; }

cat > "$SRC/README.txt" <<'EOF'
AimonDomainHook 离线中文 STT 资源包（Vosk small-cn-0.22）
======================================================
使用方法：
1. 在模块「语音」页点「导入 STT 包」，选择本 zip
2. 导入完成后开启「离线中文 STT」开关
3. 强制停止并重启 Aimon，内置 AI 服务器会自动预热模型

内容：
- vosk-model/  66MB 中文识别模型（14 个文件）
- lib/arm64-v8a/   libvosk.so + libjnidispatch.so
- lib/armeabi-v7a/ libvosk.so + libjnidispatch.so

解压目标目录（由模块自动完成，无需手动操作）：
/data/user/0/com.aimon.toys/files/aimon_hook/stt_pack/

卸载：模块「语音」页点「删除 STT 包」即可释放约 83MB 空间。
EOF

rm -f "$OUT"
(cd "$SRC" && zip -q -r -1 "$OLDPWD/$OUT" vosk-model lib README.txt)
echo "完成：$OUT"
ls -lh "$OUT"
unzip -l "$OUT" | tail -5
