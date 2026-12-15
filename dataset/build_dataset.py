#!/usr/bin/env python3
import os, shutil, json
from PIL import Image

SRC_OLD = os.path.expanduser("~/workspace/anna-lora-training-dataset/images")
WARD = os.path.expanduser("~/workspace/anna-wardrobe")
OUT = os.path.expanduser("~/workspace/anna-lora-v2-dataset/images")
os.makedirs(OUT, exist_ok=True)
for f in os.listdir(OUT):
    os.remove(os.path.join(OUT, f))

def save512(img, name, caption):
    img = img.convert("RGB")
    img.thumbnail((512, 512), Image.LANCZOS)
    canvas = Image.new("RGB", (512, 512), (255, 255, 255))
    canvas.paste(img, ((512 - img.width) // 2, (512 - img.height) // 2))
    canvas.save(os.path.join(OUT, name + ".png"))
    with open(os.path.join(OUT, name + ".txt"), "w") as f:
        f.write(caption + "\n")

def white_bg(path):
    im = Image.open(path).convert("RGBA")
    bg = Image.new("RGBA", im.size, (255, 255, 255, 255))
    bg.alpha_composite(im)
    return bg.convert("RGB"), im

manifest = []

# 1) old set 16
old_ids = [1,2,3,4,5,6,7,8,17,18,19,20,21,24,28,30]
for i in sorted(os.listdir(SRC_OLD)):
    pass
for n in old_ids:
    matches = [f for f in os.listdir(SRC_OLD) if f.startswith(f"anna_{n:03d}_") and f.endswith(".png")]
    assert len(matches) == 1, (n, matches)
    fn = matches[0]
    cap = open(os.path.join(SRC_OLD, fn[:-4] + ".txt")).read().strip()
    save512(Image.open(os.path.join(SRC_OLD, fn)), fn[:-4], cap)
    manifest.append(fn[:-4])

# 2) wardrobe 12 x 4
outfits = {
 "maid": "maid outfit, black dress, white apron, maid headdress",
 "yukata": "dark blue floral yukata, red obi, geta sandals",
 "gown": "dark red evening gown, off-shoulder dress, high heels",
 "worker": "construction worker outfit, safety helmet, reflective vest, work pants, work boots",
 "pajamas": "light pink pajamas, pajama shorts, barefoot",
 "sport": "blue tracksuit jacket half open, white graphic t-shirt, track pants, sneakers",
 "miko": "miko outfit, white top, red hakama, white tabi, red zori sandals",
 "christmas": "red santa dress, santa hat, fur-trimmed boots",
 "swimsuit": "white one-piece swimsuit, thin cover-up, white sandals",
 "knit": "beige knit dress",
 "uniform": "navy blazer, white shirt, black pants, dress shoes, office outfit",
 "apron": "floral dress, white apron",
}
for outfit, desc in outfits.items():
    idle_rgb, idle_rgba = white_bg(os.path.join(WARD, outfit, "pet_idle.png"))
    save512(idle_rgb, f"ward_{outfit}_idle",
            f"anna_oyama, 1girl, solo, adult woman, full body, standing, front view, {desc}, white background")
    manifest.append(f"ward_{outfit}_idle")
    # upper body crop from alpha bbox top portion
    bbox = idle_rgba.split()[3].getbbox()
    x0, y0, x1, y1 = bbox
    h = y1 - y0
    crop = idle_rgb.crop((x0, y0, x1, y0 + int(h * 0.55)))
    save512(crop, f"ward_{outfit}_upper",
            f"anna_oyama, 1girl, solo, adult woman, upper body, front view, {desc}, white background")
    manifest.append(f"ward_{outfit}_upper")
    walk_rgb, _ = white_bg(os.path.join(WARD, outfit, "pet_walk.png"))
    save512(walk_rgb, f"ward_{outfit}_walk",
            f"anna_oyama, 1girl, solo, adult woman, full body, walking, side view, profile, {desc}, white background")
    manifest.append(f"ward_{outfit}_walk")
    watch_rgb, _ = white_bg(os.path.join(WARD, outfit, "pet_watch.png"))
    save512(watch_rgb, f"ward_{outfit}_watch",
            f"anna_oyama, 1girl, solo, adult woman, lying down, chin resting on hands, legs up, {desc}, white background")
    manifest.append(f"ward_{outfit}_watch")

# 3) head angles 2x2
sheet = Image.open(os.path.join(WARD, "sheets/media-generation-anna-head-angles-0-6bf19444-aa48-4050-b187-5e544583b76c.png")).convert("RGB")
W, H = sheet.size
angles = [("lookup", "upper body, head tilted up, looking up"),
          ("lookdown", "upper body, head tilted down, looking down"),
          ("headtilt", "upper body, head tilted to the side"),
          ("lookback", "upper body, looking back over shoulder at viewer")]
for idx, (name, desc) in enumerate(angles):
    r, c = divmod(idx, 2)
    cell = sheet.crop((c * W // 2, r * H // 2, (c + 1) * W // 2, (r + 1) * H // 2))
    save512(cell, f"head_{name}",
            f"anna_oyama, 1girl, solo, adult woman, {desc}, oversize wide-neck t-shirt, white background")
    manifest.append(f"head_{name}")

print(len(manifest))
assert len(manifest) == 68, len(manifest)
with open(os.path.expanduser("~/workspace/anna-lora-v2-dataset/manifest.json"), "w") as f:
    json.dump(manifest, f, indent=2)
# contact sheet
cols, rows, cw = 9, 8, 170
cs = Image.new("RGB", (cols * cw, rows * cw), (255, 255, 255))
for i, name in enumerate(manifest):
    im = Image.open(os.path.join(OUT, name + ".png")).resize((cw - 4, cw - 4))
    cs.paste(im, ((i % cols) * cw + 2, (i // cols) * cw + 2))
cs.save(os.path.expanduser("~/workspace/anna-lora-v2-dataset/contact_sheet.png"))
print("done")
