# -*- coding: utf-8 -*-
"""產生電視版第三批風格（學習・教室 / 魔法・學院 / 愛情・信箱）與「極簡」的桌面圖示、電視橫幅、底圖與裝飾小圖。

用法：python3 scripts/gen_style_assets2.py <字型資料夾>（同 gen_style_assets.py）
"""
import math
import os
import random
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gen_style_assets import (BANNER_SIZES, ICON_SIZES, LEAN, MAIN, SANS, SERIF, banner, center_text, font, hexc,  # noqa: E402
                              noise, round_mask, vgrad, wood)
from PIL import Image, ImageDraw, ImageFilter  # noqa: E402


def rounded(S, body):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=S * 0.22, fill=255)
    img.paste(body, (0, 0), mask)
    return img


def stamp(d, cx, cy, r, text, f, col="#D23B3B", width=4):
    d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=hexc(col), width=width)
    center_text(d, (cx - r, cy - r, cx + r, cy + r), text, f, hexc(col))


# ---------------- 圖示 ----------------

def icon_study(S):
    body = wood(S, S, "#9B6B3D", seed=11)
    d = ImageDraw.Draw(body)
    m = S * 0.10
    d.rectangle([m, m, S - m, S - m * 1.6], fill=hexc("#2E5442"))
    d.rectangle([m, S - m * 1.6, S - m, S - m * 1.2], fill=hexc("#7A5230"))
    # 粉筆字（淡淡的白、略為歪斜）
    chalk = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    center_text(ImageDraw.Draw(chalk), (m, m, S - m, S - m * 1.6), "肥", font(SERIF, S * 0.42), (240, 240, 228, 235))
    chalk = chalk.rotate(-6, center=(S / 2, S / 2))
    body.alpha_composite(chalk)
    d = ImageDraw.Draw(body)
    # 粉筆
    d.rounded_rectangle([S * 0.56, S - m * 1.55, S * 0.74, S - m * 1.25], radius=S * 0.02, fill=hexc("#F4F1E6"))
    # 紅色「100」印章
    seal = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    stamp(ImageDraw.Draw(seal), S * 0.74, S * 0.30, S * 0.13, "100", font(SERIF, S * 0.10), width=max(2, S // 48))
    body.alpha_composite(seal.rotate(14, center=(S * 0.74, S * 0.30)))
    return rounded(S, body)


def orb(S, glyph=None):
    """水晶球（含底座）。S = 寬；高 = 1.15S。"""
    H = int(S * 1.15)
    img = Image.new("RGBA", (S, H), (0, 0, 0, 0))
    glow = Image.new("RGBA", (S, H), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([S * .02, S * .02, S * .98, S * .98], fill=(185, 163, 255, 120))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(S / 14)))
    ball = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    px = ball.load()
    cx, cy, r = S * 0.5, S * 0.5, S * 0.42
    hx, hy = S * 0.36, S * 0.32
    for y in range(S):
        for x in range(S):
            dd = math.hypot(x - cx, y - cy)
            if dd <= r:
                t = min(1, math.hypot(x - hx, y - hy) / (r * 1.5))
                c0, c1, c2 = (255, 255, 255), (185, 163, 255), (74, 46, 160)
                if t < 0.25:
                    k = t / 0.25
                    c = tuple(int(c0[i] + (c1[i] - c0[i]) * k) for i in range(3))
                else:
                    k = (t - 0.25) / 0.75
                    c = tuple(int(c1[i] + (c2[i] - c1[i]) * k) for i in range(3))
                a = 255 if dd < r - 1 else int(255 * (r - dd + 1))
                px[x, y] = c + (max(0, min(255, a)),)
    img.alpha_composite(ball, (0, 0))
    d = ImageDraw.Draw(img)
    if glyph:
        g = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        center_text(ImageDraw.Draw(g), (0, S * 0.04, S, S), glyph, font(SERIF, S * 0.38), hexc("#F6D77A", 230))
        img.alpha_composite(g.filter(ImageFilter.GaussianBlur(S / 60)))
        center_text(d, (0, S * 0.04, S, S), glyph, font(SERIF, S * 0.38), hexc("#FFF3C4"))
    for sx, sy, sr in ((0.30, 0.62, 0.025), (0.66, 0.40, 0.018), (0.58, 0.70, 0.015)):
        d.ellipse([S * sx - S * sr, S * sy - S * sr, S * sx + S * sr, S * sy + S * sr], fill=(255, 255, 255, 200))
    # 底座
    d.polygon([(S * 0.22, H * 0.98), (S * 0.78, H * 0.98), (S * 0.68, S * 0.86), (S * 0.32, S * 0.86)], fill=hexc("#7A5230"))
    d.rectangle([S * 0.18, H * 0.94, S * 0.82, H * 0.99], fill=hexc("#5A3A20"))
    return img


def stars(d, W, H, n, seed, cols=("#FFFFFF", "#F6D77A")):
    rnd = random.Random(seed)
    for _ in range(n):
        x, y, r = rnd.uniform(0, W), rnd.uniform(0, H), rnd.choice((1, 1, 1.5, 2))
        d.ellipse([x - r, y - r, x + r, y + r], fill=hexc(rnd.choice(cols), rnd.randint(140, 255)))


def sparkle(d, x, y, r, col="#FFF3B0"):
    d.polygon([(x, y - r), (x + r * 0.25, y - r * 0.25), (x + r, y), (x + r * 0.25, y + r * 0.25), (x, y + r), (x - r * 0.25, y + r * 0.25), (x - r, y), (x - r * 0.25, y - r * 0.25)], fill=hexc(col))


def icon_magic(S):
    body = vgrad(S, S, [(0, hexc("#5B3790")), (1, hexc("#1A1033"))])
    d = ImageDraw.Draw(body)
    stars(d, S, S, int(S / 6), 4)
    sparkle(d, S * 0.18, S * 0.20, S * 0.07)
    sparkle(d, S * 0.84, S * 0.28, S * 0.05)
    o = orb(int(S * 0.70), "肥")
    body.alpha_composite(o, (int(S * 0.15), int(S * 0.12)))
    return rounded(S, body)


def heart_poly(cx, cy, s, n=120):
    pts = []
    for i in range(n):
        t = i / n * 2 * math.pi
        x = 16 * math.sin(t) ** 3
        y = 13 * math.cos(t) - 5 * math.cos(2 * t) - 2 * math.cos(3 * t) - math.cos(4 * t)
        pts.append((cx + x * s, cy - y * s))
    return pts


def icon_love(S):
    body = vgrad(S, S, [(0, hexc("#FFD3DD")), (1, hexc("#FFB3C6"))])
    d = ImageDraw.Draw(body)
    rnd = random.Random(8)
    for _ in range(14):
        x, y, s = rnd.uniform(0, S), rnd.uniform(0, S), rnd.uniform(S * 0.004, S * 0.008)
        d.polygon(heart_poly(x, y, s), fill=(255, 255, 255, 150))
    shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).polygon(heart_poly(S * 0.5, S * 0.53, S * 0.024), fill=(140, 30, 60, 110))
    body.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(S / 50)))
    d = ImageDraw.Draw(body)
    d.polygon(heart_poly(S * 0.5, S * 0.49, S * 0.024), fill=hexc("#E2557B"))
    d.polygon(heart_poly(S * 0.40, S * 0.36, S * 0.006), fill=(255, 255, 255, 120))
    center_text(d, (S * 0.2, S * 0.26, S * 0.8, S * 0.72), "肥", font(SERIF, S * 0.30), hexc("#FFFFFF"))
    return rounded(S, body)


