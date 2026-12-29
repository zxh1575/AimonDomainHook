#!/usr/bin/env python3
"""从原厂蓝狐狸立绘生成 aimonhook 图标（上半身：头 + 胸毛 + 双手，去除尾巴与脚底阴影）。"""
from PIL import Image, ImageDraw, ImageFilter
import os

SRC = "assets/character_default.png"
OUT_DIR = "res"

src = Image.open(SRC).convert("RGBA")
w, h = src.size  # 447 x 621

# 1) 裁出上半身区域（含双耳、脸、胸毛与粉色小手）
crop = src.crop((0, 0, w, 500)).copy()
cw, ch = crop.size
px = crop.load()

# 2) 平滑去掉左侧尾巴（y>=295 且 x<130 渐隐）与底部渐隐，避免截断感
for y in range(ch):
    for x in range(cw):
        r, g, b, a = px[x, y]
        if a == 0:
            continue
        # 尾巴区域：脸颊毛在 y<300 完整保留，其下左侧尾巴彻底去除；
        # 左手（粉色）与尾巴在 x=108..130 有重叠，按粉色特征保留左手
        if y >= 300 and x < 130:
            is_pink_hand = y >= 400 and r > 150 and r > g + 35 and b > 120
            if not is_pink_hand:
                a = 0
        # 底部 455..492 渐隐，让双手与胸毛完整、收尾利落
        if y >= 455:
            a = int(a * max(0.0, (492 - y) / 37.0))
        px[x, y] = (r, g, b, a)

# 3) 缩放到自适应图标安全区（432x432 画布中约 268px 高，居中）
FG = 432
fg = Image.new("RGBA", (FG, FG), (0, 0, 0, 0))
target_h = 270
scale = target_h / ch
target_w = int(cw * scale)
subject = crop.resize((target_w, target_h), Image.LANCZOS)
fg.alpha_composite(subject, ((FG - target_w) // 2, (FG - target_h) // 2 - 6))
fg.save(os.path.join(OUT_DIR, "drawable/ic_launcher_foreground.png"))

# 4) 各密度方形/圆形传统图标（淡蓝底 + 上半身居中）
BG = (226, 240, 255, 255)
densities = {
    "mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192,
}
for name, size in densities.items():
    base = Image.new("RGBA", (size, size), BG)
    s_h = int(size * 0.86)
    s_w = int(cw / ch * s_h)
    s = crop.resize((s_w, s_h), Image.LANCZOS)
    base.alpha_composite(s, ((size - s_w) // 2, (size - s_h) // 2 - max(1, size // 64)))
    base.save(os.path.join(OUT_DIR, f"mipmap-{name}/ic_launcher.png"))

    # 圆形版本：圆形背景 + 裁切
    round_bg = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(round_bg)
    d.ellipse((0, 0, size - 1, size - 1), fill=BG)
    round_bg.alpha_composite(s, ((size - s_w) // 2, (size - s_h) // 2 - max(1, size // 64)))
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
    round_bg.putalpha(mask)
    round_bg.save(os.path.join(OUT_DIR, f"mipmap-{name}/ic_launcher_round.png"))

preview = Image.new("RGBA", (432, 432), BG)
preview.alpha_composite(fg)
preview.save("/tmp/aimon_icon_preview.png")
print("图标生成完成，预览: /tmp/aimon_icon_preview.png")
