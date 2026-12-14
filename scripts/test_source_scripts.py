"""總倉口 key 穩定性與每日發布保護的測試：python3 -m unittest discover -s scripts -p 'test_*.py'"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import merge_depots as m  # noqa: E402
import source_health as sh  # noqa: E402

A = {"key": "same", "name": "A", "type": 1, "api": "http://a.example/api.php"}
B = {"key": "same", "name": "B", "type": 1, "api": "http://b.example/api.php"}
DEPOTS = {"http://x/1.json": [A], "http://x/2.json": [B]}


def keys(order, key_map):
    merged, _, _ = m.build(DEPOTS, {}, order, {}, {}, key_map)
    return {s["name"]: s["key"] for s in merged["sites"]}


class MergedKeys(unittest.TestCase):

    def test_order_does_not_change_keys_without_history(self):
        self.assertEqual(keys(["http://x/1.json", "http://x/2.json"], {}), keys(["http://x/2.json", "http://x/1.json"], {}))

    def test_key_map_keeps_published_keys(self):
        key_map = {}
        first = keys(["http://x/2.json", "http://x/1.json"], key_map)
        again = keys(["http://x/1.json", "http://x/2.json"], key_map)
        self.assertEqual(first, again)
        self.assertEqual(len(set(first.values())), 2)

    def test_bootstrap_from_published_merged(self):
        # 舊版（依排序）發布了 B=same, A=same_xxx：升級後要沿用，舊觀看紀錄才找得到站
        with tempfile.TemporaryDirectory() as d:
            old, _, _ = m.build(DEPOTS, {}, ["http://x/2.json", "http://x/1.json"], {}, {})
            old["sites"][0]["key"], old["sites"][1]["key"] = "same", "same_legacy"
            names = {s["name"]: s["key"] for s in old["sites"]}
            with open(f"{d}/merged.json", "w", encoding="utf-8") as f:
                json.dump(old, f)
            key_map = m.load_key_map(d)
            self.assertEqual(keys(["http://x/1.json", "http://x/2.json"], key_map), names)
            m.save_key_map(d, key_map)
            self.assertEqual(m.load_key_map(d), key_map)

    def test_new_site_does_not_steal_key(self):
        key_map = {}
        keys(["http://x/1.json"], key_map)  # 只有 A 時 A 拿到 same
        both = keys(["http://x/2.json", "http://x/1.json"], key_map)
        self.assertEqual(both["A"], "same")
        self.assertNotEqual(both["B"], "same")


class PublishGuard(unittest.TestCase):

    def test_guard(self):
        self.assertFalse(sh.should_publish(0, 0))
        self.assertFalse(sh.should_publish(0, 50))
        self.assertFalse(sh.should_publish(5, 50))
        self.assertTrue(sh.should_publish(20, 50))
        self.assertTrue(sh.should_publish(3, 0))
        self.assertTrue(sh.should_publish(3, 5))


if __name__ == "__main__":
    unittest.main()
