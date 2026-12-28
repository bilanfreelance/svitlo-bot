// Графік відключень Волиньобленерго -> Telegram і застосунок «Світло».
// POST з заголовком x-cron-key (pg_cron кожні 5 хв) - перевірити графік.
// GET - віддати останній графік (schedule.json) для застосунку.
import { createClient } from "npm:@supabase/supabase-js@2";
import UPNG from "npm:upng-js@2.1.0";

const API = "https://api-voe-poweron.inneti.net";
const KEYS = { today: "pw_gpv_image_today", tomorrow: "pw_gpv_image_tomorrow" } as const;
const ORDER = ["1.1", "1.2", "2.1", "2.2", "3.1", "3.2", "4.1", "4.2", "5.1", "5.2", "6.1", "6.2"];
const DIGEST_HOURS = [7];
const QUIET = [23, 7];
const WEEKDAYS = ["нд", "пн", "вт", "ср", "чт", "пт", "сб"];
const TZ = "Europe/Kyiv";

const db = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
const CORS = { "Access-Control-Allow-Origin": "*", "Content-Type": "application/json; charset=utf-8" };

type Spans = [number, number][];
type Parsed = Record<string, boolean[]>;

// ---------- час за Києвом ----------
function kyiv(d = new Date()) {
  const p = Object.fromEntries(new Intl.DateTimeFormat("en-CA", {
    timeZone: TZ, year: "numeric", month: "2-digit", day: "2-digit",
    hour: "2-digit", minute: "2-digit", hourCycle: "h23", weekday: "short",
  }).formatToParts(d).map((x) => [x.type, x.value]));
  const date = `${p.year}-${p.month}-${p.day}`;
  return { date, hour: +p.hour, minute: +p.minute, hm: `${p.hour}:${p.minute}` };
}
function addDays(date: string, n: number) {
  const d = new Date(date + "T12:00:00Z");
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 10);
}
function label(title: string, date: string) {
  const d = new Date(date + "T12:00:00Z");
  return `${title}, ${WEEKDAYS[d.getUTCDay()]} ${date.slice(8, 10)}.${date.slice(5, 7)}`;
}

// ---------- розбір картинки ----------
const isDark = (r: number, _g: number, b: number) => b > 110 && r < 130 && b - r > 40;
const isLight = (r: number, _g: number, b: number) => 160 < r && r < 200 && b > 195 && 15 < b - r && b - r < 50;

function runs(flags: boolean[], minLen: number): [number, number][] {
  const out: [number, number][] = [];
  let start = -1;
  for (let i = 0; i <= flags.length; i++) {
    const f = i < flags.length && flags[i];
    if (f && start < 0) start = i;
    else if (!f && start >= 0) {
      if (i - start >= minLen) out.push([start, i - 1]);
      start = -1;
    }
  }
  return out;
}

function parseImage(png: ArrayBuffer): Parsed {
  const img = UPNG.decode(png);
  const w = img.width, h = img.height;
  const rgba = new Uint8Array(UPNG.toRGBA8(img)[0]);
  const px = (x: number, y: number) => { const i = (y * w + x) * 4; return [rgba[i], rgba[i + 1], rgba[i + 2]]; };
  const cell = (x: number, y: number) => { const [r, g, b] = px(x, y); return isDark(r, g, b) || isLight(r, g, b); };
  const dark = (x: number, y: number) => { const [r, g, b] = px(x, y); return isDark(r, g, b); };

  let cols: [number, number][] | null = null;
  for (let y = Math.floor(h / 8); y < (h * 3) / 4; y += 2) {
    const segs = runs(Array.from({ length: w }, (_, x) => cell(x, y)), Math.max(6, Math.floor(w / 200)));
    if (segs.length === 26) { cols = segs; break; }
  }
  if (!cols) throw new Error("не знайшов 24 колонки часу");
  const timeCols = cols.slice(2);
  const mx = Math.floor((timeCols[0][0] + timeCols[0][1]) / 2);
  const rows = runs(Array.from({ length: h }, (_, y) => cell(mx, y)), 4);
  const lens = rows.map(([a, b]) => b - a).sort((a, b) => a - b);
  const med = lens[Math.floor(lens.length / 2)];
  const chains: [number, number][][] = [];
  let cur: [number, number][] = [];
  for (const [a, b] of rows) {
    const ok = 0.6 * med <= b - a && b - a <= 1.6 * med;
    if (ok && cur.length && a - cur[cur.length - 1][1] <= Math.max(4, Math.floor(med / 3))) cur.push([a, b]);
    else {
      if (cur.length >= 12) chains.push(cur);
      cur = ok ? [[a, b]] : [];
    }
  }
  if (cur.length >= 12) chains.push(cur);
  const tables = chains.map((c) => c.slice(-12));
  if (tables.length !== 2) throw new Error(`очікував 2 таблиці, знайшов ${tables.length}`);
  const res: Parsed = {};
  ORDER.forEach((q, qi) => {
    const slots: boolean[] = [];
    for (const t of tables) {
      const cy = Math.floor((t[qi][0] + t[qi][1]) / 2);
      for (const [x0, x1] of timeCols) slots.push(dark(Math.floor((x0 + x1) / 2), cy));
    }
    res[q] = slots;
  });
  return res;
}

