#!/usr/bin/env python3
"""TrendWatch collector.

Pulls trending items from public sources and writes:
  docs/feed.json              the latest snapshot (what the Feed screen shows)
  docs/daily/YYYY-MM-DD.json  everything collected during that day (merged across runs)
  docs/daily/YYYY-MM-DD.md    the same day as a readable Markdown file (good for people and AI)
  docs/daily/latest.json/.md  copies of today's files under a fixed name
  docs/daily/index.json       list of available days
Every item has a link (`url`) to the original page.
"""
import hashlib, json, os, re, sys, time
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from urllib.parse import quote
import requests

try:
    from zoneinfo import ZoneInfo
except ImportError:  # pragma: no cover
    ZoneInfo = None

ROOT = os.path.dirname(os.path.abspath(__file__))
DOCS = os.path.join(ROOT, "..", "docs")
OUT = os.path.join(DOCS, "feed.json")
DAILY = os.path.join(DOCS, "daily")
UA = "TrendWatch/1.1 (personal trend dashboard)"
NOW = time.time()
GEOS = [g.strip() for g in os.environ.get("GEOS", "US,PH").split(",") if g.strip()]
TZ_NAME = os.environ.get("TZ_NAME", "Asia/Manila")     # the "day" of the daily digest follows this time zone
KEEP_DAYS = int(os.environ.get("KEEP_DAYS", "14"))      # how many daily digests are kept in the repo
try:
    TZ = ZoneInfo(TZ_NAME)
except Exception:
    TZ, TZ_NAME = timezone.utc, "UTC"

LABELS = {
    "stories": "News stories",
    "products": "Products & shopping",
    "videos": "Videos",
    "topics": "Trending topics",
    "science": "Science & space",
    "business": "Business & companies",
    "safety": "Recalls & safety",
}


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


def clean(s, n=240):
    s = re.sub(r"<[^>]+>", " ", s or "")
    s = re.sub(r"\s+", " ", s).strip()
    return s[:n].rstrip() + ("…" if len(s) > n else "")


def mk(category, source, nid, title, url, thumb=None, published=None,
       metrics=None, primary=None, velocity=None, unit=None, summary=None):
    return {"id": f"{source}:{nid}", "category": category, "source": source,
            "title": title, "url": url, "thumb": thumb, "published": published,
            "metrics": metrics or {}, "primary": primary,
            "velocity": round(velocity, 2) if velocity is not None else None,
            "velocity_unit": unit, "summary": summary or None}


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
                      primary="points", velocity=pts / age_h(ts), unit="pts/h",
                      summary=f"Discussion: https://news.ycombinator.com/item?id={h['objectID']}"))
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


GDELT_COUNTRY = {"US": "US", "PH": "RP"}   # GDELT uses FIPS country codes (Philippines = RP)
GDELT_QUERY = os.environ.get("GDELT_QUERY") or "(breaking OR announced OR viral OR footage OR video)"


def gdelt():
    """GDELT DOC 2.0: news articles from the last 12 hours that match GDELT_QUERY, ranked by relevance and reach."""
    jobs = [("GDELT World", "")] + [(f"GDELT {g}", f" sourcecountry:{GDELT_COUNTRY[g]}")
                                    for g in GEOS if g in GDELT_COUNTRY]
    out, seen = [], set()
    for label, extra in jobs:
        time.sleep(6)      # GDELT asks for at most one request per 5 seconds
        r = http("https://api.gdeltproject.org/api/v2/doc/doc",
                 params={"query": f"{GDELT_QUERY} sourcelang:english{extra}", "mode": "artlist",
                         "format": "json", "maxrecords": 30, "timespan": "12h", "sort": "hybridrel"})
        if not r: continue
        try:
            arts = r.json().get("articles", [])
        except ValueError:
            continue
        for a in arts:
            url = a.get("url")
            if not url or url in seen: continue
            seen.add(url)
            try:
                ts = datetime.strptime(a.get("seendate", ""), "%Y%m%dT%H%M%SZ").replace(tzinfo=timezone.utc).timestamp()
            except ValueError:
                ts = NOW
            out.append(mk("stories", label, hashlib.md5(url.encode()).hexdigest()[:16],
                          a.get("title", "").strip(), url, thumb=a.get("socialimage") or None,
                          published=iso(ts),
                          summary=f"{a.get('domain', '')} ({a.get('sourcecountry', '')})".strip()))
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
                          primary="views", velocity=views / age_h(ts), unit="views/h",
                          summary=sn.get("channelTitle")))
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


