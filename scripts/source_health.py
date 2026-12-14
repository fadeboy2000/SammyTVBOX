#!/usr/bin/env python3
"""每日檢測 TVBox 倉口，產生 healthy.json（多倉格式）與 report.json。

用法：
    python3 scripts/source_health.py --candidates sources/candidates.txt \
        --discovery sources/discovery.txt --out publish

候選倉口有兩個來源：
1. candidates.txt：手動指定的倉口（選填）。
2. discovery.txt：自動探索。從 tvbox.shenzjd.com 等導航站擷取頁面上的所有網址，
   並往下抓一層同站詳情頁，再交給檢測判斷是不是有效配置。

只用標準函式庫；若安裝了 cryptography 也能解開 AES-CBC 加密的配置。
評分規則與 App 內 SourceHealth.computeScore() 一致。

另外輸出 sites.json：每個健康倉口裡「首頁是空的」HTTP 型站點（type 0/1/4）。
只有連線成功、格式正確、卻沒有任何分類也沒有任何影片，才列入 empty（爬蟲站點伺服器跑不了，由 App 本機檢查）。
App（b44 起）用它在「換站點」清單隱藏站點；b48 起也顯示 scores（伺服器評分，與實際觀看的 ★ 分數分開）。
healthy.json 格式完全不變，舊版不受影響。
"""

import argparse
import merge_depots
import base64
import concurrent.futures
import json
import random
import re
import sys
import time
import urllib.parse
import urllib.request
from datetime import datetime, timezone

UA = "okhttp/5.0"
CONFIG_TIMEOUT = 10
PROBE_TIMEOUT = 8
SAMPLE_SIZE = 3
HISTORY_SIZE = 10
MIN_SCORE = 40
MAX_CANDIDATES = 400
BASE64_PREFIX = re.compile(r"[A-Za-z0-9]{8}\*\*")


URL_RE = re.compile(r"https?://[^\s\"'<>(){}\[\]，。、；：「」|\\^`]+")
IGNORE_HOST = re.compile(r"(^|\.)(w3\.org|schema\.org|googleapis\.com|gstatic\.com|google\.com|t\.me|telegram\.me|github\.com|vercel\.com|cloudflare\.com|jsdelivr\.net|unpkg\.com|googletagmanager\.com)$")
IGNORE_PATH = re.compile(r"(?i)\.(css|js|mjs|ico|svg|woff2?|ttf|map|m3u8?|mp4|apk|zip)(\?.*)?$|/_next/")
DETAIL_RE = re.compile(r"(?i)/(source|detail|item|s)/[\w-]+/?$")
MAX_DETAIL_PAGES = 150


def to_ascii(url):
    """把中文網域轉成 punycode、中文路徑做百分比編碼，urllib 才能連線。"""
    parts = urllib.parse.urlsplit(url)
    host = parts.hostname or ""
    try:
        host = host.encode("idna").decode("ascii")
    except UnicodeError:
        pass
    netloc = host + (f":{parts.port}" if parts.port else "")
    path = urllib.parse.quote(parts.path, safe="/%:@!$&'()*+,;=-._~")
    query = urllib.parse.quote(parts.query, safe="=&%:@!$'()*+,;/?-._~")
    return urllib.parse.urlunsplit((parts.scheme, netloc, path, query, ""))


def http_get(url, timeout, limit=None, headers=None):
    url = to_ascii(url)
    req = urllib.request.Request(url, headers={"User-Agent": UA, **(headers or {})})
    with urllib.request.urlopen(req, timeout=timeout) as res:
        data = res.read(limit) if limit else res.read()
        return res.status, data


def decode_config(url, raw):
    text = raw.decode("utf-8", errors="ignore").strip()
    if text.startswith("{") or text.startswith("["):
        return fix_relative(url, text)
    if "**" in text:
        m = BASE64_PREFIX.search(text)
        if m and m.end() < len(text):
            text = base64.b64decode(text[m.end():] + "===").decode("utf-8", errors="ignore")
    if text.startswith("2423"):
        text = decrypt_cbc(re.sub(r"\s+", "", text))
    return fix_relative(url, text)


