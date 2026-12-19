# -*- coding: utf-8 -*-
"""產生電視版新風格（昭和復古電視 / 電影院之夜 / 繪本森林）的桌面圖示、電視橫幅與底圖。

用法：python3 scripts/gen_style_assets.py <字型資料夾>
字型資料夾要有 NotoSerifCJKtc-Bold.otf 與 NotoSansCJKtc-Bold.otf（從 notofonts / googlefonts 下載）。
"""
import math
import os
import random
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

FONTS = sys.argv[1] if len(sys.argv) > 1 else "/tmp/styles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MAIN = os.path.join(ROOT, "app", "src", "main", "res")
LEAN = os.path.join(ROOT, "app", "src", "leanback", "res")
SERIF = os.path.join(FONTS, "NotoSerifCJKtc-Bold.otf")
SANS = os.path.join(FONTS, "NotoSansCJKtc-Bold.otf")
ICON_SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
BANNER_SIZES = {"mdpi": 320, "hdpi": 480, "xhdpi": 640, "xxhdpi": 960, "xxxhdpi": 1280}


def hexc(h, a=255):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4)) + (a,)


def font(path, size):
    return ImageFont.truetype(path, int(size))


def center_text(d, box, text, f, fill, stroke=0, stroke_fill=None):
    x0, y0, x1, y1 = box
    l, t, r, b = d.textbbox((0, 0), text, font=f, stroke_width=stroke)
    x = x0 + (x1 - x0 - (r - l)) / 2 - l
    y = y0 + (y1 - y0 - (b - t)) / 2 - t
    d.text((x, y), text, font=f, fill=fill, stroke_width=stroke, stroke_fill=stroke_fill)


def vgrad(w, h, stops):
    """垂直漸層：stops = [(位置0~1, 顏色)]"""
    img = Image.new("RGBA", (w, h))
    px = img.load()
    for y in range(h):
        t = y / max(1, h - 1)
        for i in range(len(stops) - 1):
            if stops[i][0] <= t <= stops[i + 1][0]:
                a, ca = stops[i]
                b, cb = stops[i + 1]
                k = (t - a) / max(1e-6, b - a)
                c = tuple(int(ca[j] + (cb[j] - ca[j]) * k) for j in range(4))
                break
        for x in range(w):
            px[x, y] = c
    return img