def nasa_apod():
    """NASA Astronomy Picture of the Day (last 5 days). Uses the NASA_API_KEY secret, or NASA's shared DEMO_KEY."""
    key = os.environ.get("NASA_API_KEY") or "DEMO_KEY"
    today = datetime.now(timezone.utc).date()
    r = http("https://api.nasa.gov/planetary/apod",
             params={"api_key": key, "start_date": (today - timedelta(days=4)).isoformat(),
                     "end_date": today.isoformat()})
    if not r: return []
    data = r.json()
    out = []
    for a in (data if isinstance(data, list) else [data]):
        d = a.get("date", "")
        if len(d) != 10: continue
        page = f"https://apod.nasa.gov/apod/ap{d[2:4]}{d[5:7]}{d[8:10]}.html"
        thumb = a.get("url") if a.get("media_type") == "image" else a.get("thumbnail_url")
        out.append(mk("science", "NASA APOD", d, a.get("title", ""), page, thumb=thumb,
                      published=iso(ts_of(d + "T00:00:00Z")), summary=clean(a.get("explanation"))))
    out.sort(key=lambda x: x["published"], reverse=True)
    return out


def nasa_eonet():
    """NASA EONET: natural events that are happening now (storms, wildfires, volcanoes...)."""
    r = http("https://eonet.gsfc.nasa.gov/api/v3/events", params={"status": "open", "limit": 25})
    if not r: return []
    out = []
    for e in r.json().get("events", []):
        geo = e.get("geometry") or [{}]
        when = geo[-1].get("date")
        srcs = e.get("sources") or []
        url = (srcs[0].get("url") if srcs else None) or e.get("link")
        if not url: continue
        cats = ", ".join(c.get("title", "") for c in e.get("categories", []))
        out.append(mk("science", "NASA EONET", e["id"], e.get("title", ""), url, published=when,
                      summary=f"Natural event in progress: {cats}" if cats else "Natural event in progress"))
    out.sort(key=lambda x: x["published"] or "", reverse=True)
    return out


def nasa_news():
    """NASA news articles (RSS)."""
    r = http("https://www.nasa.gov/feed/")
    if not r: return []
    root = ET.fromstring(r.content)
    out = []
    for it in list(root.iter("item"))[:15]:
        link = it.findtext("link", "")
        if not link: continue
        pub = it.findtext("pubDate")
        ts = parsedate_to_datetime(pub).timestamp() if pub else NOW
        out.append(mk("science", "NASA News", hashlib.md5(link.encode()).hexdigest()[:16],
                      it.findtext("title", ""), link, published=iso(ts),
                      summary=clean(it.findtext("description"))))
    return out


def openalex():
    """OpenAlex: research topics whose number of new papers grew the most versus the week before (emerging subjects)."""
    today = datetime.now(timezone.utc).date()

    def counts(a, b):
        r = http("https://api.openalex.org/works",
                 params={"filter": f"from_publication_date:{a},to_publication_date:{b}",
                         "group_by": "primary_topic.id", "per_page": 200,
                         "mailto": os.environ.get("OPENALEX_EMAIL") or None})
        if not r: return None
        return {g["key"]: (g.get("key_display_name", ""), g["count"]) for g in r.json().get("group_by", [])}

    # Papers are added to OpenAlex with a delay, so the two windows end a couple of days ago.
    cur = counts((today - timedelta(days=8)).isoformat(), (today - timedelta(days=2)).isoformat())
    prev = counts((today - timedelta(days=15)).isoformat(), (today - timedelta(days=9)).isoformat())
    if not cur or not prev: return []
    out = []
    for key, (name, c) in cur.items():
        p = prev.get(key, ("", 0))[1]
        if c < 40 or p < 20: continue        # ignore tiny topics, where growth is just noise
        tid = key.rsplit("/", 1)[-1]
        growth = (c - p) / p * 100
        out.append(mk("science", "OpenAlex", tid, name, f"https://openalex.org/topics/{tid}",
                      metrics={"papers_this_week": c, "papers_week_before": p},
                      primary="papers_this_week", velocity=growth, unit="% vs prev week",
                      summary="Research topic with fast-growing publication volume"))
    out.sort(key=lambda x: -x["velocity"])
    return out[:20]


