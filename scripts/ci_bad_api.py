"""壓力測試用的假倉口：站點與倉口故意傳回壞掉的內容，確認 App 不會被弄掛、也不會一直轉圈。

GET /config.json      → 一個正常的倉口，裡面每個站點各有一種毛病（KINDS），另外有三個壞掉的直播源
GET /cfg/<n>.json     → 倉口設定本身壞掉（CONFIGS 輪流）
GET /site/<kind>      → 站點介面（首頁、分類、搜尋、詳情、播放），內容依 kind 弄壞
GET /live/<kind>      → 直播清單
內容由網址決定（同一個網址每次都一樣），出問題時可以重現。
"""
import gzip
import json
import random
import time
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

PORT = 8766
HOST = "http://10.0.2.2:%d" % PORT
KINDS = ["mutate%d" % i for i in range(24)] + ["empty", "null", "array", "text", "html", "cut", "e500", "e404", "loop", "reset", "slow", "drip", "huge",
                                              "many", "deep", "gbk", "badgzip", "longname", "badurl", "noepisode", "manyepisodes", "badfilter", "folder", "nopic", "bignumber"]
WEIRD = [None, "", " ", 0, -1, 2 ** 63, 1.5, True, [], {}, [None], {"a": None}, "null", "\u0000\ud7ff\u202e", "$$$", "#", "$", "http://", "a" * 5000, "第1集", "javascript:alert(1)"]


def base(q, n=12):
    """一個站點正常時的回應。"""
    vods = [{"vod_id": "bad-%d" % i, "vod_name": "測試片 %d" % i, "vod_pic": HOST + "/p/%d.jpg" % i, "vod_remarks": "HD"} for i in range(n)]
    if "play" in q:
        return {"parse": 0, "url": HOST + "/v/a.mp4", "header": {"User-Agent": "x"}, "subs": [{"name": "s", "url": HOST + "/s.srt", "format": "application/x-subrip"}], "danmaku": [{"name": "d", "url": HOST + "/d.xml"}]}
    if "ids" in q:
        eps = "#".join("第%d集$%s/v/%d.mp4" % (i, HOST, i) for i in range(1, 6))
        return {"list": [{"vod_id": q["ids"], "vod_name": "測試片", "vod_pic": "", "vod_remarks": "全5集", "vod_year": "2026", "vod_area": "x", "vod_actor": "甲,乙", "vod_director": "丙",
                          "vod_content": "內容", "vod_play_from": "線路A$$$線路B", "vod_play_url": eps + "$$$" + eps}]}
    if "wd" in q:
        return {"list": [dict(v, vod_name=q["wd"]) for v in vods], "page": 1, "pagecount": 1}
    if "t" in q:
        return {"list": vods, "page": int(q.get("pg", "1") or 1), "pagecount": 3, "limit": 12, "total": 36}
    classes = [{"type_id": str(i), "type_name": "分類%d" % i} for i in range(1, 5)]
    filters = {"1": [{"key": "year", "name": "年份", "value": [{"n": "全部", "v": ""}, {"n": "2026", "v": "2026"}]}]}
    return {"class": classes, "filters": filters, "list": vods}


def mutate(value, rnd, rate):
    """隨機把 JSON 的某些值換成奇怪的值、刪掉欄位、重複項目。"""
    if rnd.random() < rate:
        return rnd.choice(WEIRD)
    if isinstance(value, dict):
        return {k: mutate(v, rnd, rate) for k, v in value.items() if rnd.random() > rate / 2}
    if isinstance(value, list):
        out = [mutate(v, rnd, rate) for v in value]
        return out + out[:3] if rnd.random() < rate else out
    return value


