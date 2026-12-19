#!/usr/bin/env python3
"""Generic outfit animation tool (paper-doll-spec section 10).

Usage: anim_tool.py <outfit_final_dir> [--only idle,prone,...]
Reads *_pet.png in the dir, writes loop GIFs to <dir>/anim/.
Rules baked in:
- mesh deformation is region-weighted (prone = raised calves only, face anchored)
- every loop period divides total frames exactly (no missing last frame)
- blink composites only the face region onto idle (no whole-body flash)
- static_only outfits (outfit.json) are skipped
Per-outfit overrides in outfit.json -> animation.regions / animation.actions.
"""
import argparse
import json
import math
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter
from scipy.ndimage import gaussian_filter, map_coordinates

BG = (255, 244, 247)
FPS = 12


def load(base, name):
    p = base / f"{name}_pet.png"
    return Image.open(p).convert("RGBA") if p.exists() else None


def warp(im, sway=0.0, breath=0.0, scale_y=1.0, leg_sway=0.0,
         region=None, region_sway=0.0, torso_breath=0.0):
    W, H = im.size
    arr = np.asarray(im).astype(np.float32)
    a = arr[..., 3:4] / 255.0
    pm = np.dstack([arr[..., :3] * a, arr[..., 3]])
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    yn = yy / H
    src_y = H - (H - yy) / scale_y
    chest = np.exp(-((yn - 0.38) ** 2) / (2 * 0.10 ** 2))
    src_y = src_y + breath * chest
    src_x = xx - sway * (yn ** 2) * 2.2 + sway * 0.25 * (1 - yn)
    leg = np.clip((yn - 0.55) / 0.45, 0, 1) ** 2
    src_x = src_x - leg_sway * leg
    if region is not None:  # (cx, cy, radius) in relative coords
        cx, cy, rad = region[0] * W, region[1] * H, region[2] * W
        dist = np.sqrt((xx - cx) ** 2 + ((yy - cy) * 1.15) ** 2)
        w = np.clip(1 - dist / rad, 0, 1) ** 1.6
        w[yy > cy + rad * 0.9] = 0
        w = gaussian_filter(w, 6)
        if w.max() > 0:
            w = np.clip(w / w.max(), 0, 1)
        src_x = src_x - region_sway * w
    if torso_breath:  # horizontal poses: breath only on torso ellipse
        tdist = np.sqrt(((xx - 0.48 * W) / (0.18 * W)) ** 2 +
                        ((yy - 0.70 * H) / (0.20 * H)) ** 2)
        src_y = src_y + torso_breath * np.clip(1 - tdist, 0, 1)
    out = np.dstack([map_coordinates(pm[..., c], [src_y, src_x], order=1,
                                     mode="constant") for c in range(4)])
    alpha = np.clip(out[..., 3:4] / 255.0, 0, 1)
    rgb = np.where(alpha > 0.01, out[..., :3] / np.maximum(alpha, 0.01), 0)
    rgba = np.dstack([np.clip(rgb, 0, 255), out[..., 3]]).astype(np.uint8)
    frame = Image.new("RGB", (W, H), BG)
    fg = Image.fromarray(rgba, "RGBA")
    frame.paste(fg, (0, 0), fg)
    return frame


def save(out_dir, name, frames):
    path = out_dir / f"{name}.gif"
    frames[0].save(path, save_all=True, append_images=frames[1:],
                   duration=int(1000 / FPS), loop=0)
    print(f"{name}: {len(frames)} frames -> {path}")
    return path