# ---------------- 底圖（1280x720） ----------------

def bg_study(W=1280, H=720):
    """整面黑板（木框＋粉筆槽），所有頁面的字都用粉筆色，任何位置都看得清楚。"""
    img = wood(W, H, "#9B6B3D", seed=21)
    bx0, by0, bx1, by1 = 16, 16, W - 16, H - 30
    board = vgrad(bx1 - bx0, by1 - by0, [(0, hexc("#33604B")), (1, hexc("#294A3A"))])
    smear = Image.new("RGBA", board.size, (0, 0, 0, 0))
    bd = ImageDraw.Draw(smear)
    rnd = random.Random(5)
    for _ in range(70):  # 擦過的粉筆痕
        x, y = rnd.uniform(0, board.width), rnd.uniform(0, board.height)
        bd.ellipse([x - 70, y - 7, x + 70, y + 7], fill=(255, 255, 255, 10))
    board.alpha_composite(smear.filter(ImageFilter.GaussianBlur(6)))
    img.paste(board, (bx0, by0))
    d = ImageDraw.Draw(img)
    d.rectangle([10, H - 26, W - 10, H - 12], fill=hexc("#6B4423"))
    d.rounded_rectangle([W - 230, H - 36, W - 168, H - 24], radius=4, fill=hexc("#F4F1E6"))
    d.rounded_rectangle([W - 156, H - 36, W - 120, H - 24], radius=4, fill=hexc("#F2C14E"))
    d.rounded_rectangle([W - 108, H - 40, W - 40, H - 24], radius=3, fill=hexc("#2B3A55"))
    chalk = (240, 240, 228, 110)
    d.text((40, H - 70), "值日生：肥山米", font=font(SERIF, 20), fill=chalk)
    d.text((W - 330, H - 70), "今日作業：看完一部好片 ✓", font=font(SERIF, 18), fill=chalk)
    return noise(img, 30, 6)


