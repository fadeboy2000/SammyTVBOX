"""印出 uiautomator dump 裡目前有焦點的元件文字與位置。"""
import re, sys
xml = open(sys.argv[1], encoding='utf-8', errors='ignore').read()
for m in re.finditer(r'<node [^>]*?focused="true"[^>]*>', xml):
    node = m.group(0)
    t = re.search(r'text="([^"]*)"', node); b = re.search(r'bounds="([^"]*)"', node); r = re.search(r'resource-id="([^"]*)"', node)
    print('focused:', t.group(1) if t else '', r.group(1) if r else '', b.group(1) if b else '')