SEC_TITLE = re.compile(r"^(?P<form>[\w\-/]+) - (?P<co>.+?) \(\d{6,10}\) \((?P<role>[^)]*)\)")


def sec_entries(content):
    ns = {"a": "http://www.w3.org/2005/Atom"}
    root = ET.fromstring(content)
    out, seen = [], set()
    for e in root.findall("a:entry", ns):
        try:
            title = e.findtext("a:title", "", ns)
            m = SEC_TITLE.match(title)
            link_el = e.find("a:link", ns)
            link = link_el.get("href") if link_el is not None else ""
            if not m or not link: continue
            text = clean(e.findtext("a:summary", "", ns), 600)
            acc = re.search(r"AccNo:\s*([\d-]+)", text)
            key = acc.group(1) if acc else hashlib.md5(link.encode()).hexdigest()[:16]
            if key in seen: continue          # the same filing is listed once per company involved
            seen.add(key)
            items = re.findall(r"Item\s+(\d\.\d\d)", text)
            rest = re.search(r"Size:\s*[\d.,]+\s*\w+\s*(.*)$", text)
            upd = e.findtext("a:updated", "", ns)
            ts = datetime.fromisoformat(upd).timestamp() if upd else NOW
            label = f"{m.group('co')}: {m.group('form')} filing" + (f" (Item {', '.join(items)})" if items else "")
            out.append(mk("business", "SEC EDGAR", key, label, link, published=iso(ts),
                          summary=clean(rest.group(1), 220) if rest and rest.group(1) else None))
        except Exception:
            continue
    return out


def sec_edgar():
    """SEC EDGAR: the newest 8-K filings (companies reporting material events: deals, results, leadership changes...)."""
    contact = os.environ.get("SEC_CONTACT") or "trendwatch-bot@users.noreply.github.com"
    r = http("https://www.sec.gov/cgi-bin/browse-edgar",
             headers={"User-Agent": f"TrendWatch/1.1 {contact}"},
             params={"action": "getcurrent", "type": "8-K", "company": "", "dateb": "", "owner": "include",
                     "start": 0, "count": 40, "output": "atom"})
    if not r: return []
    return sec_entries(r.content)[:30]


def openfda():
    """openFDA enforcement reports: recent food, drug and device recalls. Class I = most serious."""
    today = datetime.now(timezone.utc).date()
    since, until = (today - timedelta(days=14)).strftime("%Y%m%d"), today.strftime("%Y%m%d")
    out = []
    for kind, label in (("food", "Food"), ("drug", "Drugs"), ("device", "Devices")):
        url = (f"https://api.fda.gov/{kind}/enforcement.json?search=report_date:[{since}+TO+{until}]"
               "&sort=report_date:desc&limit=20")
        r = http(url)
        if not r: continue
        for x in r.json().get("results", []):
            try:
                cls = {"Class I": 1, "Class II": 2, "Class III": 3}.get(x.get("classification"), 3)
                rd = x.get("report_date", "")
                pub = iso(ts_of(f"{rd[:4]}-{rd[4:6]}-{rd[6:8]}T00:00:00Z")) if len(rd) == 8 else None
                firm = (x.get("recalling_firm") or "Unknown firm").strip()
                prod = clean(x.get("product_description"), 110)
                reason = clean(x.get("reason_for_recall"), 220)
                out.append(mk("safety", f"openFDA {label}", x.get("recall_number") or x.get("event_id"),
                              f"{firm}: {prod}",
                              f"https://www.accessdata.fda.gov/scripts/ires/index.cfm?Event={x.get('event_id')}",
                              published=pub, metrics={"class": cls},
                              primary=None, velocity=4 - cls, unit="severity (3 = Class I)",
                              summary=f"{x.get('classification', '')}: {reason}".strip(": ")))
            except Exception:
                continue
    return out


SOURCES = [("hackernews", hackernews), ("wikipedia", wikipedia), ("google_trends", google_trends),
           ("google_news", google_news), ("gdelt", gdelt), ("youtube", youtube),
           ("dailymotion", dailymotion), ("github", github), ("nasa_apod", nasa_apod),
           ("nasa_eonet", nasa_eonet), ("nasa_news", nasa_news), ("openalex", openalex),
           ("sec_edgar", sec_edgar), ("openfda", openfda)]


