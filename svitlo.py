"""Графік відключень Волиньобленерго -> Telegram.

Бере картинку ГПВ з API, яким користується сайт voe-poweron.inneti.net,
читає клітинки потрібної черги і шле в Telegram години відключень,
лише коли графік змінився.

Змінні середовища:
  BOT_TOKEN  - токен бота від @BotFather (секрет репозиторію)
  CHAT_ID    - твій chat id (секрет репозиторію)
  QUEUE      - черга і підчерга, за замовчуванням "1.2"
"""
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
    # рядки шукаємо по краю колонки «Підчерга»: там клітинки завжди світлі,
    # тож сусідні темні рядки не зливаються в один
    lx = cols[1][0] + max(2, (cols[1][1] - cols[1][0]) // 6)
    rows = runs([is_cell(px[lx, y]) for y in range(h)], 4)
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


def spans(slots):
    """[(start_slot, end_slot)] для півгодинних клітинок без світла."""
    out, start = [], None
    for i, off in enumerate(slots + [False]):
        if off and start is None:
            start = i
        elif not off and start is not None:
            out.append((start, i))
            start = None
    return out


def hm(slot):
    return f"{slot * 30 // 60:02d}:{slot * 30 % 60:02d}"


def intervals(slots):
    return [f"{hm(a)}–{hm(b)}" for a, b in spans(slots)]


def hours(n_slots):
    v = n_slots / 2
    return (f"{v:.0f}" if v == int(v) else f"{v:.1f}".replace(".", ",")) + " год"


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
    return {"png": get(img_url), "url": img_url, "date": members[0].get("date")}


# ---------- Telegram ----------

def send(text, silent=False):
    token, chat = os.environ.get("BOT_TOKEN"), os.environ.get("CHAT_ID")
    if not token or not chat:
        print("BOT_TOKEN або CHAT_ID не задані, повідомлення не надіслано:\n" + text)
        return False
    body = urllib.parse.urlencode({
        "chat_id": chat, "text": text, "parse_mode": "HTML",
        "disable_web_page_preview": "true",
        "disable_notification": "true" if silent else "false",
    }).encode()
    req = urllib.request.Request(
        f"https://api.telegram.org/bot{token}/sendMessage", data=body)
    with urllib.request.urlopen(req, timeout=30) as r:
        r.read()
    return True


# ---------- повідомлення ----------

DIGEST_HOURS = [7]             # коли надсилати графік щодня (за Києвом)
QUIET = (23, 7)                  # уночі повідомлення приходять без звуку
WEEKDAYS = ["пн", "вт", "ср", "чт", "пт", "сб", "нд"]


def day_block(title, day, slots, now=None):
    head = f"📅 <b>{title}, {WEEKDAYS[day.weekday()]} {day:%d.%m}</b>"
    if slots is None:
        return head + "\n⏳ Графіка ще немає"
    sp = spans(slots)
    if not sp:
        return head + "\n🟢 Відключень немає"
    lines = [head]
    cur = now.hour * 2 + now.minute // 30 if now else None
    for a, b in sp:
        t = f"{hm(a)} – {hm(b)}   <i>({hours(b - a)})</i>"
        if cur is not None and b <= cur:
            lines.append(f"✔️ <s>{hm(a)} – {hm(b)}</s>")
        elif cur is not None and a <= cur < b:
            lines.append(f"🔴 <b>{t}</b>  ← зараз")
        else:
            lines.append(f"🔴 {t}")
    lines.append(f"Без світла: {hours(sum(b - a for a, b in sp))}")
    return "\n".join(lines)


def now_line(slots, now):
    if slots is None:
        return None
    cur = now.hour * 2 + now.minute // 30
    sp = spans(slots)
    for a, b in sp:
        if a <= cur < b:
            return f"⚫️ <b>Зараз світла немає</b>, увімкнуть о {hm(b)}"
    nxt = [a for a, b in sp if a > cur]
    if nxt:
        return f"💡 <b>Зараз світло є</b>, наступне відключення о {hm(nxt[0])}"
    return "💡 <b>Зараз світло є</b>, сьогодні відключень більше немає"


def build(queue, now, today_slots, tomorrow_slots, reason):
    parts = []
    if reason == "change":
        parts.append("🔔 <b>Графік змінився!</b>")
    parts.append(f"⚡️ <b>Черга {queue}</b> · Волиньобленерго")
    nl = now_line(today_slots, now)
    if nl:
        parts.append(nl)
    parts.append(day_block("Сьогодні", now.date(), today_slots, now))
    parts.append(day_block("Завтра", (now + timedelta(days=1)).date(), tomorrow_slots))
    parts.append(f"<i>Оновлено о {now:%H:%M}</i>")
    return "\n\n".join(parts)


def changed(old_fp, new_fp):
    """Зміна = інший графік на ту саму дату або графік з'явився.
    Перехід через північ зміною не вважається."""
    for d, v in new_fp.items():
        if d in old_fp and old_fp[d] != v and v is not None:
            return True
    return False


def due_digest(now, last):
    for h in reversed(DIGEST_HOURS):
        if now.hour >= h:
            key = f"{now:%Y-%m-%d} {h:02d}"
            return key if key != last and now.hour < h + 3 else None
    return None


SCHEDULE_FILE = "schedule.json"


def write_schedule(now, dates, allq):
    """Файл для застосунку: усі черги, відрізки [початок, кінець) у півгодинах."""
    days = []
    for which in ("today", "tomorrow"):
        parsed = allq[which]
        day = {"date": str(dates[which]), "available": parsed is not None}
        if parsed:
            day["queues"] = {q: [list(x) for x in spans(parsed[q])] for q in ORDER}
        days.append(day)
    try:
        with open(SCHEDULE_FILE, encoding="utf-8") as f:
            old = json.load(f)
    except Exception:
        old = {}
    if old.get("days") == days:
        return
    data = {"version": 1, "updated_at": now.isoformat(timespec="minutes"), "days": days}
    with open(SCHEDULE_FILE, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)


def main():
    queue = os.environ.get("QUEUE", "1.2")
    if queue not in ORDER:
        sys.exit(f"Невідома черга {queue}")
    force = os.environ.get("FORCE") == "true"
    now = datetime.now(TZ)
    dates = {"today": now.date(), "tomorrow": (now + timedelta(days=1)).date()}

    got, fp, allq = {}, {}, {}
    for which in ("today", "tomorrow"):
        d = fetch_day(which)
        parsed = None
        if d is not None:
            try:
                parsed = parse_image(d["png"])
            except Exception as e:
                print(f"{which}: не вдалося прочитати картинку: {e}")
        allq[which] = parsed
        slots = parsed[queue] if parsed else None
        got[which] = slots
        fp[str(dates[which])] = intervals(slots) if slots is not None else None
    print(json.dumps(fp, ensure_ascii=False))
    write_schedule(now, dates, allq)

    try:
        with open(STATE_FILE, encoding="utf-8") as f:
            old = json.load(f)
    except Exception:
        old = {}
    if old.get("queue") != queue:
        old = {}
    old_fp = old.get("fingerprint") or {}
    if any(k.startswith("Сьогодні") or k.startswith("Завтра") for k in old_fp):
        old_fp = {}  # старий формат стану

    reason = None
    if old_fp and changed(old_fp, fp):
        reason = "change"
    digest = due_digest(now, old.get("last_digest"))
    if reason is None and digest:
        reason = "digest"
    if reason is None and (force or not old_fp):
        reason = "test" if force else "first"
    if reason is None:
        print("Без змін і не час розсилки, нічого не шлю.")
        return

    text = build(queue, now, got["today"], got["tomorrow"], reason)
    print(text)
    silent = now.hour >= QUIET[0] or now.hour < QUIET[1]
    if not send(text, silent=silent):
        return
    state = {"queue": queue, "fingerprint": fp,
             "last_digest": digest or old.get("last_digest"),
             "sent_at": now.isoformat()}
    with open(STATE_FILE, "w", encoding="utf-8") as f:
        json.dump(state, f, ensure_ascii=False, indent=2)


if __name__ == "__main__":
    if len(sys.argv) > 1:  # тест: python svitlo.py картинка.png
        with open(sys.argv[1], "rb") as f:
            res = parse_image(f.read())
        for q in ORDER:
            print(q, ", ".join(intervals(res[q])) or "без відключень")
    else:
        main()