function spans(slots: boolean[]): Spans {
  const out: Spans = [];
  let s = -1;
  for (let i = 0; i <= slots.length; i++) {
    const off = i < slots.length && slots[i];
    if (off && s < 0) s = i;
    else if (!off && s >= 0) { out.push([s, i]); s = -1; }
  }
  return out;
}
const hm = (s: number) => `${String(Math.floor(s / 2)).padStart(2, "0")}:${s % 2 ? "30" : "00"}`;
const hours = (n: number) => (n % 2 ? `${Math.floor(n / 2)},5` : `${n / 2}`) + " год";
const intervals = (sp: Spans) => sp.map(([a, b]) => `${hm(a)}–${hm(b)}`);

// ---------- джерело ----------
async function fetchDay(which: keyof typeof KEYS): Promise<Parsed | null> {
  const headers = { "User-Agent": "Mozilla/5.0 (svitlo-bot)", Referer: "https://voe-poweron.inneti.net/",
    Accept: "application/ld+json, application/json, */*" };
  const r = await fetch(`${API}/api/options?option_key=${KEYS[which]}`, { headers });
  if (!r.ok) throw new Error(`API ${r.status}`);
  const j = await r.json();
  const m = (j["hydra:member"] || [])[0];
  if (!m || !m.value) return null;
  const url = String(m.value).startsWith("http") ? m.value : API + m.value;
  const img = await fetch(url, { headers });
  if (!img.ok) throw new Error(`картинка ${img.status}`);
  return parseImage(await img.arrayBuffer());
}

// ---------- повідомлення ----------
function dayBlock(title: string, date: string, sp: Spans | null, cur: number | null) {
  const head = `📅 <b>${label(title, date)}</b>`;
  if (sp === null) return head + "\n⏳ Графіка ще немає";
  if (!sp.length) return head + "\n🟢 Відключень немає";
  const lines = [head];
  for (const [a, b] of sp) {
    const t = `${hm(a)} – ${hm(b)}   <i>(${hours(b - a)})</i>`;
    if (cur !== null && b <= cur) lines.push(`✔️ <s>${hm(a)} – ${hm(b)}</s>`);
    else if (cur !== null && a <= cur && cur < b) lines.push(`🔴 <b>${t}</b>  ← зараз`);
    else lines.push(`🔴 ${t}`);
  }
  lines.push(`Без світла: ${hours(sp.reduce((s, [a, b]) => s + b - a, 0))}`);
  return lines.join("\n");
}
function nowLine(sp: Spans | null, cur: number) {
  if (sp === null) return null;
  for (const [a, b] of sp) if (a <= cur && cur < b) return `⚫️ <b>Зараз світла немає</b>, увімкнуть о ${hm(b)}`;
  const nxt = sp.find(([a]) => a > cur);
  return nxt ? `💡 <b>Зараз світло є</b>, наступне відключення о ${hm(nxt[0])}`
             : "💡 <b>Зараз світло є</b>, сьогодні відключень більше немає";
}

async function send(text: string, silent: boolean, chat: string) {
  const token = Deno.env.get("BOT_TOKEN");
  if (!token || !chat) { console.log("BOT_TOKEN або CHAT_ID не задані"); return false; }
  const r = await fetch(`https://api.telegram.org/bot${token}/sendMessage`, {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ chat_id: chat, text, parse_mode: "HTML", disable_web_page_preview: true,
      disable_notification: silent }),
  });
  if (!r.ok) throw new Error(`Telegram ${r.status}: ${await r.text()}`);
  return true;
}

