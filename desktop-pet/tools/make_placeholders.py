#!/usr/bin/env python3
"""產生假素材（placeholder）：動作圖 512x768、表情包 512x512，透明背景。
素材方換真圖時直接覆蓋同名檔案即可，檔名與尺寸照規格書。
用法：python3 tools/make_placeholders.py
"""
import math
import os
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets")
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"

HAIR = (43, 52, 84, 255)      # 深藍黑長髮（呼應 icon）
SKIN = (255, 226, 205, 255)
DRESS = (244, 164, 196, 255)  # 粉
BLUSH = (250, 150, 165, 200)
LINE = (70, 45, 60, 255)

ACTIONS = ["idle", "walk", "sit", "stretch", "sleep", "drag", "shy", "happy", "watch"]
STICKERS = [
    "shy", "gloomy", "excited", "proud", "hug", "sage", "heart-eyes",
    "happy-laugh", "surprised", "teary", "angry", "confused", "wink-tongue",
    "sleepy", "eating", "cheering", "thumbs-up", "embarrassed", "begging",
    "heart-hands", "good-morning", "good-night", "blowing-kiss", "jealous",
    "shocked", "thinking", "celebrating", "sick", "hot", "cold",
]


def font(size):
    return ImageFont.truetype(FONT, size)


def label(d, text, cx, y, size=34):
    f = font(size)
    box = d.textbbox((0, 0), text, font=f)
    w = box[2] - box[0]
    d.rounded_rectangle([cx - w / 2 - 14, y - 6, cx + w / 2 + 14, y + size + 10],
                        radius=16, fill=(255, 255, 255, 215), outline=LINE, width=3)
    d.text((cx - w / 2, y), text, font=f, fill=LINE)