def special(kind, q):
    data = base(q)
    items = data.get("list") or [{}]
    if kind == "many":
        return base(q, 20000) if "ids" not in q and "play" not in q else data
    if kind == "longname":
        for v in items:
            v["vod_name"] = "很長的片名" * 400
            v["vod_remarks"] = "備註" * 500
    if kind == "badurl":
        if "play" in q:
            return {"parse": 0, "url": random.Random(str(q)).choice(["", "http://", "http://127.0.0.1:1/x.m3u8", "rtmp://x", "file:///sdcard/x", "http://[::1", "magnet:?xt=urn:btih:0", "http://%zz/", "content://x/y"])}
        for v in items:
            v["vod_pic"] = random.Random(str(v)).choice(["http://", "data:image/png;base64,xx", "//", "http://[::1", HOST + "/e500", "@Referer=x", "http://x@User-Agent="])
    if kind == "noepisode" and "ids" in q:
        items[0]["vod_play_url"] = random.Random(q["ids"]).choice(["", "$$$", "#", "$", "第1集$", "$$$#$$$"])
    if kind == "manyepisodes" and "ids" in q:
        items[0]["vod_play_from"] = "$$$".join("線%d" % i for i in range(60))
        items[0]["vod_play_url"] = "$$$".join("#".join("%d$%s/v/%d.mp4" % (i, HOST, i) for i in range(1500)) for _ in range(60))
    if kind == "badfilter" and "class" in data:
        data["filters"] = {"1": [{"key": None, "name": None, "value": None}, {}, None, {"key": "a", "name": "b", "value": [None, {}, {"n": None}]}], "2": None, "3": [], "x": {"a": 1}}
    if kind == "folder":
        for v in items:
            v["vod_tag"] = "folder"
    if kind == "nopic":
        for v in items:
            v.pop("vod_pic", None)
            v.pop("vod_name", None)
    if kind == "bignumber":
        data.update(page=2 ** 40, pagecount=-5, limit="x", total=1e300)
    return data


def config():
    sites = [{"key": "bad_" + k, "name": "壞_" + k, "type": 4 if i % 3 else 1, "api": HOST + "/site/" + k, "searchable": 1, "quickSearch": 1, "filterable": 1} for i, k in enumerate(KINDS)]
    lives = [{"name": "直播_" + k, "type": 0, "url": HOST + "/live/" + k, "epg": HOST + "/epg/{name}/{date}"} for k in ("weird", "json", "huge")]
    return {"sites": sites, "lives": lives, "parses": [{"name": "p", "type": 1, "url": HOST + "/parse?url="}]}


CONFIGS = [
    lambda: b"", lambda: b"null", lambda: b"[]", lambda: b"{}", lambda: b"<html>403</html>", lambda: b'{"sites":', lambda: json.dumps({"sites": None}).encode(),
    lambda: json.dumps({"sites": [None, {}, {"key": None}, 5, "x"]}).encode(), lambda: json.dumps({"sites": {"a": 1}}).encode(),
    lambda: b"\xef\xbb\xbf" + json.dumps(config()).encode(), lambda: ("// 註解\n" + json.dumps(config())).encode(),
    lambda: json.dumps(dict(config(), spider=HOST + "/e404.jar;md5;x")).encode(), lambda: json.dumps(dict(config(), spider=HOST + "/v/bad.jar")).encode(),
    lambda: json.dumps(dict(config(), lives=[None, {}, {"name": None, "url": None}], parses=[None, {}], flags=None, ijk=None, rules=[None, {}], doh=[None, {}], ads=None, hosts=[None], headers=[None, {}])).encode(),
    lambda: json.dumps({"urls": []}).encode(), lambda: json.dumps({"urls": [None, {}, {"url": None}]}).encode(), lambda: json.dumps({"urls": [{"name": "自己", "url": HOST + "/cfg/16.json"}]}).encode(),
    lambda: json.dumps({"sites": config()["sites"] * 120}).encode(), lambda: b"[" * 100000, lambda: json.dumps(config()).encode()[:700],
    lambda: json.dumps(mutate(config(), random.Random(1), 0.04)).encode(), lambda: json.dumps(mutate(config(), random.Random(2), 0.08)).encode(), lambda: json.dumps(mutate(config(), random.Random(3), 0.02)).encode(),
    lambda: json.dumps(mutate(config(), random.Random(4), 0.01)).encode(), lambda: json.dumps(mutate(config(), random.Random(5), 0.05)).encode(),
]


