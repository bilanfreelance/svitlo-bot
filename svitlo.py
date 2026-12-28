"""Графік відключень Волиньобленерго -> Telegram.

Бере картинку ГПВ з API, яким користується сайт voe-poweron.inneti.net,
читає клітинки потрібної черги і шле в Telegram години відключень,
лише коли графік змінився.

Змінні середовища:
  BOT_TOKEN  - токен бота від @BotFather (секрет репозиторію)
  CHAT_ID    - твій chat id (секрет репозиторію)
  QUEUE      - черга і підчерга, за замовчуванням "1.2"
"""
import hashlib
import io
import json
import os
import sys
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone

from PIL import Image

try:
    from zoneinfo import ZoneInfo
    TZ = ZoneInfo("Europe/Kyiv")
except Exception:
    TZ = timezone(timedelta(hours=2))

API = "https://api-voe-poweron.inneti.net"
KEYS = {"today": "pw_gpv_image_today", "tomorrow": "pw_gpv_image_tomorrow"}
HEADERS = {
    "User-Agent": "Mozilla/5.0 (svitlo-bot)",
    "Accept": "application/ld+json, application/json, */*",
    "Referer": "https://voe-poweron.inneti.net/",
}
ORDER = ["1.1", "1.2", "2.1", "2.2", "3.1", "3.2",
         "4.1", "4.2", "5.1", "5.2", "6.1", "6.2"]
STATE_FILE = "state.json"


def get(url):
    req = urllib.request.Request(url, headers=HEADERS)
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


# ---------- розбір картинки ----------

def is_dark(p):   # "ВІДСУТНЄ ЕЛЕКТРОПОСТАЧАННЯ" ~ (68,110,155)
    r, g, b = p
    return b > 110 and r < 130 and b - r > 40


def is_light(p):  # "НАЯВНЕ ЕЛЕКТРОПОСТАЧАННЯ" ~ (185,200,215)
    r, g, b = p
    return 160 < r < 200 and b > 195 and 15 < b - r < 50


def is_cell(p):
    return is_dark(p) or is_light(p)


def runs(flags, min_len):
    out, start = [], None
    for i, f in enumerate(flags + [False]):
        if f and start is None:
            start = i
        elif not f and start is not None:
            if i - start >= min_len:
                out.append((start, i - 1))
            start = None
    return out


