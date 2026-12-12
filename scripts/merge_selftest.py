#!/usr/bin/env python3
"""把模擬器自主測試的分數（parts/part-*.json）併進 sites.json 的 depots.*.emu。

用法：python3 scripts/merge_selftest.py parts publish/sites.json
只更新這次有測到的倉口的 emu；其他欄位（scores / empty / suspect）原樣保留。
"""
import glob
import json
import sys
from datetime import datetime, timezone

parts, target = sys.argv[1], sys.argv[2]
try:
    with open(target, encoding="utf-8") as f:
        data = json.load(f)
except (OSError, ValueError):
    data = {}
depots = data.setdefault("depots", {})
count = 0
for path in sorted(glob.glob(f"{parts}/part-*.json")):
    try:
        with open(path, encoding="utf-8") as f:
            items = json.load(f).get("depots") or {}
    except (OSError, ValueError):
        continue
    for url, entry in items.items():
        scores = {k: int(v) for k, v in (entry.get("scores") or {}).items() if isinstance(v, (int, float))}
        if not scores:
            continue
        depots.setdefault(url, {"checked": 0, "suspect": [], "empty": []})["emu"] = scores
        count += len(scores)
data["emuUpdated"] = datetime.now(timezone.utc).isoformat(timespec="seconds")
with open(target, "w", encoding="utf-8") as f:
    json.dump(data, f, ensure_ascii=False, indent=1)
print(f"merged {count} emulator scores")