def decrypt_cbc(data):
    try:
        from cryptography.hazmat.primitives import padding
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
    except ImportError:
        raise ValueError("需要 cryptography 才能解密")
    decode = bytes.fromhex(data).decode("utf-8", errors="ignore").lower()
    key = decode[decode.index("$#") + 2:decode.index("#$")].ljust(16, "0")[:16]
    iv = decode[-13:].ljust(16, "0")[:16]
    body = bytes.fromhex(data[data.index("2324") + 4:len(data) - 26])
    dec = Cipher(algorithms.AES(key.encode()), modes.CBC(iv.encode())).decryptor()
    plain = dec.update(body) + dec.finalize()
    unpad = padding.PKCS7(128).unpadder()
    return (unpad.update(plain) + unpad.finalize()).decode("utf-8", errors="ignore")


def fix_relative(url, text):
    base = url.rsplit("/", 1)[0] + "/"
    parent = urllib.parse.urljoin(base, "../")
    return text.replace('"../', '"' + parent).replace('"./', '"' + base)


def parse_json(text):
    # TVBox 配置常帶 // 註解
    cleaned = re.sub(r"(?m)^\s*//.*$", "", text)
    return json.loads(cleaned)


def read_candidates(path):
    items = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            row = line.strip()
            if not row or row.startswith("#") or row.startswith("//"):
                continue
            idx = row.rfind(",http")
            if idx > 0:
                items.append({"name": row[:idx].strip(), "url": row[idx + 1:].strip()})
            elif row.startswith("http"):
                items.append({"name": "", "url": row})
    return items


def extract_urls(page, text):
    """擷取文字或網頁中的網址；回傳 (候選倉口, 同站詳情頁)。"""
    own = (urllib.parse.urlsplit(page).hostname or "").lower()
    candidates, details = [], []
    for m in URL_RE.finditer(text):
        url = m.group().rstrip(".,;:!?)']")
        host = (urllib.parse.urlsplit(url).hostname or "").lower()
        if not host or IGNORE_HOST.search(host) or IGNORE_PATH.search(url):
            continue
        if host == own:
            if DETAIL_RE.search(urllib.parse.urlsplit(url).path):
                details.append(url)
            continue
        candidates.append(url)
    # 網頁連結常是相對路徑，例如 href="/source/41"
    for m in re.finditer(r'href="(/[^"]+)"', text):
        if DETAIL_RE.search(m.group(1)):
            details.append(urllib.parse.urljoin(page, m.group(1)))
    return candidates, details


def discover(path):
    """從導航站自動找出候選倉口。"""
    pages = []
    with open(path, encoding="utf-8") as f:
        pages = [l.strip() for l in f if l.strip() and not l.strip().startswith("#")]
    found, details_seen = {}, set()
    for page in pages:
        try:
            _, raw = http_get(page, CONFIG_TIMEOUT)
        except Exception as e:
            print(f"discovery failed: {page}: {e}")
            continue
        text = raw.decode("utf-8", errors="ignore")
        try:
            obj = parse_json(text)
            if isinstance(obj, dict) and isinstance(obj.get("urls"), list):
                for c in obj["urls"]:
                    if isinstance(c, dict) and c.get("url"):
                        found.setdefault(c["url"], c.get("name", ""))
                continue
        except ValueError:
            pass
        urls, details = extract_urls(page, text)
        direct = len(urls)
        for u in urls:
            found.setdefault(u, "")
        details = [d for d in dict.fromkeys(details) if d not in details_seen][:MAX_DETAIL_PAGES]
        details_seen.update(details)

        def fetch_detail(d):
            try:
                return extract_urls(page, http_get(d, CONFIG_TIMEOUT)[1].decode("utf-8", errors="ignore"))[0]
            except Exception:
                return []

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            for more in pool.map(fetch_detail, details):
                for u in more:
                    found.setdefault(u, "")
        print(f"discovery {page}: {direct} urls, {len(details)} detail pages, total {len(found)}")
    return [{"name": n, "url": u, "discovered": True} for u, n in found.items()]


def probe(url, expect=None):
    try:
        headers = {"Range": "bytes=0-1023"} if expect is None else {}
        status, body = http_get(url, PROBE_TIMEOUT, 64 * 1024, headers)
        if status >= 400:
            return False
        if expect is None:
            return True
        text = body.decode("utf-8", errors="ignore")
        if expect == "json":
            return '"list"' in text or '"class"' in text
        return "<list" in text or "<rss" in text or "<class" in text
    except Exception:
        return False