def parse_image(png):
    im = Image.open(io.BytesIO(png)).convert("RGB")
    w, h = im.size
    px = im.load()

    # 1) колонки: рядок, де рівно 26 клітинок (черга, підчерга, 24 півгодини)
    cols = None
    for y in range(h // 8, h * 3 // 4, 2):
        segs = runs([is_cell(px[x, y]) for x in range(w)], max(6, w // 200))
        if len(segs) == 26:
            cols = segs
            break
    if not cols:
        raise RuntimeError("не знайшов 24 колонки часу")
    time_cols = cols[2:]
    cw = time_cols[0][1] - time_cols[0][0]

    # 2) рядки: вертикаль по першій колонці часу
    mx = sum(time_cols[0]) // 2
    rows = runs([is_cell(px[mx, y]) for y in range(h)], 4)
    med = sorted(b - a for a, b in rows)[len(rows) // 2]
    # ланцюжки рядків однакової висоти, що йдуть впритул; у кожній таблиці 12 рядків черг
    chains, cur = [], []
    for a, b in rows:
        ok = 0.6 * med <= b - a <= 1.6 * med
        if ok and cur and a - cur[-1][1] <= max(4, med // 3):
            cur.append((a, b))
        else:
            if len(cur) >= 12:
                chains.append(cur)
            cur = [(a, b)] if ok else []
    if len(cur) >= 12:
        chains.append(cur)
    tables = [c[-12:] for c in chains]
    if len(tables) != 2:
        raise RuntimeError(f"очікував 2 таблиці, знайшов {len(tables)}")

    result = {}
    for qi, q in enumerate(ORDER):
        slots = []
        for t in tables:
            cy = sum(t[qi]) // 2
            for x0, x1 in time_cols:
                slots.append(is_dark(px[(x0 + x1) // 2, cy]))
        result[q] = slots
    return result


def intervals(slots):
    out, start = [], None
    for i, off in enumerate(slots + [False]):
        if off and start is None:
            start = i
        elif not off and start is not None:
            out.append((start, i))
            start = None
    f = lambda s: f"{s * 30 // 60:02d}:{s * 30 % 60:02d}"
    return [f"{f(a)}–{f(b)}" for a, b in out]


# ---------- API ----------

def fetch_day(which):
    url = f"{API}/api/options?" + urllib.parse.urlencode({"option_key": KEYS[which]})
    try:
        data = json.loads(get(url))
    except Exception as e:
        print(f"{which}: API недоступне: {e}")
        return None
    members = data.get("hydra:member") or []
    if not members or not members[0].get("value"):
        print(f"{which}: картинки немає")
        return None
    path = members[0]["value"]
    img_url = path if path.startswith("http") else API + path
    png = get(img_url)
    return {"png": png, "url": img_url, "date": members[0].get("date")}


# ---------- Telegram ----------

def send(text):
    token, chat = os.environ.get("BOT_TOKEN"), os.environ.get("CHAT_ID")
    if not token or not chat:
        print("BOT_TOKEN або CHAT_ID не задані, повідомлення не надіслано:\n" + text)
        return False
    body = urllib.parse.urlencode({"chat_id": chat, "text": text}).encode()
    req = urllib.request.Request(
        f"https://api.telegram.org/bot{token}/sendMessage", data=body)
    with urllib.request.urlopen(req, timeout=30) as r:
        r.read()
    return True


def main():
    queue = os.environ.get("QUEUE", "1.2")
    if queue not in ORDER:
        sys.exit(f"Невідома черга {queue}")
    now = datetime.now(TZ)
    days = {"today": now.date(), "tomorrow": (now + timedelta(days=1)).date()}

    lines = [f"⚡ Черга {queue}"]
    fingerprint = {}
    for which, title in (("today", "Сьогодні"), ("tomorrow", "Завтра")):
        d = fetch_day(which)
        label = f"{title}, {days[which]:%d.%m}"
        if d is None:
            lines.append(f"{label}: графіка ще немає")
            fingerprint[label] = None
            continue
        try:
            slots = parse_image(d["png"])[queue]
        except Exception as e:
            lines.append(f"{label}: не вдалося прочитати графік, глянь на сайті")
            fingerprint[label] = hashlib.sha1(d["png"]).hexdigest()
            print(f"{which}: {e}")
            continue
        iv = intervals(slots)
        lines.append(f"{label}: " + (", ".join(iv) if iv else "без відключень"))
        fingerprint[label] = iv
    lines.append(f"Перевірено о {now:%H:%M}")
    text = "\n".join(lines)
    print(text)

    try:
        with open(STATE_FILE, encoding="utf-8") as f:
            old = json.load(f)
    except Exception:
        old = {}
    if old.get("fingerprint") == fingerprint and old.get("queue") == queue:
        print("Без змін, нічого не шлю.")
        return
    if not send(text):
        return  # стан не зберігаємо, щоб після додавання секретів повідомлення прийшло
    with open(STATE_FILE, "w", encoding="utf-8") as f:
        json.dump({"queue": queue, "fingerprint": fingerprint,
                   "sent_at": now.isoformat()}, f, ensure_ascii=False, indent=2)


if __name__ == "__main__":
    if len(sys.argv) > 1:  # тест: python svitlo.py картинка.png
        with open(sys.argv[1], "rb") as f:
            res = parse_image(f.read())
        for q in ORDER:
            print(q, ", ".join(intervals(res[q])) or "без відключень")
    else:
        main()
