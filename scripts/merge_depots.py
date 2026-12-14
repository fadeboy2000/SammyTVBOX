"""把所有健康倉口的站點去重複，合成一份「總倉口」（merged.json）。

Mina 2026-12-13：很多倉口裡的站點其實是同一個，合成一份完整站點列表、每天更新並評分，就不用一直換倉口。

* 同一個站點的判定：type + api + ext；爬蟲站（type 3）再加上它用的 jar——同名爬蟲換了 jar 可能是不同版本，分開算。
* 每個站點都帶自己的 jar（FongMi 支援站點層級的 jar），所以不同倉口的爬蟲可以放在同一份設定裡。
* 分數：模擬器實測總倉口的分數（emu）> 伺服器直接檢查的分數 > 原倉口的模擬器分數；低於門檻的藏掉。
  沒分數的爬蟲站先用「出現在幾個倉口」當人氣排序，隔天模擬器測完就有真分數。
* 電視盒記憶體有限：最多 MAX_SITES 個站點、MAX_JARS 個不同的 jar。
"""
import hashlib
import json
import urllib.parse
from collections import Counter

MERGED_URL = "https://raw.githubusercontent.com/fadeboy2000/SammyTVBOX/sources/merged.json"
MERGED_NAME = "總倉口（全部站點）"
MAX_SITES = 250
MAX_JARS = 15
MIN_SITE_SCORE = 40
MAX_PARSES = 30
MAX_LIVES = 15
# 不是影片的站（聽書、音樂、兒歌、課堂…）佔掉名額，總倉口不收
NOT_VIDEO = ("音乐", "音樂", "听书", "聽書", "有声", "有聲", "小说", "小說", "儿歌", "兒歌", "课堂", "課堂", "教育", "小学", "初中", "高中", "相声", "相聲", "广播", "廣播", "电台", "電台", "漫画", "漫畫", "阅读", "閱讀", "评书", "評書", "戏曲", "戲曲", "配置", "设置", "設置", "工具")


def _abs(base, value):
    if not isinstance(value, str) or not value.strip():
        return value
    v = value.strip()
    if v.startswith(("http://", "https://", "img+", "assets://", "file://", "proxy://")):
        return v
    if v.startswith(("./", "../")) or (("/" in v.split(";")[0]) and v.split(";")[0].endswith((".jar", ".js", ".py", ".json", ".txt"))):
        return urllib.parse.urljoin(base, v)
    return v


def _jar_id(jar):
    if not jar:
        return ""
    j = jar.split(";")[0].strip()
    if j.startswith("img+"):
        j = j[4:]
    return j


def _norm_api(api):
    a = str(api or "").strip()
    if a.startswith("http"):
        p = urllib.parse.urlsplit(a)
        a = urllib.parse.urlunsplit((p.scheme.lower(), p.netloc.lower(), p.path.rstrip("/"), p.query, ""))
    return a


def _identity(site, jar):
    ext = site.get("ext", "")
    ext = json.dumps(ext, sort_keys=True, ensure_ascii=False) if not isinstance(ext, str) else ext.strip()
    t = site.get("type")
    parts = [str(t), _norm_api(site.get("api")), ext]
    if t == 3:
        parts.append(_jar_id(jar))
    return "\u0001".join(parts)


def ident_id(ident):
    return hashlib.md5(ident.encode()).hexdigest()


def site_ident(site):
    """已發布的總倉口站點（api/ext/jar 都已是絕對網址）→ 身分，和 build() 裡的算法一致。"""
    return _identity(site, site.get("jar") or "")


def load_key_map(out_dir):
    """站點 key 對照表：一個站點一旦發過某個 key，之後永遠用同一個（觀看紀錄、收藏、續播都靠 key 找站點）。

    merged_keys.json 不存在時（第一次升級到這版）從目前已發布的 merged.json 建立，
    讓今天以前的紀錄繼續對得上。"""
    try:
        with open(f"{out_dir}/merged_keys.json", encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data, dict) and isinstance(data.get("keys"), dict):
            return {str(k): str(v) for k, v in data["keys"].items()}
    except (OSError, ValueError):
        pass
    key_map = {}
    try:
        with open(f"{out_dir}/merged.json", encoding="utf-8") as f:
            sites = json.load(f).get("sites") or []
        taken = set()
        for site in sites:
            if not isinstance(site, dict) or not site.get("key"):
                continue
            key = str(site["key"])
            iid = ident_id(site_ident(site))
            if iid in key_map or key in taken:
                continue
            key_map[iid] = key
            taken.add(key)
    except (OSError, ValueError, AttributeError):
        pass
    return key_map


def save_key_map(out_dir, key_map):
    with open(f"{out_dir}/merged_keys.json", "w", encoding="utf-8") as f:
        json.dump({"keys": dict(sorted(key_map.items()))}, f, ensure_ascii=False, indent=0)


def assign_keys(groups, key_map=None):
    """每個站點的 key 只看它自己的身分，不看當天倉口排序。

    * 發過 key 的站點（key_map 裡有）沿用原 key。
    * 新站點：原 key 沒被任何站點用過才用原 key，否則加上身分的短雜湊。
      新站點依身分排序處理，同一批候選不管倉口分數怎麼排，結果都一樣。"""
    if key_map is None:
        key_map = {}
    taken = set(key_map.values())
    keys = {}
    fresh = []
    for ident in groups:
        iid = ident_id(ident)
        if iid in key_map:
            keys[ident] = key_map[iid]
        else:
            fresh.append(ident)
    for ident in sorted(fresh):
        iid = ident_id(ident)
        raw = str(groups[ident]["site"]["key"])
        key = raw if raw not in taken else f"{raw}_{iid[:6]}"
        n = 6
        while key in taken:  # 極少見：短雜湊也撞到
            n += 2
            key = f"{raw}_{iid[:n]}"
        taken.add(key)
        key_map[iid] = key
        keys[ident] = key
    return keys