def inspect(obj, latency):
    if not isinstance(obj, dict):
        return {"ok": False, "latency": latency, "error": "不是有效的配置 JSON"}
    sites = obj.get("sites") or []
    if not sites:
        return {"ok": False, "latency": latency, "error": obj.get("msg") or "沒有任何站點"}
    result = {"ok": True, "latency": latency, "sites": len(sites), "lives": len(obj.get("lives") or []), "spider": -1, "samplePass": 0, "sampleTotal": 0}
    spider = str(obj.get("spider") or "").split(";")[0].strip()
    if spider.startswith("img+"):
        spider = spider[4:]
    if spider.startswith("http"):
        result["spider"] = 1 if probe(spider) else 0
    cms = [s for s in sites if isinstance(s, dict) and s.get("type") in (0, 1) and str(s.get("api", "")).startswith("http")]
    random.shuffle(cms)
    for site in cms[:SAMPLE_SIZE]:
        result["sampleTotal"] += 1
        api = site["api"]
        url = api + ("&" if "?" in api else "?") + "ac=list"
        if probe(url, "json" if site.get("type") == 1 else "xml"):
            result["samplePass"] += 1
    return result


def fetch(url):
    start = time.monotonic()
    try:
        status, raw = http_get(url, CONFIG_TIMEOUT)
        latency = int((time.monotonic() - start) * 1000)
        if status >= 400:
            return None, {"ok": False, "latency": latency, "error": f"HTTP {status}"}
        return parse_json(decode_config(url, raw)), latency
    except Exception as e:
        return None, {"ok": False, "latency": int((time.monotonic() - start) * 1000), "error": str(e)[:80] or "下載失敗"}


def check(item):
    obj, latency = fetch(item["url"])
    if obj is None:
        return item, latency, []
    if isinstance(obj, dict) and isinstance(obj.get("urls"), list):
        children = [{"name": c.get("name", ""), "url": c.get("url", "")} for c in obj["urls"] if isinstance(c, dict) and c.get("url")]
        return item, None, children
    result = inspect(obj, latency)
    if isinstance(obj, dict) and isinstance(obj.get("sites"), list):
        result["_sites"] = [x for x in obj["sites"] if isinstance(x, dict)]
        result["_meta"] = {k: obj.get(k) for k in ("spider", "parses", "lives", "flags", "rules", "ads")}
    return item, result, []


SITE_TIMEOUT = 8
MAX_SITES_PER_DEPOT = 60


def site_home(site):
    """仿 App 讀首頁：回傳 (分類數, 影片數)；連不上或格式不對回傳 None（= 不判定）。"""
    api = str(site.get("api", ""))
    kind = site.get("type")
    try:
        if kind == 4:
            url = api + ("&" if "?" in api else "?") + "filter=true"
        else:
            url = api
        status, body = http_get(url, SITE_TIMEOUT, 2 * 1024 * 1024)
        if status >= 400:
            return None
        text = body.decode("utf-8", errors="ignore").strip()
        if kind == 0:
            if "<rss" not in text:
                return None
            ids = re.findall(r"<ty[^>]*\sid=\"([^\"]+)\"", text)
            classes, videos = len(re.findall(r"<ty[\s>]", text)), len(re.findall(r"<video[\s>]", text))
        else:
            obj = json.loads(text)
            if not isinstance(obj, dict):
                return None
            types = [c for c in (obj.get("class") or []) if isinstance(c, dict)]
            ids = [str(c.get("type_id")) for c in types if c.get("type_id") is not None]
            classes, videos = len(obj.get("class") or []), len(obj.get("list") or [])
        if classes and not videos:
            # 有分類但首頁沒影片：再讀前兩個分類第一頁（與 App 相同的參數），都空才算空。
            if not ids:
                return None
            for tid in ids[:2]:
                n = category_count(api, kind, tid)
                if n is None:
                    return None
                if n > 0:
                    return classes, n
            return 0, 0
        return classes, videos
    except Exception:
        return None


def category_count(api, kind, tid):
    ac = "videolist" if kind == 0 else "detail"
    url = api + ("&" if "?" in api else "?") + urllib.parse.urlencode({"ac": ac, "t": tid, "pg": "1"})
    try:
        status, body = http_get(url, SITE_TIMEOUT, 2 * 1024 * 1024)
        if status >= 400:
            return None
        text = body.decode("utf-8", errors="ignore").strip()
        if kind == 0:
            return len(re.findall(r"<video[\s>]", text)) if "<rss" in text else None
        obj = json.loads(text)
        return len(obj.get("list") or []) if isinstance(obj, dict) else None
    except Exception:
        return None


def _get_text(url):
    start = time.monotonic()
    status, body = http_get(url, SITE_TIMEOUT, 2 * 1024 * 1024)
    if status >= 400:
        raise ValueError(f"HTTP {status}")
    return body.decode("utf-8", errors="ignore").strip(), int((time.monotonic() - start) * 1000)


