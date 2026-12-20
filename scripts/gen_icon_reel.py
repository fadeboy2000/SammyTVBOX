# -*- coding: utf-8 -*-
"""固定桌面圖示「B 電影膠捲」：金色膠捲圈住「肥」（Mina 2026-12-13 選定）。

用法：python3 scripts/gen_icon_reel.py <字型資料夾>
字型資料夾要有 NotoSansCJKtc-Bold.otf（notofonts/noto-cjk Sans/OTF/TraditionalChinese）。
輸出：
  main/res/mipmap-*/ic_launcher_reel(.png/_round.png) 以及 ic_launcher(.png/_round.png)（手機版用）
  leanback/res/mipmap-*/ic_banner_reel.webp（電視橫幅 320x180dp）
設計單位沿用 design/新圖示-五種方案.html 的 220 方格。
"""
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFont

FONTS = sys.argv[1] if len(sys.argv) > 1 else "/tmp/fonts"
SANS = os.path.join(FONTS, "NotoSansCJKtc-Bold.otf")
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MAIN = os.path.join(ROOT, "app", "src", "main", "res")
TV = os.path.join(ROOT, "app", "src", "leanback", "res")

GOLD = (0xE8, 0xB8, 0x3A, 255)
INNER = (0x1A, 0x24, 0x40, 255)
TEXT = (0xF6, 0xD3, 0x6B, 255)
BG_IN = (0x2C, 0x3E, 0x66)
BG_OUT = (0x0D, 0x14, 0x26)


def gradient(w, h, cx, cy, radius):
    """徑向漸層 BG_IN → BG_OUT。"""
    img = Image.new("RGBA", (w, h))
    px = img.load()
    for y in range(h):
        for x in range(w):
            t = min(1.0, math.hypot(x - cx, y - cy) / radius)
            px[x, y] = tuple(int(BG_IN[i] + (BG_OUT[i] - BG_IN[i]) * t) for i in range(3)) + (255,)
    return img


def draw_reel(img, cx, cy, u):
    """以 (cx,cy) 為中心畫膠捲＋「肥」，u = 1 個設計單位的像素數（膠捲外徑 176u）。"""
    d = ImageDraw.Draw(img)
    r1, r2 = 88 * u, 74 * u
    d.ellipse([cx - r1, cy - r1, cx + r1, cy + r1], fill=GOLD)
    d.ellipse([cx - r2, cy - r2, cx + r2, cy + r2], fill=INNER)
    for k in range(12):
        a = math.radians(k * 30)
        hx, hy = cx + 81 * u * math.cos(a), cy + 81 * u * math.sin(a)
        d.rounded_rectangle([hx - 5 * u, hy - 5 * u, hx + 5 * u, hy + 5 * u], radius=2 * u, fill=INNER)
    f = ImageFont.truetype(SANS, int(96 * u))
    l, t, r, b = d.textbbox((0, 0), "肥", font=f)
    d.text((cx - (l + r) / 2, cy - (t + b) / 2 - 2 * u), "肥", font=f, fill=TEXT)


def icon(size, round_bg):
    s = size * 4
    u = s / 220
    bg = gradient(s, s, s * 0.5, s * 0.4, s * 0.75)
    draw_reel(bg, s / 2, s / 2, u)
    mask = Image.new("L", (s, s), 0)
    md = ImageDraw.Draw(mask)
    if round_bg:
        md.ellipse([0, 0, s - 1, s - 1], fill=255)
    else:
        md.rounded_rectangle([0, 0, s - 1, s - 1], radius=int(44 * u), fill=255)
    out = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    out.paste(bg, (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def banner(w, h):
    s = 2
    W, H = w * s, h * s
    img = gradient(W, H, W * 0.3, H * 0.4, W * 0.8)
    u = H * 0.66 / 176
    cx = H * 0.5
    draw_reel(img, cx, H / 2, u)
    d = ImageDraw.Draw(img)
    f = ImageFont.truetype(SANS, int(H * 0.22))
    x = cx + 88 * u + H * 0.10
    d.text((x, H * 0.20), "肥山米", font=f, fill=(0xFF, 0xF4, 0xDC, 255))
    d.text((x, H * 0.53), "看電影", font=f, fill=TEXT)
    return img.resize((w, h), Image.LANCZOS)


ICON = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
BANNER = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}

if __name__ == "__main__":
    for dpi, size in ICON.items():
        folder = os.path.join(MAIN, "mipmap-" + dpi)
        sq, rd = icon(size, False), icon(size, True)
        for name in ("ic_launcher_reel", "ic_launcher"):
            sq.save(os.path.join(folder, name + ".png"), optimize=True)
            rd.save(os.path.join(folder, name + "_round.png"), optimize=True)
    for dpi, k in BANNER.items():
        banner(int(320 * k), int(180 * k)).convert("RGB").save(os.path.join(TV, "mipmap-" + dpi, "ic_banner_reel.webp"), "WEBP", quality=90, method=6)  # WebP：檔案小約 8 成
    print("done")