def blink_base(idle, closed):
    """Composite only the eye band of closed onto idle, color-matched
    to idle skin so the face tone does not drift during the blink."""
    W, H = idle.size
    alpha = np.asarray(idle)[..., 3]
    ys, xs = np.where(alpha > 10)
    top, cx = ys.min(), (xs.min() + xs.max()) // 2
    # color-match closed -> idle using face-region statistics
    face = np.zeros((H, W), bool)
    face[top:top + int(0.18 * H), cx - int(0.12 * W):cx + int(0.12 * W)] = True
    face &= alpha > 10
    ia = np.asarray(idle).astype(np.float32)
    ca = np.asarray(closed).astype(np.float32)
    matched = ca.copy()
    for c in range(3):
        im_, is_ = ia[..., c][face].mean(), ia[..., c][face].std() + 1e-6
        cm, cs = ca[..., c][face].mean(), ca[..., c][face].std() + 1e-6
        matched[..., c] = (ca[..., c] - cm) * (is_ / cs) + im_
    closed_m = Image.fromarray(np.clip(matched, 0, 255).astype(np.uint8), "RGBA")
    # narrow eye band only, not the whole face
    mask = Image.new("L", idle.size, 0)
    ImageDraw.Draw(mask).ellipse(
        [cx - 0.10 * W, top + 0.055 * H, cx + 0.10 * W, top + 0.135 * H], fill=255)
    mask = mask.filter(ImageFilter.GaussianBlur(5))
    # exclude dark hair strands crossing the eye: keep original hair lines,
    # composite only skin/eye pixels (no double hair lines from closed image)
    lum = ia[..., :3].mean(axis=2)
    skin = np.clip((lum - 70) / 60, 0, 1)
    skin = gaussian_filter(skin, 2)
    mask_arr = (np.asarray(mask).astype(np.float32) * skin).astype(np.uint8)
    mask = Image.fromarray(mask_arr, "L")
    full = Image.composite(closed_m, idle, mask)
    half = Image.composite(closed_m, idle, mask.point(lambda v: v // 2))
    return half, full  # open -> half -> closed -> half -> open


def shaped_sin(t, period):
    s = math.sin(2 * math.pi * t / period)
    return math.copysign(abs(s) ** 0.8, s)  # dwell at extremes


def build(base, only=None):
    outfit = {}
    oj = base / "outfit.json"
    if oj.exists():
        outfit = json.loads(oj.read_text(encoding="utf-8"))
    if outfit.get("static_only"):
        print(f"{base}: static_only outfit, skipped")
        return []
    cfg = outfit.get("animation", {})
    regions = cfg.get("regions", {})
    out_dir = base / "anim"
    out_dir.mkdir(exist_ok=True)
    prefix = outfit.get("name", base.parent.parent.name)
    made = []

    def want(name):
        return only is None or name in only

    idle, closed = load(base, "pet_idle"), load(base, "pet_idle_closed")
    if idle and want("idle"):
        half, full = blink_base(idle, closed) if closed else (idle, idle)
        blink_seq = {29: half, 30: full, 31: full, 32: half}
        period = 55 / FPS
        frames = [warp(blink_seq.get(i, idle),
                       sway=1.8 * math.sin(2 * math.pi * (i / FPS) / period - 0.6),
                       breath=1.6 * math.sin(2 * math.pi * (i / FPS) / period))
                  for i in range(55)]
        made.append(save(out_dir, f"{prefix}_idle", frames))

    yawn = [load(base, f"pet_stretch_yawn_{c}") for c in "abcd"]
    if all(yawn) and want("stretch_yawn"):
        frames, fi = [], 0
        for idx, count in [(0, 7), (1, 10), (2, 7), (3, 10)]:
            for _ in range(count):
                p = fi / 33
                frames.append(warp(yawn[idx],
                                   sway=math.sin(2 * math.pi * fi / FPS / 4.6),
                                   scale_y=1 + 0.018 * math.sin(math.pi * min(p * 1.1, 1))))
                fi += 1
        made.append(save(out_dir, f"{prefix}_stretch_yawn", frames))

    happy = load(base, "pet_happy")
    if happy and want("happy"):
        frames = [warp(happy, sway=2.4 * math.sin(2 * math.pi * (i / FPS)),
                       scale_y=1 + 0.02 * abs(math.sin(math.pi * (i / FPS))))
                  for i in range(24)]
        made.append(save(out_dir, f"{prefix}_happy", frames))

    shy = load(base, "pet_shy")
    if shy and want("shy"):
        frames = [warp(shy, sway=1.1 * math.sin(2 * math.pi * (i / FPS) / 4),
                       breath=1.2 * math.sin(2 * math.pi * (i / FPS) / 4))
                  for i in range(48)]
        made.append(save(out_dir, f"{prefix}_shy", frames))

    drag = load(base, "pet_drag")
    if drag and want("drag"):
        frames = [warp(drag, sway=4.5 * math.sin(2 * math.pi * (i / FPS) / 1.5),
                       scale_y=1 + 0.01 * math.sin(2 * math.pi * (i / FPS) / 1.5 + 1))
                  for i in range(36)]
        made.append(save(out_dir, f"{prefix}_drag", frames))

    sit = load(base, "pose_sit")
    if sit and want("sit"):
        frames = [warp(sit, sway=0.8 * math.sin(2 * math.pi * (i / FPS) / 4 - 0.6),
                       breath=1.3 * math.sin(2 * math.pi * (i / FPS) / 4),
                       leg_sway=2.0 * math.sin(2 * math.pi * (i / FPS) / 2))
                  for i in range(48)]
        made.append(save(out_dir, f"{prefix}_sit", frames))

    prone = load(base, "pose_prone")
    if prone and want("prone"):
        region = regions.get("prone_calves", [0.73, 0.27, 0.29])
        frames = [warp(prone, region=region,
                       region_sway=8.0 * shaped_sin(i / FPS, 1.5),
                       torso_breath=1.2 * math.sin(2 * math.pi * (i / FPS) / 3))
                  for i in range(36)]
        made.append(save(out_dir, f"{prefix}_prone", frames))

    sleep = load(base, "pose_sleep")
    if sleep and want("sleep"):
        frames = [warp(sleep, torso_breath=1.8 * math.sin(2 * math.pi * (i / FPS) / 5))
                  for i in range(60)]
        made.append(save(out_dir, f"{prefix}_sleep", frames))

    return made


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("outfit_final_dir")
    ap.add_argument("--only", default=None, help="comma list: idle,prone,...")
    args = ap.parse_args()
    only = set(args.only.split(",")) if args.only else None
    build(Path(args.outfit_final_dir).expanduser(), only)