def _q(api, params):
    return api + ("&" if "?" in api else "?") + urllib.parse.urlencode(params)


def _vods(kind, text):
    """回傳 [(id, name, 有沒有播放網址, 有沒有海報, 備註)]。"""
    if kind == 0:
        out = []
        for block in re.findall(r"<video[\s>].*?</video>", text, re.S):
            vid = re.search(r"<id>(.*?)</id>", block, re.S)
            name = re.search(r"<name>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</name>", block, re.S)
            play = re.search(r"<dd[^>]*>(?:<!\[CDATA\[)?\s*\S", block, re.S)
            pic = re.search(r"<pic>(?:<!\[CDATA\[)?\s*\S", block, re.S)
            note = re.search(r"<note>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</note>", block, re.S)
            out.append(((vid.group(1).strip() if vid else ""), (name.group(1).strip() if name else ""), bool(play), bool(pic), (note.group(1).strip() if note else "")))
        return out
    obj = json.loads(text)
    items = obj.get("list") if isinstance(obj, dict) else None
    return [(str(v.get("vod_id", "")), str(v.get("vod_name", "")), bool(str(v.get("vod_play_url") or "").strip()),
             bool(str(v.get("vod_pic") or "").strip()), str(v.get("vod_remarks") or "")) for v in (items or []) if isinstance(v, dict)]


# 與 App 的 SiteStatus.isJunk 同一套：明顯不是影片站（網盤設定工具、App 下載站）
TOOL_TYPE = re.compile(r"配置|设置|設置|设定|設定|cookie|登录|登錄|线程|線程|授权|授權|扫码|掃碼", re.I)
TOOL_ITEM = re.compile(r"配置|设置|設置|cookie|登录|登錄|线程|線程|授权|授權|扫码|掃碼|清除|\bapk\b|v8a|arm64|armeabi|v7a|安装包|安裝包|下载地址|下載地址", re.I)


def is_junk(type_names, vods):
    if len(type_names) >= 2 and sum(1 for n in type_names if TOOL_TYPE.search(n)) * 2 >= len(type_names):
        return True
    if not vods:
        return False
    if sum(1 for v in vods if TOOL_ITEM.search(v[1] + " " + v[4])) * 2 >= len(vods):
        return True
    return len(vods) <= 3 and not any(v[3] for v in vods)


def site_score(site):
    """伺服器評分（0~100），只給 HTTP 型站點（type 0/1/4）。連不上首頁回傳 (None, False)（不給分，App 不顯示）。

    與 App 的 SiteStatus.points 同一套：首頁讀得到 15、速度 15、分類 ≥2 個 10、片數（20 部滿分）15、
    有海報的比例 15、第一部片有播放網址 30。明顯不是影片站（is_junk）最多 20 分，並回報 junk=True（隱藏）。
    """
    api = str(site.get("api", ""))
    kind = site.get("type")
    try:
        text, ms = _get_text(_q(api, {"filter": "true"}) if kind == 4 else api)
        if kind == 0:
            if "<rss" not in text:
                return None, False
            tids = re.findall(r"<ty[^>]*\sid=\"([^\"]+)\"", text)
            names = [re.sub(r"<!\[CDATA\[|\]\]>", "", n).strip() for n in re.findall(r"<ty[^>]*>(.*?)</ty>", text, re.S)]
        else:
            obj = json.loads(text)
            if not isinstance(obj, dict):
                return None, False
            classes = [c for c in (obj.get("class") or []) if isinstance(c, dict)]
            tids = [str(c.get("type_id")) for c in classes if c.get("type_id") is not None]
            names = [str(c.get("type_name") or "") for c in classes]
        vods = _vods(kind, text)
    except Exception:
        return None, False
    score = 15
    score += 15 if ms <= 1000 else 0 if ms >= 8000 else round(15 * (8000 - ms) / 7000)
    score += 10 if len(tids) >= 2 else 5 if tids else 0
    if not vods and tids:
        try:
            vods = _vods(kind, _get_text(_q(api, {"ac": "videolist" if kind == 0 else "detail", "t": tids[0], "pg": "1"}))[0])
        except Exception:
            vods = []
    junk = is_junk(names, vods)
    if not vods:
        return score, junk
    score += round(15 * min(len(vods), 20) / 20)
    score += round(15 * sum(1 for v in vods if v[3]) / len(vods))
    if junk:
        return min(score, 20), True
    vid, play = vods[0][0], vods[0][2]
    if not play and vid:
        try:
            detail = _vods(kind, _get_text(_q(api, {"ac": "videolist" if kind == 0 else "detail", "ids": vid}))[0])
            play = bool(detail and detail[0][2])
        except Exception:
            play = False
    if play:
        score += 30
    return min(score, 100), False


