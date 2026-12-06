#!/usr/bin/env python3
"""TrendWatch collector: pulls trending items from public sources and writes docs/feed.json."""
import json, os, sys, time
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from urllib.parse import quote
import requests

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, "..", "docs", "feed.json")
UA = "TrendWatch/1.0 (personal trend dashboard)"
NOW = time.time()
GEOS = [g.strip() for g in os.environ.get("GEOS", "US,PH").split(",") if g.strip()]

# Reddit: which subreddits feed which category (edit freely)
SUBS = {
    "stories":  ["worldnews", "news", "technology"],
    "topics":   ["popular", "todayilearned", "science"],
    "products": ["BuyItForLife", "gadgets", "deals"],
    "videos":   ["videos", "Documentaries"],
}
VIDEO_DOMAINS = ("youtube.com", "youtu.be", "v.redd.it", "vimeo.com", "streamable.com")


def http(url, params=None, headers=None, method="get", **kw):
    h = {"User-Agent": UA}
    h.update(headers or {})
    err = None
    for _ in range(2):
        try:
            r = requests.request(method, url, params=params, headers=h, timeout=20, **kw)
            r.raise_for_status()
            return r
        except Exception as e:
            err = e
            time.sleep(1)
    print(f"  ! {url[:80]}: {err}", file=sys.stderr)
    return None


