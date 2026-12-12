"""從 uiautomator dump 找首頁分類 chips 的中心點（第 N 個，從 0 起算）。用法：ci_chips.py ui.xml N"""
import re, sys
xml = open(sys.argv[1], encoding='utf-8', errors='ignore').read()
n = int(sys.argv[2])
items = []
for m in re.finditer(r'<node [^>]*?text="([^"]+)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    text, x1, y1, x2, y2 = m.group(1), *map(int, m.groups()[1:])
    cy = (y1 + y2) // 2
    if 260 <= cy <= 360 and x2 - x1 > 40:
        items.append(((x1 + x2) // 2, cy, text))
items.sort()
if n < len(items):
    print(items[n][0], items[n][1], items[n][2])