def build(depots, metas, order, site_checks, previous_sites, key_map=None):
    """depots: {倉口網址: [站點...]}；metas: {倉口網址: {spider, parses, lives, ...}}；
    order: 依倉口分數排好的網址；site_checks: 今天伺服器檢查結果（sites.json 的 depots）；
    previous_sites: 昨天的 sites.json depots（含 emu）；
    key_map: 站點身分 → 已發過的 key（merged_keys.json，會就地更新）。回傳 (merged 設定, 總倉口的分數表)。"""
    groups = {}
    popularity = Counter()
    for url in order:
        meta = metas.get(url) or {}
        base = url.rsplit("/", 1)[0] + "/"
        spider = _abs(base, str(meta.get("spider") or "").strip())
        seen_here = set()
        for raw in depots.get(url) or []:
            if not isinstance(raw, dict) or not raw.get("key") or not raw.get("api"):
                continue
            if any(w in str(raw.get("name") or "") for w in NOT_VIDEO):
                continue
            site = dict(raw)
            for k in ("api", "ext", "jar"):
                if isinstance(site.get(k), str):
                    site[k] = _abs(base, site[k])
            jar = site.get("jar") or (spider if site.get("type") == 3 else "")
            if site.get("type") == 3:
                jid = _jar_id(jar)
                api = str(site.get("api"))
                # 爬蟲 class（csp_xxx）一定要有可下載的 jar；.js/.py 爬蟲不用
                if api.startswith("csp_") and not jid.startswith("http"):
                    continue
                if jar:
                    site["jar"] = jar
            ident = _identity(site, jar)
            if ident in seen_here:
                continue
            seen_here.add(ident)
            popularity[ident] += 1
            g = groups.setdefault(ident, {"site": site, "refs": []})
            g["refs"].append((url, str(raw.get("key"))))

    prev_merged = (previous_sites or {}).get(MERGED_URL) or {}

    def score_of(ident, key):
        if key in (prev_merged.get("emu") or {}):
            return int(prev_merged["emu"][key])
        direct = [((site_checks.get(u) or {}).get("scores") or {}).get(k) for u, k in groups[ident]["refs"]]
        direct = [d for d in direct if isinstance(d, (int, float))]
        if direct:
            return int(max(direct))
        emu = [(((previous_sites or {}).get(u) or {}).get("emu") or {}).get(k) for u, k in groups[ident]["refs"]]
        emu = [e for e in emu if isinstance(e, (int, float))]
        return int(max(emu)) if emu else None

    def is_empty(ident):
        return any(k in ((site_checks.get(u) or {}).get("empty") or []) for u, k in groups[ident]["refs"])

    keys = assign_keys(groups, key_map)
    items = []
    for ident, g in groups.items():
        key = keys[ident]
        sc = score_of(ident, key)
        if is_empty(ident) and (sc is None or sc >= MIN_SITE_SCORE):
            sc = 0
        if sc is not None and sc < MIN_SITE_SCORE:
            continue
        rank = sc if sc is not None else 45 + 3 * min(popularity[ident], 10)
        items.append((rank, popularity[ident], key, ident))
    items.sort(key=lambda x: (-x[0], -x[1]))

    sites, jars, scores = [], Counter(), {}
    for rank, pop, key, ident in items:
        if len(sites) >= MAX_SITES:
            break
        site = dict(groups[ident]["site"])
        site["key"] = key
        jid = _jar_id(site.get("jar")) if site.get("type") == 3 else ""
        if jid and jid not in jars and len(jars) >= MAX_JARS:
            continue
        if jid:
            jars[jid] += 1
        sites.append(site)
        sc = score_of(ident, key)
        if sc is not None:
            scores[key] = sc

    merged = {"sites": sites}
    if jars:
        top = jars.most_common(1)[0][0]
        for s in sites:
            if s.get("type") == 3 and _jar_id(s.get("jar")) == top:
                merged["spider"] = s["jar"]
                break
    for field, limit, keyf in (("parses", MAX_PARSES, lambda x: (x.get("type"), x.get("url"))), ("lives", MAX_LIVES, lambda x: x.get("url") or x.get("api") or x.get("name")), ("flags", 200, lambda x: x), ("ads", 500, lambda x: x), ("rules", 200, lambda x: json.dumps(x, sort_keys=True, ensure_ascii=False))):
        out, seen = [], set()
        for url in order:
            base = url.rsplit("/", 1)[0] + "/"
            for x in (metas.get(url) or {}).get(field) or []:
                if len(out) >= limit:
                    break
                if isinstance(x, dict):
                    x = dict(x)
                    for k in ("url", "api", "ext", "jar"):
                        if isinstance(x.get(k), str):
                            x[k] = _abs(base, x[k])
                try:
                    k = keyf(x)
                    k = json.dumps(k, sort_keys=True, ensure_ascii=False) if not isinstance(k, str) else k
                except Exception:
                    continue
                if k in seen:
                    continue
                seen.add(k)
                out.append(x)
        if out:
            merged[field] = out
    stats = {"depots": len(order), "unique": len(groups), "kept": len(sites), "jars": len(jars)}
    return merged, scores, stats
