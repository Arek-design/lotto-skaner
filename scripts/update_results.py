#!/usr/bin/env python3
"""Update results.json with the latest Polish lottery draws.

Reads two independent public results sites and saves a draw only when both
sites show exactly the same numbers for the same date. Existing results are
never removed (except draws older than KEEP_DAYS), so a broken or changed
source can never put wrong numbers into the app.

Exit code 1 means something needs a look (a source could not be read, or the
two sources disagree); results.json still contains only confirmed draws.
"""
import html
import json
import re
import sys
import time
import urllib.request
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "results.json"
KEEP_DAYS = 60
UA = "LottoSkanerResultsBot/1.0 (+https://github.com/Arek-design/lotto-skaner)"

GAMES = {
    # key: (main count, main max, extra count, extra max, wynikilotto slug, megalotto slug)
    "lotto": (6, 49, 0, 0, "lotto", "lotto"),
    "plus": (6, 49, 0, 0, "lotto-plus", "lotto-plus"),
    "mini": (5, 42, 0, 0, "mini-lotto", "mini-lotto"),
    "ej": (5, 50, 2, 12, "eurojackpot", "eurojackpot"),
}


def fetch(url: str) -> str:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "pl-PL,pl;q=0.9"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read().decode("utf-8", errors="replace")


def valid(game: str, main: list, extra: list) -> bool:
    n, mx, en, emx = GAMES[game][:4]
    return (
        len(main) == n and len(set(main)) == n and all(1 <= x <= mx for x in main)
        and len(extra) == en and len(set(extra)) == en and all(1 <= x <= emx for x in extra)
    )


def parse_wynikilotto(game: str, page: str) -> dict:
    """Rows like <td>7438</td><td>01.12.2026</td><td>08, 12, <span>37</span>, 41, 44, 48</td>"""
    out = {}
    body = page[page.find("<tbody"):]
    for d, m, y, cell in re.findall(r"<td>\s*\d+\s*</td>\s*<td>\s*(\d{2})\.(\d{2})\.(\d{4})\s*</td>\s*<td>(.*?)</td>", body, re.S):
        text = html.unescape(re.sub(r"<[^>]+>", " ", cell))
        parts = text.split("+")
        main = sorted(int(x) for x in re.findall(r"\d+", parts[0]))
        extra = sorted(int(x) for x in re.findall(r"\d+", parts[1])) if len(parts) > 1 else []
        if valid(game, main, extra):
            out[f"{y}-{m}-{d}"] = (main, extra)
    return out


def parse_megalotto(game: str, page: str) -> dict:
    """<ul><li class="date_in_list">01-12-2026</li><li class="numbers_in_list">8</li>...<li class="tsn_number_in_list"><strong>2</strong></li></ul>"""
    out = {}
    start = page.find("lista_ostatnich_losowan")
    if start < 0:
        return out
    for block in re.findall(r"<ul[^>]*>(.*?)</ul>", page[start:], re.S):
        dm = re.search(r'class="date_in_list"\s*>\s*(\d{2})-(\d{2})-(\d{4})', block)
        if not dm:
            continue
        main = sorted(int(x) for x in re.findall(r'class="numbers_in_list[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*(\d+)', block))
        extra = sorted(int(x) for x in re.findall(r'class="tsn_number_in_list[^"]*"[^>]*>\s*(?:<[^>]+>\s*)*(\d+)', block))
        if valid(game, main, extra):
            d, m, y = dm.groups()
            out[f"{y}-{m}-{d}"] = (main, extra)
    return out


SOURCES = [
    ("wynikilotto.net.pl", lambda slug: f"https://www.wynikilotto.net.pl/{slug}/wyniki/", parse_wynikilotto, 4),
    ("megalotto.pl", lambda slug: f"https://megalotto.pl/wyniki/{slug}", parse_megalotto, 5),
]


def main() -> int:
    problems = []
    try:
        data = json.loads(RESULTS.read_text(encoding="utf-8"))
        existing = data.get("draws", [])
    except (FileNotFoundError, json.JSONDecodeError):
        existing = []
    draws = {(d["game"], d["date"]): d for d in existing if d.get("game") in GAMES}

    cutoff = (date.today() - timedelta(days=KEEP_DAYS)).isoformat()
    added = []

    for game, spec in GAMES.items():
        seen = []
        for name, url_for, parser, slug_index in SOURCES:
            url = url_for(spec[slug_index])
            try:
                parsed = parser(game, fetch(url))
            except Exception as e:  # network or HTTP error
                parsed = {}
                problems.append(f"{game}: could not load {name} ({e})")
            if not parsed:
                problems.append(f"{game}: no draws found on {name} - page layout may have changed ({url})")
            seen.append(parsed)
            time.sleep(1.5)
        if len(seen) < 2 or not seen[0] or not seen[1]:
            continue
        a, b = seen
        for d in sorted(set(a) & set(b)):
            if d < cutoff:
                continue
            if a[d] != b[d]:
                problems.append(f"{game} {d}: sources disagree {a[d]} vs {b[d]} - not saved")
                continue
            key = (game, d)
            main_n, extra_n = a[d]
            new = {"game": game, "date": d, "main": main_n, "extra": extra_n}
            old = draws.get(key)
            if old is not None and (old.get("main") != main_n or old.get("extra", []) != extra_n):
                problems.append(f"{game} {d}: both sources now show {a[d]} but results.json had {old.get('main')} {old.get('extra')} - corrected")
            if old != new:
                draws[key] = new
                added.append(f"{game} {d}")

    kept = [d for d in draws.values() if d["date"] >= cutoff]
    kept.sort(key=lambda d: (d["date"], d["game"]), reverse=True)
    if added or len(kept) != len(existing):
        now = datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")
        RESULTS.write_text(json.dumps({"updated": now, "draws": kept}, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")

    print(("Added/updated: " + ", ".join(added)) if added else "No new draws.")
    for p in problems:
        print("PROBLEM:", p)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