def face(d, cx, cy, r, eyes="open", mouth="smile", blush=False):
    # 臉
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=SKIN, outline=LINE, width=5)
    er = max(7, r // 9)
    ey = cy - r // 8
    for sx in (-1, 1):
        ex = cx + sx * r * 0.42
        if eyes == "open":
            d.ellipse([ex - er, ey - er * 1.5, ex + er, ey + er * 1.5], fill=LINE)
        elif eyes == "closed":  # 眯眼笑/睡
            d.arc([ex - er * 1.6, ey - er, ex + er * 1.6, ey + er * 1.6],
                  start=15, end=165, fill=LINE, width=6)
        elif eyes == "x":
            d.line([ex - er, ey - er, ex + er, ey + er], fill=LINE, width=6)
            d.line([ex - er, ey + er, ex + er, ey - er], fill=LINE, width=6)
        elif eyes == "heart":
            d.ellipse([ex - er * 1.4, ey - er * 1.2, ex, ey + er * 0.4], fill=(235, 80, 120, 255))
            d.ellipse([ex, ey - er * 1.2, ex + er * 1.4, ey + er * 0.4], fill=(235, 80, 120, 255))
            d.polygon([(ex - er * 1.3, ey), (ex + er * 1.3, ey), (ex, ey + er * 1.8)],
                      fill=(235, 80, 120, 255))
    my = cy + r * 0.42
    if mouth == "smile":
        d.arc([cx - r * 0.28, my - r * 0.22, cx + r * 0.28, my + r * 0.22],
              start=15, end=165, fill=LINE, width=6)
    elif mouth == "o":
        d.ellipse([cx - r * 0.13, my - r * 0.13, cx + r * 0.13, my + r * 0.17],
                  outline=LINE, width=6)
    elif mouth == "flat":
        d.line([cx - r * 0.2, my, cx + r * 0.2, my], fill=LINE, width=6)
    elif mouth == "wavy":
        pts = [(cx - r * 0.3 + i * r * 0.075, my + math.sin(i * 1.6) * r * 0.07)
               for i in range(9)]
        d.line(pts, fill=LINE, width=6)
    if blush:
        for sx in (-1, 1):
            bx = cx + sx * r * 0.62
            d.ellipse([bx - r * 0.24, cy + r * 0.12, bx + r * 0.24, cy + r * 0.4], fill=BLUSH)


def hair_back(d, cx, top, bottom, half_w):
    d.rounded_rectangle([cx - half_w, top, cx + half_w, bottom],
                        radius=half_w, fill=HAIR, outline=LINE, width=5)


def body(d, cx, top, bottom, half_w, color=DRESS):
    d.polygon([(cx - half_w * 0.55, top), (cx + half_w * 0.55, top),
               (cx + half_w, bottom), (cx - half_w, bottom)],
              fill=color, outline=LINE)
    d.line([(cx - half_w * 0.55, top), (cx - half_w, bottom)], fill=LINE, width=5)
    d.line([(cx + half_w * 0.55, top), (cx + half_w, bottom)], fill=LINE, width=5)


def arm(d, x1, y1, x2, y2):
    d.line([x1, y1, x2, y2], fill=SKIN, width=34)
    d.ellipse([x2 - 20, y2 - 20, x2 + 20, y2 + 20], fill=SKIN, outline=LINE, width=4)


def make_action(action):
    img = Image.new("RGBA", (512, 768), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    cx = 256

    if action == "sleep":
        # 趴臥：橫向身體 + 頭在左，腳底貼齊底部
        d.rounded_rectangle([70, 560, 450, 740], radius=90, fill=DRESS, outline=LINE, width=5)
        hair_back(d, 150, 470, 740, 95)
        face(d, 150, 585, 82, eyes="closed", mouth="o")
        d.text((330, 430), "Z z z", font=font(64), fill=(120, 130, 190, 255))
    elif action == "watch":
        # 趴著看：大頭在下緣，雙手托腮
        hair_back(d, cx, 330, 768, 170)
        body(d, cx, 640, 768, 190)
        face(d, cx, 520, 138, eyes="open", mouth="smile", blush=True)
        arm(d, cx - 150, 760, cx - 105, 625)
        arm(d, cx + 150, 760, cx + 105, 625)
    elif action == "sit":
        hair_back(d, cx, 190, 700, 130)
        body(d, cx, 470, 720, 165)
        face(d, cx, 345, 108, eyes="open", mouth="smile")
        arm(d, cx - 95, 520, cx - 165, 660)
        arm(d, cx + 95, 520, cx + 165, 660)
        d.ellipse([cx - 150, 700, cx - 30, 760], fill=SKIN, outline=LINE, width=4)
        d.ellipse([cx + 30, 700, cx + 150, 760], fill=SKIN, outline=LINE, width=4)
    else:
        lift = 46 if action == "drag" else 0  # 被拎起，腳離地
        hair_back(d, cx, 120 - lift, 620 - lift, 128)
        body(d, cx, 400 - lift, 640 - lift, 118)
        # 腿
        leg_swing = 46 if action == "walk" else 0
        for sx, off in ((-1, leg_swing), (1, -leg_swing)):
            x = cx + sx * 46
            d.line([x, 620 - lift, x + off, 735 - lift], fill=SKIN, width=38)
            d.ellipse([x + off - 30, 728 - lift, x + off + 34, 762 - lift],
                      fill=(120, 80, 90, 255), outline=LINE, width=4)
        if action in ("stretch", "happy", "drag"):
            arm(d, cx - 80, 440 - lift, cx - 175, 300 - lift)
            arm(d, cx + 80, 440 - lift, cx + 175, 300 - lift)
        elif action == "walk":
            arm(d, cx - 80, 440, cx - 150, 560)
            arm(d, cx + 80, 440, cx + 150, 500)
        elif action == "shy":
            arm(d, cx - 80, 460, cx - 58, 360)
            arm(d, cx + 80, 460, cx + 58, 360)
        else:
            arm(d, cx - 80, 440, cx - 145, 575)
            arm(d, cx + 80, 440, cx + 145, 575)

        eyes, mouth, blush = "open", "smile", False
        if action == "shy":
            eyes, mouth, blush = "closed", "wavy", True
        elif action == "happy":
            eyes, mouth, blush = "closed", "smile", True
        elif action == "drag":
            eyes, mouth = "x", "o"
        elif action == "stretch":
            eyes, mouth = "closed", "o"
        face(d, cx, 272 - lift, 108, eyes=eyes, mouth=mouth, blush=blush)
        # 瀏海
        d.pieslice([cx - 112, 150 - lift, cx + 112, 330 - lift],
                   start=180, end=360, fill=HAIR, outline=LINE, width=5)

    label(d, f"PLACEHOLDER {action}", cx, 14, size=30)
    return img


def make_sticker(name, idx):
    img = Image.new("RGBA", (512, 512), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    cx, cy, r = 256, 235, 165
    hair_back(d, cx, 40, 470, 185)
    eyes, mouth, blush = "open", "smile", False
    if name in ("shy", "embarrassed", "blowing-kiss"):
        eyes, mouth, blush = "closed", "wavy", True
    elif name in ("happy-laugh", "excited", "celebrating", "cheering", "proud",
                  "thumbs-up", "good-morning", "hug", "heart-hands"):
        eyes, mouth, blush = "closed", "smile", True
    elif name in ("sleepy", "good-night", "sage", "thinking"):
        eyes, mouth = "closed", "flat"
    elif name in ("surprised", "shocked", "confused"):
        eyes, mouth = "open", "o"
    elif name in ("gloomy", "teary", "sick", "begging", "jealous", "angry"):
        eyes, mouth = "open", "wavy"
    elif name == "heart-eyes":
        eyes, mouth, blush = "heart", "smile", True
    elif name == "wink-tongue":
        eyes, mouth, blush = "closed", "smile", True
    face(d, cx, cy, r, eyes=eyes, mouth=mouth, blush=blush)
    d.pieslice([cx - r - 4, cy - r - 28, cx + r + 4, cy + 40],
               start=180, end=360, fill=HAIR, outline=LINE, width=5)
    label(d, name, cx, 448, size=30)
    return img


def main():
    outfit_dir = os.path.join(ROOT, "outfits", "default")
    sticker_dir = os.path.join(ROOT, "stickers")
    os.makedirs(outfit_dir, exist_ok=True)
    os.makedirs(sticker_dir, exist_ok=True)
    for action in ACTIONS:
        make_action(action).save(os.path.join(outfit_dir, f"pet_{action}.png"))
    for i, name in enumerate(STICKERS):
        make_sticker(name, i).save(os.path.join(sticker_dir, f"sticker_{name}.png"))
    print(f"actions={len(ACTIONS)} stickers={len(STICKERS)}")


if __name__ == "__main__":
    main()