def bg_magic(W=1280, H=720):
    img = vgrad(W, H, [(0, hexc("#2C1A4F")), (0.6, hexc("#1A1033")), (1, hexc("#120B24"))])
    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([W * 0.45, -H * 0.4, W * 1.05, H * 0.5], fill=(120, 80, 200, 70))
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(90)))
    d = ImageDraw.Draw(img)
    stars(d, W, H, 260, 12)
    for x, y, r in ((1180, 640, 10), (90, 690, 8), (640, 700, 7), (980, 690, 9)):
        sparkle(d, x, y, r)
    # 月亮
    d.ellipse([W - 150, 18, W - 96, 72], fill=hexc("#F6E7A8"))
    d.ellipse([W - 136, 12, W - 86, 62], fill=hexc("#2C1A4F"))
    return noise(img, 24, 7)


def bg_love(W=1280, H=720):
    img = Image.new("RGBA", (W, H), hexc("#FFE9EE"))
    d = ImageDraw.Draw(img)
    for y in range(0, H, 30):
        for x in range((y // 30 % 2) * 15, W, 30):
            d.ellipse([x - 2, y - 2, x + 2, y + 2], fill=hexc("#FFC5D3"))
    top = vgrad(W, 74, [(0, hexc("#FFB3C6")), (1, hexc("#FFD3DD"))])
    img.paste(top, (0, 0))
    d = ImageDraw.Draw(img)
    for x in range(6, W, 16):
        d.ellipse([x - 2, 72, x + 2, 76], fill=hexc("#FFFFFF"))
    # 一串小愛心彩旗
    for i, x in enumerate(range(40, W, 90)):
        y = 6 + 6 * math.sin(i)
        d.polygon(heart_poly(x, y + 10, 0.55), fill=hexc(("#E2557B", "#F48FB1", "#FFFFFF")[i % 3], 200))
    rnd = random.Random(3)
    for _ in range(18):
        x, y, s = rnd.uniform(0, W), rnd.uniform(110, H), rnd.uniform(0.5, 1.1)
        d.polygon(heart_poly(x, y, s), fill=hexc("#F8BBD0", 120))
    return noise(img, 20, 8)


def icon_minimal(S):
    body = Image.new("RGBA", (S, S), hexc("#14161A"))
    d = ImageDraw.Draw(body)
    center_text(d, (0, -S * 0.04, S, S * 0.92), "肥", font(SANS, S * 0.48), hexc("#F2F3F5"))
    d.rounded_rectangle([S * 0.32, S * 0.78, S * 0.68, S * 0.83], radius=S * 0.025, fill=hexc("#2E6BFF"))
    return rounded(S, body)


def bg_minimal(W=1280, H=720):
    return Image.new("RGBA", (W, H), hexc("#14161A"))


# ---------------- 裝飾小圖 ----------------

def save_decor():
    xh = os.path.join(LEAN, "drawable-xhdpi")
    nodpi = os.path.join(LEAN, "drawable-nodpi")
    # 學習：「100分」紅印章（選到的片子蓋上）
    S = 200
    s = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(s)
    d.ellipse([8, 8, S - 8, S - 8], fill=(255, 255, 255, 170), outline=hexc("#D23B3B"), width=10)
    d.ellipse([22, 22, S - 22, S - 22], outline=hexc("#D23B3B"), width=3)
    center_text(d, (0, 28, S, 110), "100", font(SERIF, 62), hexc("#D23B3B"))
    center_text(d, (0, 104, S, 170), "分", font(SERIF, 50), hexc("#D23B3B"))
    s.rotate(-16, resample=Image.BICUBIC).save(os.path.join(nodpi, "study_stamp.png"))
    # 學習：膠帶
    t = Image.new("RGBA", (72, 26), (0, 0, 0, 0))
    ImageDraw.Draw(t).rectangle([0, 4, 71, 22], fill=hexc("#F2D27A", 210))
    t.rotate(-4, resample=Image.BICUBIC, expand=False).save(os.path.join(xh, "study_tape.png"))
    # 魔法：水晶球
    orb(240).save(os.path.join(nodpi, "magic_orb.png"))
    # 愛情：信封封口（V 字，拉伸鋪在按鈕上緣）
    f = Image.new("RGBA", (240, 40), (0, 0, 0, 0))
    ImageDraw.Draw(f).polygon([(0, 0), (240, 0), (120, 38)], fill=hexc("#FFD3DD"))
    f.save(os.path.join(xh, "love_flap.png"))
    print("ok decor")


def save_all():
    styles = {
        "study": (icon_study, bg_study, hexc("#2B4A3A"), hexc("#C8553D")),
        "magic": (icon_magic, bg_magic, hexc("#FFF3C4"), hexc("#B9A3FF")),
        "love": (icon_love, bg_love, hexc("#B83B5E"), hexc("#E2557B")),
        "minimal": (icon_minimal, bg_minimal, hexc("#F2F3F5"), hexc("#8FB0FF")),
    }
    for key, (icon, bgf, c1, c2) in styles.items():
        big = icon(768)
        for dens, size in ICON_SIZES.items():
            folder = os.path.join(MAIN, "mipmap-" + dens)
            big.resize((size, size), Image.LANCZOS).save(os.path.join(folder, f"ic_launcher_{key}.png"))
            round_mask(big).resize((size, size), Image.LANCZOS).save(os.path.join(folder, f"ic_launcher_{key}_round.png"))
        bg = bgf()
        if key != "minimal":  # 極簡的底是純色（bg_style_minimal.xml），不用圖
            bg.convert("RGB").save(os.path.join(LEAN, "drawable-nodpi", f"bg_style_{key}_img.jpg"), quality=86)
        for dens, w in BANNER_SIZES.items():
            banner(w, bg, icon, c1, c2).convert("RGB").save(os.path.join(LEAN, "mipmap-" + dens, f"ic_banner_{key}.webp"), "WEBP", quality=90, method=6)  # WebP：檔案小約 9 成
        print("ok", key)


if __name__ == "__main__":
    save_all()
    save_decor()