def live(kind):
    if kind == "weird":
        lines = ["", ",#genre#", "群組,#genre#", "台一", "台一,", ",http://x", "台一,http://", "台一,%s/v/a.m3u8" % HOST, "台一,%s/v/a.m3u8#%s/v/b.m3u8" % (HOST, HOST), "群組,#genre#", "空群組,#genre#",
                 "#EXTINF:-1 tvg-id= group-title=\"\",", "密碼_123,#genre#", "台二,rtmp://x", "台三,udp://@1.1.1.1:1", "台\u202e四,%s/e404" % HOST, "a" * 3000 + "," + HOST]
        return "\n".join(lines).encode()
    if kind == "huge":
        return "\n".join(["組%d,#genre#\n" % g + "\n".join("台%d-%d,%s/v/%d.m3u8" % (g, c, HOST, c) for c in range(400)) for g in range(40)]).encode()
    return json.dumps(mutate([{"name": "g", "channel": [{"name": "c%d" % i, "urls": [HOST + "/v/a.m3u8"], "epg": "x", "logo": "x"} for i in range(9)]} for _ in range(4)], random.Random(7), 0.08)).encode()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"

    def _send(self, body, code=200, ctype="application/json; charset=utf-8", headers=()):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in headers:
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        self.do_GET()

    def do_GET(self):
        try:
            self._get()
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _get(self):
        url = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(url.query, keep_blank_values=True).items()}
        parts = url.path.strip("/").split("/")
        # type 1 的站點用 ac=detail&ids / wd / t，首頁沒有參數；和 type 4 一樣看參數就能分
        if parts[0] == "config.json":
            return self._send(json.dumps(config()).encode())
        if parts[0] == "cfg":
            return self._send(CONFIGS[int(parts[1].split(".")[0]) % len(CONFIGS)]())
        if parts[0] == "live":
            return self._send(live(parts[1]), ctype="text/plain; charset=utf-8")
        if parts[0] == "epg":
            return self._send(json.dumps(mutate({"date": parts[-1], "epg_data": [{"title": "節目", "start": "0%d:00" % i, "end": "0%d:59" % i} for i in range(9)]}, random.Random(self.path), 0.1)).encode())
        if parts[0] != "site":
            return self._send(b"\x00\x01garbage" * 50, 404 if "e404" in self.path else 500 if "e500" in self.path else 200, "application/octet-stream")
        self._site(parts[1], q)

    def _site(self, kind, q):
        rnd = random.Random(kind + str(sorted(q.items())))
        good = json.dumps(base(q), ensure_ascii=False).encode()
        if kind.startswith("mutate"):
            rate = (0.01, 0.03, 0.08)[int(kind[6:]) % 3]
            return self._send(json.dumps(mutate(base(q), rnd, rate)).encode())
        if kind in ("empty", "null", "array", "text", "html"):
            return self._send({"empty": b"", "null": b"null", "array": b"[1,2,null]", "text": "請先登入".encode(), "html": b"<html><body>blocked</body></html>"}[kind])
        if kind == "cut":
            return self._send(good[:rnd.randint(1, len(good) - 1)])
        if kind in ("e500", "e404"):
            return self._send(good, int(kind[1:]))
        if kind == "loop":
            return self._send(b"", 302, headers=[("Location", self.path)])
        if kind == "reset":
            return self.connection.close()
        if kind == "slow":
            time.sleep(20)
            return self._send(good)
        if kind == "drip":
            self.send_response(200)
            self.end_headers()
            for b in good:
                self.wfile.write(bytes([b]))
                self.wfile.flush()
                time.sleep(0.05)
            return None
        if kind == "huge":
            return self._send(b'{"list":[],"msg":"' + b"x" * (30 << 20) + b'"}')
        if kind == "deep":
            return self._send(b'{"list":' + b"[" * 50000 + b"]" * 50000 + b"}")
        if kind == "gbk":
            return self._send(json.dumps(base(q), ensure_ascii=False).encode("gbk", "replace"))
        if kind == "badgzip":
            return self._send(gzip.compress(good)[:-20] if rnd.random() < 0.5 else zlib.compress(good), headers=[("Content-Encoding", "gzip")])
        return self._send(json.dumps(special(kind, q)).encode())

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
