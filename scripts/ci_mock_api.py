"""CI 用的假站點（type 4 遠端爬蟲格式），讓模擬器有固定的分類、篩選與影片可以測。

GET /config.json           → 兩個站點：第一個（預設首頁站）首頁空白，第二個才有分類 → 測自動挑首頁站
GET /empty                 → 空白站點（沒有分類也沒有影片）
GET /hollow                → 有分類但分類裡都沒有影片的站點
GET /api?filter=true       → 首頁：分類 + 篩選（年份 31 個值）+ 推薦
GET /api?t=..&pg=..        → 分類列表
GET /api?wd=..             → 搜尋（故意慢 2.5 秒：測「最愛站點」晚回來也排最前面）
GET /api2                  → 第二個有內容的站點，搜尋立刻回來
GET /v/*.mp4               → 測試影片 ci/test.mp4（支援 Range）
"""
import json
import os
import re
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

PORT = 8765
HOST = "http://10.0.2.2:%d" % PORT
VIDEO = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "ci", "test.mp4")


def vods(prefix, n, remark="HD"):
    return [{"vod_id": "%s-%d" % (prefix, i), "vod_name": "%s %d" % (prefix, i), "vod_pic": HOST + "/p/%d.jpg" % i, "vod_remarks": remark} for i in range(1, n + 1)]


CLASSES = [{"type_id": "1", "type_name": "电影"}, {"type_id": "2", "type_name": "综艺"}, {"type_id": "3", "type_name": "日剧"}, {"type_id": "4", "type_name": "日本动画"}]
YEARS = [{"n": "全部", "v": ""}] + [{"n": str(y), "v": str(y)} for y in range(2026, 1996, -1)]
AREAS = [{"n": "全部", "v": ""}] + [{"n": a, "v": a} for a in ["大陆", "香港", "台湾", "日本", "韩国", "美国", "英国", "法国", "泰国", "印度"]]
FILTERS = {c["type_id"]: [{"key": "year", "name": "年份", "value": YEARS}, {"key": "area", "name": "地区", "value": AREAS}] for c in CLASSES}


class Handler(BaseHTTPRequestHandler):
    def _send(self, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _video(self):
        with open(VIDEO, "rb") as f:
            data = f.read()
        start, end = 0, len(data) - 1
        m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        if m:
            start = min(int(m.group(1)), end)
            end = min(int(m.group(2)), end) if m.group(2) else end
        self.send_response(206 if m else 200)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Accept-Ranges", "bytes")
        if m:
            self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, len(data)))
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        self.wfile.write(data[start:end + 1])

    def do_GET(self):
        url = urlparse(self.path)
        if url.path.endswith(".mp4"):
            return self._video()
        q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path == "/list.json":  # 倉口清單（healthy.json 格式），給自主測試用
            return self._send({"urls": [{"name": "CI倉口", "url": HOST + "/config.json?small=1"}]})
        if url.path == "/config.json":
            # 其他類別各一個、兒童站超過 12 個（測「更多…」）；自主測試用 small=1 只測前面 8 個
            extra = [("短剧", 1), ("动漫", 1), ("直播", 1), ("养生", 1), ("幼儿", 13)]
            extra = [] if "small" in q else [{"key": "ci_x_%s_%d" % (n, i), "name": "🍉CI%s%d" % (n, i), "type": 4, "api": HOST + "/kids", "searchable": 0} for n, c in extra for i in range(1, c + 1)]
            return self._send({"sites": [{"key": "ci_empty", "name": "CI空白站", "type": 4, "api": HOST + "/empty", "searchable": 1, "quickSearch": 1},
                                         {"key": "ci_hollow", "name": "CI空分類站", "type": 4, "api": HOST + "/hollow", "searchable": 1, "quickSearch": 1},
                                         {"key": "ci_mock", "name": "CI测试站", "type": 4, "api": HOST + "/api", "searchable": 1, "quickSearch": 1, "filterable": 1},
                                         {"key": "ci_mock2", "name": "CI第二站", "type": 4, "api": HOST + "/api2", "searchable": 1, "quickSearch": 1},
                                         # 首頁頻道：同名的兒童站第一個是壞的（要自動換到第二個）；體育站只有影片沒有分類
                                         {"key": "ci_kids", "name": "🌏CI儿童┃启蒙", "type": 4, "api": HOST + "/empty", "searchable": 1, "quickSearch": 1},
                                         {"key": "ci_kids2", "name": "CI儿童启蒙[js]", "type": 4, "api": HOST + "/kids", "searchable": 1, "quickSearch": 1},
                                         {"key": "ci_kids3", "name": "🐰CI幼儿拼音", "type": 4, "api": HOST + "/api2", "searchable": 1, "quickSearch": 1},
                                         {"key": "ci_sport", "name": "🌐CI球通┃体育🌐", "type": 4, "api": HOST + "/sport", "searchable": 1, "quickSearch": 1}] + extra})
        if url.path == "/empty":
            return self._send({"list": []})
        if url.path == "/hollow":  # 有分類（像「綜合配置」）但每個分類都沒有影片
            if "filter" in q:
                return self._send({"class": [{"type_id": "c1", "type_name": "综合配置"}, {"type_id": "c2", "type_name": "网盘配置"}], "list": []})
            return self._send({"list": [], "page": 1, "pagecount": 1})
        if "play" in q:  # 播放網址直接就是影片，不用解析
            return self._send({"parse": 0, "url": q["play"]})
        if "ids" in q:
            vid = q["ids"].split(",")[0]
            return self._send({"list": [{"vod_id": vid, "vod_name": vid.replace("-", " ") + " 第一季", "vod_pic": "", "vod_remarks": "全3集",
                                         "vod_content": "CI 测试影片", "vod_play_from": "测试线路$$$备用线路",
                                         "vod_play_url": "$$$".join("#".join("第%d集$%s/v/%s%d.mp4" % (n, HOST, line, n) for n in (1, 2, 3)) for line in ("a", "b"))}]})
        if "wd" in q:
            if url.path == "/api":
                time.sleep(2.5)
            return self._send({"list": vods(q["wd"], 12, "1080P"), "page": 1, "pagecount": 1})
        if "t" in q:
            return self._send({"list": vods("分类%s" % q["t"], 24), "page": int(q.get("pg", 1)), "pagecount": 3})
        if "filter" in q:
            if url.path == "/sport":
                return self._send({"list": vods("球賽", 12)})
            if url.path == "/kids":
                return self._send({"class": [{"type_id": "k1", "type_name": "儿歌"}, {"type_id": "k2", "type_name": "故事"}], "list": vods("兒歌", 12)})
            return self._send({"class": CLASSES, "filters": FILTERS, "list": vods("推荐影片", 12)})
        return self._send({"list": []})

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