# ---------------------------------------------------------------- daily digest
def local_hm(ts_iso):
    try:
        return datetime.fromisoformat(ts_iso.replace("Z", "+00:00")).astimezone(TZ).strftime("%H:%M")
    except Exception:
        return "?"


def to_markdown(d):
    lines = [f"# TrendWatch daily digest: {d['date']}", "",
             f"Time zone: {d['timezone']}. Collected over {d['runs']} runs; {len(d['items'])} unique items. "
             "Every entry links to its original page. Heat is the best rank (0-100) the item reached "
             "during the day within its own source.", ""]
    by = {}
    for it in d["items"]:
        by.setdefault(it["category"], []).append(it)
    for cat in list(LABELS) + [c for c in by if c not in LABELS]:
        rows = by.get(cat)
        if not rows: continue
        lines += [f"## {LABELS.get(cat, cat)} ({len(rows)})", ""]
        for it in rows:
            t = re.sub(r"\s+", " ", it["title"]).replace("[", "(").replace("]", ")")
            extra = ", ".join(f"{k} {v:g}" for k, v in it["metrics"].items())
            line = f"- [{t}]({it['url']}) | {it['source']} | first seen {local_hm(it['first_seen'])} | heat {it['heat']}"
            if extra: line += f" | {extra}"
            lines.append(line)
            if it.get("summary"): lines.append(f"  {re.sub(chr(10), ' ', it['summary'])}")
        lines.append("")
    return "\n".join(lines)


def write_json(path, obj):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, separators=(",", ":"))


def update_daily(feed_items, status):
    os.makedirs(DAILY, exist_ok=True)
    day = datetime.fromtimestamp(NOW, TZ).strftime("%Y-%m-%d")
    path = os.path.join(DAILY, f"{day}.json")
    old_items, runs = {}, 0
    try:
        with open(path, encoding="utf-8") as f:
            old = json.load(f)
        old_items = {it["id"]: it for it in old["items"]}
        runs = old.get("runs", 0)
    except Exception:
        pass
    merged = dict(old_items)
    for it in feed_items:
        prev = old_items.get(it["id"])
        row = {k: it[k] for k in ("id", "category", "source", "title", "url", "published", "metrics",
                                  "velocity", "velocity_unit", "delta_pct", "is_new", "summary")}
        row["first_seen"] = prev["first_seen"] if prev else iso(NOW)
        row["last_seen"] = iso(NOW)
        row["heat"] = max(it["heat"], prev["heat"]) if prev else it["heat"]     # best rank reached today
        merged[it["id"]] = row
    order = {c: i for i, c in enumerate(LABELS)}
    items = sorted(merged.values(), key=lambda x: (order.get(x["category"], 99), -x["heat"], x["title"]))
    digest = {"date": day, "timezone": TZ_NAME, "generated_at": iso(NOW), "runs": runs + 1,
              "sources": status, "items": items}
    md = to_markdown(digest)
    write_json(path, digest)
    write_json(os.path.join(DAILY, "latest.json"), digest)
    for name in (f"{day}.md", "latest.md"):
        with open(os.path.join(DAILY, name), "w", encoding="utf-8") as f:
            f.write(md)
    days = sorted(f[:-5] for f in os.listdir(DAILY) if re.fullmatch(r"\d{4}-\d{2}-\d{2}\.json", f))
    for old_day in days[:-KEEP_DAYS]:
        for ext in ("json", "md"):
            try: os.remove(os.path.join(DAILY, f"{old_day}.{ext}"))
            except FileNotFoundError: pass
    keep = days[-KEEP_DAYS:]
    write_json(os.path.join(DAILY, "index.json"), {"latest": day, "dates": list(reversed(keep))})
    return digest


# ---------------------------------------------------------------- main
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
            status[name] = f"error: {str(e)[:120]}"
            continue
        if got is None:
            status[name] = "skipped (no API key)"
            continue
        status[name] = f"{len(got)} items" if got else "no data (blocked or failed)"
        for it in got:
            if it.get("url"):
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
    write_json(OUT, feed)
    digest = update_daily(feed["items"], status)
    print(f"wrote {len(items)} items -> {OUT}; day {digest['date']} now has {len(digest['items'])} items "
          f"over {digest['runs']} runs")
    print(json.dumps(status, indent=2))


if __name__ == "__main__":
    main()
