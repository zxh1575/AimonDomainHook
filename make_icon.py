#!/usr/bin/env python3
"""从原厂蓝狐狸立绘生成 aimonhook 图标：保留完整主体（含大尾巴），仅淡化底部彩色光晕。"""
from PIL import Image, ImageDraw
import os

SRC = "assets/character_default.png"
OUT_DIR = "res"

src = Image.open(SRC).convert("RGBA")
w, h = src.size  # 447 x 621
crop = src.copy()
px = crop.load()

# 底部地面彩色光晕（y>=550）渐隐，保留狐狸身体、双脚与左侧大尾巴
for y in range(550, h):
    fade = max(0.0, (h - y) / (h - 550))
    for x in range(w):
        r, g, b, a = px[x, y]
        if a:
            px[x, y] = (r, g, b, int(a * fade))

# 1) 自适应图标前景（432x432 = 108dp@4x，内容落在安全区内）
FG = 432
fg = Image.new("RGBA", (FG, FG), (0, 0, 0, 0))
target_h = 300
scale = target_h / h
target_w = int(w * scale)
subject = crop.resize((target_w, target_h), Image.LANCZOS)
fg.alpha_composite(subject, ((FG - target_w) // 2, (FG - target_h) // 2 - 4))
fg.save(os.path.join(OUT_DIR, "drawable/ic_launcher_foreground.png"))

# 2) 各密度传统方形/圆形图标（淡蓝底 + 蓝狐狸居中）
BG = (226, 240, 255, 255)
densities = {
    "mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192,
}
for name, size in densities.items():
    s_h = int(size * 0.92)
    s_w = int(w / h * s_h)
    s = crop.resize((s_w, s_h), Image.LANCZOS)
    pos = ((size - s_w) // 2, (size - s_h) // 2 - max(1, size // 96))

    square = Image.new("RGBA", (size, size), BG)
    square.alpha_composite(s, pos)
    square.save(os.path.join(OUT_DIR, f"mipmap-{name}/ic_launcher.png"))

    round_icon = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    ImageDraw.Draw(round_icon).ellipse((0, 0, size - 1, size - 1), fill=BG)
    round_icon.alpha_composite(s, pos)
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
    round_icon.putalpha(mask)
    round_icon.save(os.path.join(OUT_DIR, f"mipmap-{name}/ic_launcher_round.png"))

preview = Image.new("RGBA", (432, 432), BG)
preview.alpha_composite(fg)
preview.save("/workspace/aimonhook-icon-preview.png")
print("图标生成完成，预览: /workspace/aimonhook-icon-preview.png")