def check_sites(depots, previous):
    """depots: {倉口網址: [站點...]}；previous: 上一次的 sites.json depots。"""
    jobs = []
    for url, sites in depots.items():
        http = [x for x in sites if x.get("type") in (0, 1, 4) and str(x.get("api", "")).startswith("http") and x.get("key")]
        for site in http[:MAX_SITES_PER_DEPOT]:
            jobs.append((url, site))
    out = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        for (url, site), (res, (sc, junk)) in zip(jobs, pool.map(lambda j: (site_home(j[1]), site_score(j[1])), jobs)):
            entry = out.setdefault(url, {"checked": 0, "suspect": [], "empty": [], "scores": {}})
            if sc is not None:
                entry["scores"][str(site["key"])] = sc
            if res is None and not junk:
                continue
            entry["checked"] += 1
            if res == (0, 0) or junk:
                entry["suspect"].append(str(site["key"]))
    for url, entry in out.items():
        prev = previous.get(url) or {}
        before = set(prev.get("suspect") or []) | set(prev.get("empty") or [])
        entry["empty"] = list(entry["suspect"])  # Mina 2026-12-12：看到空就藏，不必等第二天
    return out


def short_name(url):
    parts = urllib.parse.urlsplit(url)
    tail = urllib.parse.unquote(parts.path.rstrip("/").rsplit("/", 1)[-1]) if parts.path.strip("/") else ""
    return f"{parts.hostname}/{tail}" if tail else (parts.hostname or url)


def score(entry):
    if not entry.get("ok"):
        return 0
    total = weight = 0.0
    if entry.get("spider", -1) >= 0:
        total += 20 * entry["spider"]
        weight += 20
    if entry.get("sampleTotal", 0) > 0:
        total += 30 * entry["samplePass"] / entry["sampleTotal"]
        weight += 30
    lat = entry.get("latency", 0)
    speed = 1.0 if lat <= 1000 else 0.0 if lat >= 10000 else 1 - (lat - 1000) / 9000
    total += 20 * speed
    weight += 20
    hist = entry.get("history") or []
    rate = sum(1 for h in hist if h) / len(hist) if hist else (1.0 if entry.get("ok") else 0.0)
    total += 30 * rate
    weight += 30
    return round(total / weight * 100)


def read_previous_healthy(out_dir):
    """上一份已發布的 healthy.json 裡的倉口（不含總倉口）。"""
    try:
        with open(f"{out_dir}/healthy.json", encoding="utf-8") as f:
            urls = json.load(f).get("urls") or []
        return [u for u in urls if isinstance(u, dict) and u.get("url") and u.get("url") != merge_depots.MERGED_URL]
    except (OSError, ValueError, AttributeError):
        return []