def iso(ts):
    return datetime.fromtimestamp(ts, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def ts_of(s):
    return datetime.fromisoformat(s.replace("Z", "+00:00")).timestamp()


def age_h(ts):
    return max((NOW - ts) / 3600.0, 1.0)


def mk(category, source, nid, title, url, thumb=None, published=None,
       metrics=None, primary=None, velocity=None, unit=None):
    return {"id": f"{source}:{nid}", "category": category, "source": source,
            "title": title, "url": url, "thumb": thumb, "published": published,
            "metrics": metrics or {}, "primary": primary,
            "velocity": round(velocity, 2) if velocity is not None else None,
            "velocity_unit": unit}


def parse_traffic(s):
    s = (s or "").replace("+", "").replace(",", "").strip().upper()
    try:
        if s.endswith("K"): return float(s[:-1]) * 1e3
        if s.endswith("M"): return float(s[:-1]) * 1e6
        return float(s)
    except ValueError:
        return None


# ---------------------------------------------------------------- sources
def hackernews():
    r = http("https://hn.algolia.com/api/v1/search",
             params={"tags": "front_page", "hitsPerPage": 30})
    if not r: return []
    out = []
    for h in r.json().get("hits", []):
        ts = h.get("created_at_i", NOW)
        pts = h.get("points") or 0
        out.append(mk("stories", "Hacker News", h["objectID"], h.get("title", ""),
                      h.get("url") or f"https://news.ycombinator.com/item?id={h['objectID']}",
                      published=iso(ts),
                      metrics={"points": pts, "comments": h.get("num_comments") or 0},
                      primary="points", velocity=pts / age_h(ts), unit="pts/h"))
    return out


def wikipedia():
    def top(day):
        u = ("https://wikimedia.org/api/rest_v1/metrics/pageviews/top/en.wikipedia/"
             f"all-access/{day:%Y/%m/%d}")
        r = http(u)
        return r.json()["items"][0]["articles"] if r else None
    today = datetime.now(timezone.utc).date()
    latest = prev = None
    for back in (1, 2):
        latest = top(today - timedelta(days=back))
        if latest:
            prev = top(today - timedelta(days=back + 1))
            break
    if not latest or not prev: return []
    prev_views = {a["article"]: a["views"] for a in prev}
    bad = ("Main_Page", "Special:", "Wikipedia:", "Portal:", "Help:", "File:", "Category:", "Talk:", "-")
    out = []
    for a in latest:
        n = a["article"]
        if n.startswith(bad) or a["views"] < 20000 or n not in prev_views: continue
        pv = prev_views[n]
        chg = (a["views"] - pv) / pv * 100 if pv else 0
        out.append(mk("topics", "Wikipedia", n, n.replace("_", " "),
                      f"https://en.wikipedia.org/wiki/{n}",
                      metrics={"views": a["views"], "prev_day": pv},
                      primary="views", velocity=chg, unit="% vs prev day"))
    out.sort(key=lambda x: -x["velocity"])
    return out[:25]


def google_trends():
    ns = {"ht": "https://trends.google.com/trending/rss"}
    out = []
    for geo in GEOS:
        r = http("https://trends.google.com/trending/rss", params={"geo": geo})
        if not r: continue
        root = ET.fromstring(r.content)
        for it in root.iter("item"):
            title = it.findtext("title", "")
            traffic = parse_traffic(it.findtext("ht:approx_traffic", "", ns))
            pub = it.findtext("pubDate")
            ts = parsedate_to_datetime(pub).timestamp() if pub else NOW
            m = {"searches": traffic} if traffic else {}
            out.append(mk("topics", f"Google Trends {geo}", quote(title), title,
                          f"https://trends.google.com/trends/explore?q={quote(title)}&geo={geo}",
                          thumb=it.findtext("ht:picture", None, ns), published=iso(ts),
                          metrics=m, primary="searches" if m else None,
                          velocity=(traffic / age_h(ts)) if traffic else None, unit="searches/h"))
    return out


def google_news():
    out = []
    for geo in GEOS:
        r = http("https://news.google.com/rss",
                 params={"hl": f"en-{geo}", "gl": geo, "ceid": f"{geo}:en"})
        if not r: continue
        root = ET.fromstring(r.content)
        for i, it in enumerate(list(root.iter("item"))[:15]):
            pub = it.findtext("pubDate")
            ts = parsedate_to_datetime(pub).timestamp() if pub else NOW
            link = it.findtext("link", "")
            out.append(mk("stories", f"Google News {geo}", link[-40:] or i,
                          it.findtext("title", ""), link,
                          published=iso(ts), metrics={"position": i + 1}))
    return out


def reddit():
    base, hdr = "https://www.reddit.com", {}
    cid, sec = os.environ.get("REDDIT_CLIENT_ID"), os.environ.get("REDDIT_CLIENT_SECRET")
    if cid and sec:
        t = http("https://www.reddit.com/api/v1/access_token", method="post",
                 auth=(cid, sec), data={"grant_type": "client_credentials"})
        if t:
            base, hdr = "https://oauth.reddit.com", {"Authorization": f"bearer {t.json()['access_token']}"}
    out = []
    for cat, subs in SUBS.items():
        for s in subs:
            r = http(f"{base}/r/{s}/hot.json", params={"limit": 25, "raw_json": 1}, headers=hdr)
            if not r: continue
            rows = []
            for c in r.json()["data"]["children"]:
                d = c["data"]
                if d.get("stickied") or d.get("over_18"): continue
                if cat == "videos" and not (d.get("is_video") or any(x in d.get("domain", "") for x in VIDEO_DOMAINS)):
                    continue
                ts = d["created_utc"]
                th = d.get("thumbnail", "")
                rows.append(mk(cat, f"Reddit r/{s}", d["id"], d["title"],
                               "https://www.reddit.com" + d["permalink"],
                               thumb=th if th.startswith("http") else None, published=iso(ts),
                               metrics={"score": d["score"], "comments": d["num_comments"]},
                               primary="score", velocity=d["score"] / age_h(ts), unit="pts/h"))
            rows.sort(key=lambda x: -x["velocity"])
            out += rows[:8]
    return out


def youtube():
    key = os.environ.get("YOUTUBE_API_KEY")
    if not key: return None
    out = []
    for geo in GEOS:
        r = http("https://www.googleapis.com/youtube/v3/videos",
                 params={"part": "snippet,statistics", "chart": "mostPopular",
                         "regionCode": geo, "maxResults": 25, "key": key})
        if not r: continue
        for v in r.json().get("items", []):
            sn, st = v["snippet"], v.get("statistics", {})
            ts = ts_of(sn["publishedAt"])
            views = int(st.get("viewCount", 0))
            out.append(mk("videos", f"YouTube {geo}", v["id"], sn["title"],
                          f"https://www.youtube.com/watch?v={v['id']}",
                          thumb=sn["thumbnails"].get("medium", {}).get("url"), published=iso(ts),
                          metrics={"views": views, "likes": int(st.get("likeCount", 0))},
                          primary="views", velocity=views / age_h(ts), unit="views/h"))
    return out


def dailymotion():
    r = http("https://api.dailymotion.com/videos",
             params={"sort": "trending", "limit": 20,
                     "fields": "id,title,url,views_total,created_time,thumbnail_240_url"})
    if not r: return []
    out = []
    for v in r.json().get("list", []):
        ts = v.get("created_time", NOW)
        views = v.get("views_total") or 0
        out.append(mk("videos", "Dailymotion", v["id"], v["title"], v["url"],
                      thumb=v.get("thumbnail_240_url"), published=iso(ts),
                      metrics={"views": views}, primary="views",
                      velocity=views / age_h(ts), unit="views/h"))
    return out


def github():
    since = (datetime.now(timezone.utc) - timedelta(days=7)).strftime("%Y-%m-%d")
    hdr = {"Authorization": f"Bearer {os.environ['GITHUB_TOKEN']}"} if os.environ.get("GITHUB_TOKEN") else {}
    r = http("https://api.github.com/search/repositories", headers=hdr,
             params={"q": f"created:>{since}", "sort": "stars", "order": "desc", "per_page": 20})
    if not r: return []
    out = []
    for p in r.json().get("items", []):
        ts = ts_of(p["created_at"])
        out.append(mk("topics", "GitHub", p["id"], f'{p["full_name"]}: {p.get("description") or ""}'.strip(": "),
                      p["html_url"], thumb=p["owner"]["avatar_url"], published=iso(ts),
                      metrics={"stars": p["stargazers_count"], "forks": p["forks_count"]},
                      primary="stars", velocity=p["stargazers_count"] / age_h(ts), unit="stars/h"))
    return out


def producthunt():
    tok = os.environ.get("PRODUCTHUNT_TOKEN")
    if not tok: return None
    q = "{ posts(order: RANKING, first: 20) { edges { node { id name tagline url votesCount commentsCount createdAt thumbnail { url } } } } }"
    r = http("https://api.producthunt.com/v2/api/graphql", method="post",
             headers={"Authorization": f"Bearer {tok}"}, json={"query": q})
    if not r: return []
    out = []
    for e in r.json()["data"]["posts"]["edges"]:
        n = e["node"]
        ts = ts_of(n["createdAt"])
        out.append(mk("products", "Product Hunt", n["id"], f'{n["name"]}: {n["tagline"]}', n["url"],
                      thumb=(n.get("thumbnail") or {}).get("url"), published=iso(ts),
                      metrics={"votes": n["votesCount"], "comments": n["commentsCount"]},
                      primary="votes", velocity=n["votesCount"] / age_h(ts), unit="votes/h"))
    return out


SOURCES = [("hackernews", hackernews), ("wikipedia", wikipedia), ("google_trends", google_trends),
           ("google_news", google_news), ("reddit", reddit), ("youtube", youtube),
           ("dailymotion", dailymotion), ("github", github), ("producthunt", producthunt)]


def main():
    prev = {}
    try:
        with open(OUT) as f:
            for it in json.load(f)["items"]:
                v = it["metrics"].get(it["primary"]) if it.get("primary") else None
                prev[it["id"]] = (v, it.get("history", []))
    except Exception:
        pass

    items, status = {}, {}
    for name, fn in SOURCES:
        print(f"-> {name}")
        try:
            got = fn()
        except Exception as e:
            status[name] = f"error: {e}"
            continue
        if got is None:
            status[name] = "skipped (no API key)"
            continue
        status[name] = f"{len(got)} items" if got else "no data (blocked or failed)"
        for it in got:
            items[it["id"]] = it

    groups = {}
    for it in items.values():
        groups.setdefault((it["source"], it["category"]), []).append(it)
        pv, hist = prev.get(it["id"], (None, []))
        cur = it["metrics"].get(it["primary"]) if it["primary"] else None
        it["delta_pct"] = round((cur - pv) / pv * 100, 1) if (pv and cur is not None) else None
        it["is_new"] = bool(prev) and it["id"] not in prev
        it["history"] = (hist + [cur])[-12:] if cur is not None else []
    for rows in groups.values():  # heat = percentile within its own source
        rows.sort(key=lambda x: -(x["velocity"] if x["velocity"] is not None else 0))
        for i, it in enumerate(rows):
            it["heat"] = round(100 * (1 - i / len(rows)))

    feed = {"generated_at": iso(NOW), "sources": status, "items": list(items.values())}
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w") as f:
        json.dump(feed, f, ensure_ascii=False, separators=(",", ":"))
    print(f"wrote {len(items)} items -> {OUT}")
    print(json.dumps(status, indent=2))


if __name__ == "__main__":
    main()
