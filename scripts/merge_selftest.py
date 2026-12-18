#!/usr/bin/env python3
"""把模擬器自主測試的分數（parts/part-*.json）併進 sites.json 的 depots.*.emu。

用法：python3 scripts/merge_selftest.py parts publish/sites.json
只更新這次有測到的倉口的 emu；其他欄位（scores / empty / suspect）原樣保留。

b102（複審）：
- 依站點合併：這次只交回 A，同倉 B 的舊分數保留（以前整個 emu 被換掉，B 就消失）。
- 原本的 sites.json 讀不出來時直接失敗、不寫檔（以前當成空資料，發布後會把其他倉的資料洗掉）。
  檔案不存在才從空資料開始。
- 沒有任何新分數時不動檔案、不改時間（以前照樣把 emuUpdated 往前移，看起來像有更新）。
- 每個倉口記下這次的更新時間 emuAt（舊版 App 不認得這個欄位，會直接忽略）。
"""
import glob
import json
import os
import sys
from datetime import datetime, timezone


def main(parts, target):
    data = {}
    if os.path.exists(target):
        try:
            with open(target, encoding="utf-8") as f:
                data = json.load(f)
        except (OSError, ValueError) as e:
            print(f"cannot read {target}: {e}; refusing to overwrite", file=sys.stderr)
            return 2
        if not isinstance(data, dict):
            print(f"{target} is not a JSON object; refusing to overwrite", file=sys.stderr)
            return 2
    depots = data.setdefault("depots", {})
    if not isinstance(depots, dict):
        print("depots is not an object; refusing to overwrite", file=sys.stderr)
        return 2
    now = datetime.now(timezone.utc).isoformat(timespec="seconds")
    count = 0
    for path in sorted(glob.glob(f"{parts}/part-*.json")):
        try:
            with open(path, encoding="utf-8") as f:
                items = json.load(f).get("depots") or {}
        except (OSError, ValueError, AttributeError):
            continue
        for url, entry in items.items():
            if not isinstance(entry, dict):
                continue
            scores = {k: int(v) for k, v in (entry.get("scores") or {}).items() if isinstance(v, (int, float)) and not isinstance(v, bool)}
            if not scores:
                continue
            depot = depots.setdefault(url, {"checked": 0, "suspect": [], "empty": []})
            old = depot.get("emu") if isinstance(depot.get("emu"), dict) else {}
            merged = dict(old)
            merged.update(scores)
            depot["emu"] = merged
            depot["emuAt"] = now
            count += len(scores)
    if count == 0:
        print("merged 0 emulator scores; sites.json unchanged")
        return 0
    data["emuUpdated"] = now
    tmp = target + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
    os.replace(tmp, target)
    print(f"merged {count} emulator scores")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))