def should_publish(new_ok, prev_count):
    """這批結果能不能發布：一個都不通不發；上次至少 10 個、這次剩不到三成也不發（多半是機器網路問題）。"""
    if new_ok <= 0:
        return False
    if prev_count >= 10 and new_ok < prev_count * 0.3:
        return False
    return True


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--candidates", required=True)
    ap.add_argument("--discovery", default="")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    previous = {}
    try:
        with open(f"{args.out}/report.json", encoding="utf-8") as f:
            for e in json.load(f).get("items", []):
                previous[e["url"]] = e
    except (OSError, ValueError):
        pass

    queue = read_candidates(args.candidates)
    if args.discovery:
        queue += discover(args.discovery)
    seen, results = set(), {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        while queue and len(seen) < MAX_CANDIDATES:
            batch = []
            for item in queue:
                if item["url"] in seen:
                    continue
                seen.add(item["url"])
                batch.append(item)
            queue = []
            for item, result, children in pool.map(check, batch):
                if children:
                    queue.extend(children)
                    continue
                results[item["url"]] = (item, result)

    now = datetime.now(timezone.utc).isoformat(timespec="seconds")
    depot_sites, depot_meta = {}, {}
    for url, (item, result) in results.items():
        meta = result.pop("_meta", None)
        if meta:
            depot_meta[url] = meta
        sites = result.pop("_sites", None)
        if sites:
            depot_sites[url] = sites
    # 發布前先看這批結果像不像真的：全部不通（或比上次少了七成以上）多半是 Actions 機器自己的網路出問題，
    # 這時保留上一份 healthy.json / merged.json / sites.json，不讓 App 隔天拿到空清單。
    prev_healthy = read_previous_healthy(args.out)
    new_ok = sum(1 for _, (item, result) in results.items() if result.get("ok") and item["url"] != merge_depots.MERGED_URL)
    publish = should_publish(new_ok, len(prev_healthy))
    items = []
    for url, (item, result) in results.items():
        prev = previous.get(url, {})
        # 不發布的那一輪不算進歷史（機器網路壞掉不該拉低每個倉口的穩定度）
        hist = (prev.get("history") or []) + ([bool(result.get("ok"))] if publish else [])
        entry = {"url": url, "name": item.get("name") or prev.get("name") or short_name(url), **result, "history": hist[-HISTORY_SIZE:], "time": now, "discovered": bool(item.get("discovered") or prev.get("discovered"))}
        entry["score"] = score(entry)
        items.append(entry)
    items.sort(key=lambda e: (-e["score"], e.get("latency", 0)))

    healthy = [{"name": e["name"], "url": e["url"]} for e in items if e.get("ok") and e["score"] >= MIN_SCORE]
    if publish and not healthy:
        publish = False
    if not publish:
        with open(f"{args.out}/report.json", "w", encoding="utf-8") as f:
            json.dump({"updated": now, "total": len(items), "healthy": len(healthy), "published": False, "items": items}, f, ensure_ascii=False, indent=2)
        print(f"NOT publishing: {len(healthy)} healthy now vs {len(prev_healthy)} last time; kept previous healthy.json / merged.json / sites.json")
        return 0

    previous_sites = {}
    try:
        with open(f"{args.out}/sites.json", encoding="utf-8") as f:
            previous_sites = json.load(f).get("depots") or {}
    except (OSError, ValueError, AttributeError):
        pass
    ok_urls = {e["url"] for e in items if e.get("ok") and e["score"] >= MIN_SCORE}
    depots = check_sites({u: depot_sites[u] for u in ok_urls if u in depot_sites}, previous_sites)

    # 總倉口：所有健康倉口的站點去重複合成一份（merge_depots.py），放在 healthy.json 第一個
    order = [e["url"] for e in items if e["url"] in ok_urls and e["url"] != merge_depots.MERGED_URL]
    key_map = merge_depots.load_key_map(args.out)
    merged, merged_scores, stats = merge_depots.build(depot_sites, depot_meta, order, depots, previous_sites, key_map)
    if merged.get("sites"):
        with open(f"{args.out}/merged.json", "w", encoding="utf-8") as f:
            json.dump(merged, f, ensure_ascii=False, indent=1)
        merge_depots.save_key_map(args.out, key_map)
        healthy.insert(0, {"name": merge_depots.MERGED_NAME, "url": merge_depots.MERGED_URL})
        entry = depots.setdefault(merge_depots.MERGED_URL, {"checked": 0, "suspect": [], "empty": [], "scores": {}})
        entry["scores"] = merged_scores
        entry["checked"] = len(merged_scores)
        entry["stats"] = stats
        print(f"merged depot: {stats}")

    with open(f"{args.out}/healthy.json", "w", encoding="utf-8") as f:
        json.dump({"urls": healthy}, f, ensure_ascii=False, indent=2)
    with open(f"{args.out}/report.json", "w", encoding="utf-8") as f:
        json.dump({"updated": now, "total": len(items), "healthy": len(healthy), "items": items}, f, ensure_ascii=False, indent=2)
    print(f"checked {len(items)} sources, {len(healthy)} healthy")
    # 模擬器自主測試的分數（site-selftest.yml 寫的 emu）原樣保留
    for url, prev in previous_sites.items():
        if isinstance(prev, dict) and prev.get("emu"):
            depots.setdefault(url, {"checked": 0, "suspect": [], "empty": [], "scores": {}})["emu"] = prev["emu"]
    with open(f"{args.out}/sites.json", "w", encoding="utf-8") as f:
        json.dump({"updated": now, "depots": depots}, f, ensure_ascii=False, indent=1)
    print(f"sites: {sum(e['checked'] for e in depots.values())} checked, {sum(len(e['suspect']) for e in depots.values())} empty today, {sum(len(e['empty']) for e in depots.values())} hidden")


if __name__ == "__main__":
    sys.exit(main())