// ---------- перевірка ----------
async function check(force: boolean) {
  const { data: cfg } = await db.from("svitlo_config").select("*").eq("id", 1).single();
  const queue: string = cfg?.queue || "1.2";
  const { data: st } = await db.from("svitlo_state").select("data").eq("id", 1).single();
  const old = (st?.data || {}) as Record<string, any>;

  const k = kyiv();
  const dates = { today: k.date, tomorrow: addDays(k.date, 1) };
  const got: Record<string, Parsed | null> = {};
  for (const w of ["today", "tomorrow"] as const) {
    try { got[w] = await fetchDay(w); } catch (e) { console.log(w, String(e)); got[w] = null; }
  }
  const fp: Record<string, string[] | null> = {};
  for (const w of ["today", "tomorrow"] as const) {
    fp[dates[w]] = got[w] ? intervals(spans(got[w]![queue])) : null;
  }

  // файл для застосунку
  const days = (["today", "tomorrow"] as const).map((w) => {
    const p = got[w];
    const d: Record<string, unknown> = { date: dates[w], available: !!p };
    if (p) d.queues = Object.fromEntries(ORDER.map((q) => [q, spans(p[q])]));
    return d;
  });
  const prevSchedule = old.schedule || {};
  const schedule = JSON.stringify(prevSchedule.days) === JSON.stringify(days)
    ? prevSchedule
    : { version: 1, updated_at: new Date().toISOString(), days };

  const oldFp = (old.queue === queue ? old.fingerprint : null) || {};
  let reason: string | null = null;
  if (Object.keys(oldFp).length) {
    for (const [d, v] of Object.entries(fp)) {
      if (d in oldFp && JSON.stringify(oldFp[d]) !== JSON.stringify(v) && v !== null) {
        if (oldFp[d] === null) reason = reason || "appeared"; else { reason = "change"; break; }
      }
    }
  }
  let digest: string | null = null;
  for (const hh of [...DIGEST_HOURS].reverse()) {
    if (k.hour >= hh) {
      const key = `${k.date} ${String(hh).padStart(2, "0")}`;
      if (key !== old.last_digest && k.hour < hh + 3) digest = key;
      break;
    }
  }
  if (!reason && digest) reason = "digest";
  if (!reason && (force || !Object.keys(oldFp).length)) reason = force ? "test" : "first";

  const next = { ...old, schedule, checked_at: new Date().toISOString() };
  let sent = false;
  if (reason) {
    const cur = k.hour * 2 + Math.floor(k.minute / 30);
    const tSp = got.today ? spans(got.today[queue]) : null;
    const mSp = got.tomorrow ? spans(got.tomorrow[queue]) : null;
    const parts: string[] = [];
    if (reason === "change") parts.push("🔔 <b>Графік змінився!</b>");
    if (reason === "appeared") parts.push("📅 <b>З'явився графік на завтра</b>");
    parts.push(`⚡️ <b>Черга ${queue}</b> · Волиньобленерго`);
    const nl = nowLine(tSp, cur);
    if (nl) parts.push(nl);
    parts.push(dayBlock("Сьогодні", dates.today, tSp, cur));
    parts.push(dayBlock("Завтра", dates.tomorrow, mSp, null));
    parts.push(`<i>Оновлено о ${k.hm}</i>`);
    const silent = k.hour >= QUIET[0] || k.hour < QUIET[1];
    sent = await send(parts.join("\n\n"), silent, cfg?.chat_id || "");
    if (sent) {
      next.queue = queue;
      next.fingerprint = fp;
      next.last_digest = digest || old.last_digest;
      next.sent_at = new Date().toISOString();
    }
  }
  await db.from("svitlo_state").upsert({ id: 1, data: next });
  return { reason, sent, fp };
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response(null, { headers: CORS });
  if (req.method === "GET") {
    const { data } = await db.from("svitlo_state").select("data").eq("id", 1).single();
    const s = data?.data?.schedule;
    if (!s) return new Response(JSON.stringify({ error: "ще немає даних" }), { status: 503, headers: CORS });
    return new Response(JSON.stringify({ ...s, checked_at: data.data.checked_at }), {
      headers: { ...CORS, "Cache-Control": "no-store" },
    });
  }
  const { data: cfg } = await db.from("svitlo_config").select("cron_key").eq("id", 1).single();
  if (!cfg?.cron_key || req.headers.get("x-cron-key") !== cfg.cron_key) {
    return new Response(JSON.stringify({ error: "forbidden" }), { status: 403, headers: CORS });
  }
  const force = new URL(req.url).searchParams.get("force") === "1";
  try {
    const r = await check(force);
    return new Response(JSON.stringify(r), { headers: CORS });
  } catch (e) {
    console.error(e);
    return new Response(JSON.stringify({ error: String(e) }), { status: 500, headers: CORS });
  }
});