def noise(img, amount, seed=1):
    rnd = random.Random(seed)
    w, h = img.size
    layer = Image.new("L", (w // 2, h // 2))
    layer.putdata([128 + rnd.randint(-amount, amount) for _ in range(layer.width * layer.height)])
    layer = layer.resize((w, h), Image.BILINEAR)
    base = img.convert("RGB")
    out = Image.blend(base, Image.merge("RGB", (layer, layer, layer)), 0.06)
    return out.convert("RGBA")


# ---------------- 圖示主體（正方形 S，透明以外的整塊底） ----------------

def wood(w, h, base, seed=3):
    img = Image.new("RGBA", (w, h), hexc(base))
    d = ImageDraw.Draw(img)
    rnd = random.Random(seed)
    c = hexc(base)
    for _ in range(int(h / 3)):
        y = rnd.uniform(0, h)
        amp = rnd.uniform(1, 4) * h / 400
        shade = rnd.randint(-22, 14)
        col = tuple(max(0, min(255, c[i] + shade)) for i in range(3)) + (110,)
        pts = [(x, y + math.sin(x / (w / 6) + y) * amp) for x in range(0, w + 8, 8)]
        d.line(pts, fill=col, width=max(1, int(h / 260)))
    return img


def icon_retro(S):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    body = wood(S, S, "#6B4423")
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=S * 0.22, fill=255)
    img.paste(body, (0, 0), mask)
    d = ImageDraw.Draw(img)
    # 螢幕
    sx0, sy0, sx1, sy1 = S * 0.12, S * 0.16, S * 0.70, S * 0.80
    d.rounded_rectangle([sx0 - S * .03, sy0 - S * .03, sx1 + S * .03, sy1 + S * .03], radius=S * 0.12, fill=hexc("#2A1B10"))
    d.rounded_rectangle([sx0, sy0, sx1, sy1], radius=S * 0.10, fill=hexc("#2F6F6A"))
    for y in range(int(sy0), int(sy1), max(2, S // 64)):
        d.line([(sx0 + S * .03, y), (sx1 - S * .03, y)], fill=(0, 0, 0, 28), width=1)
    d.ellipse([sx0 + S * .05, sy0 + S * .05, sx0 + S * .16, sy0 + S * .12], fill=(255, 255, 255, 50))
    center_text(d, (sx0, sy0, sx1, sy1), "肥", font(SERIF, S * 0.40), hexc("#F3E5C8"))
    # 旋鈕
    for cy in (0.32, 0.56):
        cx, r = S * 0.85, S * 0.075
        d.ellipse([cx - r, S * cy - r, cx + r, S * cy + r], fill=hexc("#D9A441"), outline=hexc("#2A1B10"), width=max(1, S // 64))
        d.line([(cx, S * cy), (cx + r * 0.7, S * cy - r * 0.7)], fill=hexc("#2A1B10"), width=max(1, S // 48))
    # 喇叭格
    for i in range(3):
        y = S * (0.70 + i * 0.045)
        d.line([(S * 0.78, y), (S * 0.92, y)], fill=hexc("#3B2616"), width=max(1, S // 70))
    return img


def bulbs_rect(d, box, n, r, on, off):
    x0, y0, x1, y1 = box
    per = 2 * ((x1 - x0) + (y1 - y0))
    for i in range(n):
        t = per * i / n
        if t < x1 - x0:
            p = (x0 + t, y0)
        elif t < (x1 - x0) + (y1 - y0):
            p = (x1, y0 + t - (x1 - x0))
        elif t < 2 * (x1 - x0) + (y1 - y0):
            p = (x1 - (t - (x1 - x0) - (y1 - y0)), y1)
        else:
            p = (x0, y1 - (t - 2 * (x1 - x0) - (y1 - y0)))
        d.ellipse([p[0] - r, p[1] - r, p[0] + r, p[1] + r], fill=on if i % 2 == 0 else off)


def curtain(w, h, seed=5, folds=6):
    img = Image.new("RGBA", (w, h))
    px = img.load()
    for x in range(w):
        k = 0.5 + 0.5 * math.cos(x / w * folds * 2 * math.pi)
        r = int(70 + 90 * k)
        g = int(8 + 20 * k)
        b = int(20 + 25 * k)
        for y in range(h):
            px[x, y] = (r, g, b, 255)
    return img


def icon_cinema(S):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    bg = Image.new("RGBA", (S, S), hexc("#0E0B16"))
    left = curtain(int(S * 0.22), S)
    bg.paste(left, (0, 0))
    bg.paste(left.transpose(Image.FLIP_LEFT_RIGHT), (S - left.width, 0))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=S * 0.22, fill=255)
    img.paste(bg, (0, 0), mask)
    d = ImageDraw.Draw(img)
    box = (S * 0.22, S * 0.22, S * 0.78, S * 0.78)
    d.rounded_rectangle(box, radius=S * 0.06, fill=hexc("#2A0D14"), outline=hexc("#F5C542"), width=max(2, S // 40))
    bulbs_rect(d, (box[0] + S * .04, box[1] + S * .04, box[2] - S * .04, box[3] - S * .04), 16, max(1, S * 0.016), hexc("#FFE9A0"), hexc("#B8892A"))
    glow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    center_text(gd, box, "肥", font(SERIF, S * 0.34), hexc("#F5C542", 200))
    glow = glow.filter(ImageFilter.GaussianBlur(S / 40))
    img.alpha_composite(glow)
    center_text(d, box, "肥", font(SERIF, S * 0.34), hexc("#FFE08A"))
    return img


def tree(d, x, y, h, col, trunk="#7A5230"):
    d.rectangle([x - h * 0.05, y - h * 0.25, x + h * 0.05, y], fill=hexc(trunk))
    d.polygon([(x, y - h), (x - h * 0.32, y - h * 0.2), (x + h * 0.32, y - h * 0.2)], fill=hexc(col))


def icon_forest(S):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    bg = vgrad(S, S, [(0, hexc("#8EC5E8")), (0.55, hexc("#D9ECF4")), (0.56, hexc("#F4E9D8")), (1, hexc("#F4E9D8"))])
    d = ImageDraw.Draw(bg)
    d.ellipse([-S * .3, S * .62, S * .75, S * 1.3], fill=hexc("#7FAF6B"))
    d.ellipse([S * .3, S * .68, S * 1.4, S * 1.4], fill=hexc("#4E7D4A"))
    tree(d, S * 0.16, S * 0.78, S * 0.30, "#3F6B3B")
    tree(d, S * 0.86, S * 0.84, S * 0.26, "#2F5A2C")
    d.ellipse([S * .62, S * .08, S * .90, S * .20], fill=(255, 255, 255, 220))
    d.ellipse([S * .70, S * .04, S * .86, S * .18], fill=(255, 255, 255, 220))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=S * 0.22, fill=255)
    img.paste(bg, (0, 0), mask)
    d = ImageDraw.Draw(img)
    # 掛著的木牌
    d.line([(S * 0.5, S * 0.12), (S * 0.30, S * 0.30)], fill=hexc("#5C4630"), width=max(1, S // 60))
    d.line([(S * 0.5, S * 0.12), (S * 0.70, S * 0.30)], fill=hexc("#5C4630"), width=max(1, S // 60))
    d.ellipse([S * .48, S * .10, S * .52, S * .14], fill=hexc("#5C4630"))
    sign = (S * 0.22, S * 0.28, S * 0.78, S * 0.70)
    d.rounded_rectangle(sign, radius=S * 0.07, fill=hexc("#C99A5B"), outline=hexc("#7A5230"), width=max(2, S // 40))
    for i in range(3):
        y = sign[1] + (sign[3] - sign[1]) * (0.25 + i * 0.25)
        d.line([(sign[0] + S * .04, y), (sign[2] - S * .04, y)], fill=hexc("#B5864A"), width=max(1, S // 90))
    center_text(d, sign, "肥", font(SERIF, S * 0.30), hexc("#3B2A1A"))
    d.ellipse([S * .70, S * .60, S * .84, S * .70], fill=hexc("#C8553D"))
    d.ellipse([S * .76, S * .56, S * .86, S * .64], fill=hexc("#4E7D4A"))
    return img


def round_mask(img):
    S = img.width
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, S - 1, S - 1], fill=255)
    # 把方形內容放大一點填滿圓形
    big = img.resize((int(S * 1.08), int(S * 1.08)), Image.LANCZOS)
    off = (S - big.width) // 2
    tmp = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    tmp.paste(big, (off, off))
    out.paste(tmp, (0, 0), mask)
    return out


# ---------------- 底圖（1280x720） ----------------

def bg_retro(W=1280, H=720):
    img = Image.new("RGBA", (W, H), hexc("#2A1B10"))
    rnd = random.Random(7)
    x = 0
    while x < W:
        pw = rnd.randint(70, 110)
        shade = rnd.choice(["#2E1E12", "#33210F", "#2A1B10", "#301F14"])
        plank = wood(pw, H, shade, seed=rnd.randint(0, 999))
        img.paste(plank, (x, 0))
        ImageDraw.Draw(img).line([(x, 0), (x, H)], fill=hexc("#1A0F08"), width=3)
        x += pw
    d = ImageDraw.Draw(img)
    # 踢腳板
    d.rectangle([0, H - 46, W, H], fill=hexc("#1E130B"))
    d.line([(0, H - 46), (W, H - 46)], fill=hexc("#4A3220"), width=3)
    vign = Image.new("L", (W, H), 0)
    vd = ImageDraw.Draw(vign)
    for i in range(40):
        vd.rectangle([i * 6, i * 4, W - i * 6, H - i * 4], outline=int(150 - i * 3.7))
    vign = vign.filter(ImageFilter.GaussianBlur(30))
    dark = Image.new("RGBA", (W, H), (10, 5, 2, 255))
    img = Image.composite(dark, img, vign.point(lambda v: int(v * 0.8)))
    return noise(img, 40, 3)


def bg_cinema(W=1280, H=720):
    img = vgrad(W, H, [(0, hexc("#1A1226")), (0.5, hexc("#0E0B16")), (1, hexc("#08060D"))])
    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([W * 0.25, -H * 0.3, W * 0.75, H * 0.55], fill=(245, 197, 66, 34))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(80)))
    cw = 96
    left = curtain(cw, H, folds=3)
    shade = vgrad(cw, H, [(0, (0, 0, 0, 0)), (1, (0, 0, 0, 120))])
    left.alpha_composite(shade)
    img.paste(left, (0, 0))
    img.paste(left.transpose(Image.FLIP_LEFT_RIGHT), (W - cw, 0))
    d = ImageDraw.Draw(img)
    d.line([(cw, 0), (cw, H)], fill=hexc("#F5C542", 90), width=2)
    d.line([(W - cw, 0), (W - cw, H)], fill=hexc("#F5C542", 90), width=2)
    # 舞台地板
    d.rectangle([0, H - 30, W, H], fill=hexc("#140E1E"))
    return noise(img, 30, 5)


def bg_forest(W=1280, H=720):
    img = vgrad(W, H, [(0, hexc("#8EC5E8")), (0.30, hexc("#CFE6F2")), (0.45, hexc("#F4E9D8")), (1, hexc("#F1E3CC"))])
    d = ImageDraw.Draw(img)
    for cx, cy, s in ((180, 70, 1.0), (980, 50, 1.3), (640, 110, 0.7)):
        for dx, dy, r in ((0, 0, 30), (34, -12, 38), (72, 0, 28)):
            d.ellipse([cx + dx * s - r * s, cy + dy * s - r * s, cx + dx * s + r * s, cy + dy * s + r * s], fill=(255, 255, 255, 235))
    d.ellipse([-200, H - 150, 760, H + 260], fill=hexc("#A9C98F"))
    d.ellipse([520, H - 120, 1500, H + 300], fill=hexc("#7FAF6B"))
    d.ellipse([-100, H - 70, 600, H + 200], fill=hexc("#6E9E5C"))
    for x, y, h, c in ((60, H - 40, 120, "#3F6B3B"), (130, H - 30, 90, "#4E7D4A"), (1180, H - 50, 140, "#2F5A2C"), (1240, H - 34, 96, "#3F6B3B"), (1110, H - 30, 80, "#4E7D4A")):
        tree(d, x, y, h, c)
    for x, y in ((420, H - 40), (760, H - 30), (900, H - 52)):
        d.ellipse([x - 6, y - 6, x + 6, y + 6], fill=hexc("#C8553D"))
        d.ellipse([x + 8, y - 4, x + 18, y + 6], fill=hexc("#F2C14E"))
    return noise(img, 50, 9)


# ---------------- 橫幅（16:9） ----------------

def banner(W, bg, icon, name_col, sub_col):
    H = W * 9 // 16
    img = bg.resize((W, H), Image.LANCZOS).convert("RGBA")
    S = int(H * 0.56)
    ic = icon(S * 2).resize((S, S), Image.LANCZOS)
    x = int(W * 0.10)
    img.alpha_composite(ic, (x, (H - S) // 2))
    d = ImageDraw.Draw(img)
    f = font(SANS, H * 0.17)
    tx = x + S + int(W * 0.06)
    d.text((tx, H * 0.24), "肥山米", font=f, fill=name_col)
    d.text((tx, H * 0.52), "看電影", font=f, fill=sub_col)
    return img.convert("RGB")


def save_all():
    styles = {
        "retro": (icon_retro, bg_retro, hexc("#F3E5C8"), hexc("#D9A441")),
        "cinema": (icon_cinema, bg_cinema, hexc("#FFF4DC"), hexc("#F5C542")),
        "forest": (icon_forest, bg_forest, hexc("#3B2A1A"), hexc("#4E7D4A")),
    }
    for key, (icon, bgf, c1, c2) in styles.items():
        big = icon(768)
        for dens, size in ICON_SIZES.items():
            folder = os.path.join(MAIN, "mipmap-" + dens)
            big.resize((size, size), Image.LANCZOS).save(os.path.join(folder, f"ic_launcher_{key}.png"))
            round_mask(big).resize((size, size), Image.LANCZOS).save(os.path.join(folder, f"ic_launcher_{key}_round.png"))
        bg = bgf()
        bg.convert("RGB").save(os.path.join(LEAN, "drawable-nodpi", f"bg_style_{key}_img.jpg"), quality=86)
        for dens, w in BANNER_SIZES.items():
            banner(w, bg, icon, c1, c2).convert("RGB").save(os.path.join(LEAN, "mipmap-" + dens, f"ic_banner_{key}.webp"), "WEBP", quality=90, method=6)  # WebP：檔案小約 9 成
        print("ok", key)


def save_decor():
    """首頁裝飾小圖（drawable-xhdpi = 1dp 2px；旋鈕放 nodpi 由 View 尺寸縮放）。"""
    xh = os.path.join(LEAN, "drawable-xhdpi")
    os.makedirs(xh, exist_ok=True)
    # 復古電視：旋鈕
    S = 192
    k = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(k)
    d.ellipse([8, 14, S - 8, S - 2], fill=(0, 0, 0, 90))
    d.ellipse([8, 8, S - 8, S - 8], fill=hexc("#E8D9B5"), outline=hexc("#2A1B10"), width=8)
    d.ellipse([34, 34, S - 34, S - 34], fill=hexc("#D9A441"), outline=hexc("#8A6420"), width=4)
    for i in range(12):
        a = i / 12 * 2 * math.pi
        d.line([(S / 2 + math.cos(a) * 70, S / 2 + math.sin(a) * 70), (S / 2 + math.cos(a) * 82, S / 2 + math.sin(a) * 82)], fill=hexc("#2A1B10"), width=4)
    d.line([(S / 2, S / 2), (S / 2 + 40, S / 2 - 40)], fill=hexc("#2A1B10"), width=12)
    k.save(os.path.join(LEAN, "drawable-nodpi", "retro_knob.png"))
    # 復古電視：掃描線（重複鋪）
    sc = Image.new("RGBA", (4, 6), (0, 0, 0, 0))
    ImageDraw.Draw(sc).line([(0, 5), (3, 5)], fill=(0, 0, 0, 46))
    sc.save(os.path.join(xh, "retro_scan.png"))
    # 電影院：跑馬燈燈泡（重複鋪）
    b = Image.new("RGBA", (32, 16), (0, 0, 0, 0))
    d = ImageDraw.Draw(b)
    d.ellipse([9, 1, 23, 15], fill=(255, 220, 120, 70))
    d.ellipse([11, 3, 21, 13], fill=hexc("#FFE9A0"))
    d.ellipse([13, 5, 17, 9], fill=(255, 255, 255, 220))
    b.save(os.path.join(xh, "cinema_bulbs.png"))
    # 電影院：底片孔（重複鋪）
    f = Image.new("RGBA", (28, 20), hexc("#050407"))
    ImageDraw.Draw(f).rounded_rectangle([8, 5, 20, 15], radius=3, fill=hexc("#E9E2D0"))
    f.save(os.path.join(xh, "cinema_sprocket.png"))
    # 繪本森林：木牌吊繩＋釘子
    h = Image.new("RGBA", (64, 26), (0, 0, 0, 0))
    d = ImageDraw.Draw(h)
    d.line([(32, 4), (6, 26)], fill=hexc("#6B4E2E"), width=3)
    d.line([(32, 4), (58, 26)], fill=hexc("#6B4E2E"), width=3)
    d.ellipse([27, 0, 37, 10], fill=hexc("#5C4630"))
    h.save(os.path.join(xh, "forest_hanger.png"))
    # 繪本森林：拍立得木夾
    c = Image.new("RGBA", (28, 44), (0, 0, 0, 0))
    d = ImageDraw.Draw(c)
    d.rounded_rectangle([4, 0, 24, 44], radius=5, fill=hexc("#C8553D"), outline=hexc("#8E3524"), width=2)
    d.line([(8, 22), (20, 22)], fill=hexc("#8E3524"), width=2)
    c.save(os.path.join(xh, "forest_clip.png"))
    print("ok decor")


if __name__ == "__main__":
    save_all()
    save_decor()
