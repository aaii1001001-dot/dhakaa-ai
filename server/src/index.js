import { DurableObject } from "cloudflare:workers";

const MAX_BODY = 6_000_000; // bytes, mostly images
const MAX_TEXT = 200_000; // characters of text and tool definitions
const MAX_OUTPUT = 8192; // tokens
const CHARS_PER_UNIT = 20_000;

/** Counts today's requests. One instance serves everyone, so a check and its increment can't race. */
export class Quota extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec("CREATE TABLE IF NOT EXISTS used (day TEXT, who TEXT, n INTEGER, PRIMARY KEY (day, who))");
  }

  /** Charges `units` to every [who, limit] pair, or to none: returns the first `who` that is over its limit. */
  take(day, units, limits) {
    this.sql.exec("DELETE FROM used WHERE day <> ?", day);
    for (const [who, limit] of limits) {
      const row = this.sql.exec("SELECT n FROM used WHERE day = ? AND who = ?", day, who).toArray()[0];
      if ((row?.n ?? 0) + units > limit) return who;
    }
    for (const [who] of limits) {
      this.sql.exec("INSERT INTO used VALUES (?, ?, ?) ON CONFLICT (day, who) DO UPDATE SET n = n + excluded.n", day, who, units);
    }
    return null;
  }

  refund(day, units, limits) {
    for (const [who] of limits) this.sql.exec("UPDATE used SET n = MAX(0, n - ?) WHERE day = ? AND who = ?", units, day, who);
  }
}

const json = (body, status = 200) => Response.json(body, { status, headers: { "cache-control": "no-store" } });
const fail = (status, message) => json({ error: { message } }, status);
const number = (v, fallback) => (Number.isFinite(Number(v)) && v !== "" && v != null ? Number(v) : fallback);

/** An IPv6 subscriber owns a whole /64, so only that part identifies them. */
function network(ip) {
  if (!ip.includes(":")) return ip;
  const [head, tail = ""] = ip.split("::");
  const a = head ? head.split(":") : [];
  const b = tail ? tail.split(":") : [];
  const full = ip.includes("::") ? [...a, ...Array(Math.max(0, 8 - a.length - b.length)).fill("0"), ...b] : a;
  return full.slice(0, 4).join(":");
}

/** Addresses are stored only as a hash that changes every day. */
async function hash(text) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(d).slice(0, 12)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function textLength(messages, tools) {
  let n = tools ? JSON.stringify(tools).length : 0;
  for (const m of messages) {
    if (typeof m.content === "string") n += m.content.length;
    else if (Array.isArray(m.content)) for (const p of m.content) n += p?.text?.length ?? 0;
    if (m.tool_calls) n += JSON.stringify(m.tool_calls).length;
  }
  return n;
}

function clean(messages, prompt) {
  const out = messages.map((m) => {
    const o = { role: m.role, content: m.content ?? "" };
    if (m.tool_calls) o.tool_calls = m.tool_calls.map((c) => ({ id: c.id, type: "function", function: c.function }));
    if (m.tool_call_id) o.tool_call_id = m.tool_call_id;
    return o;
  });
  if (!prompt) return out;
  // Some chat templates accept a single system message only.
  if (out[0]?.role === "system" && typeof out[0].content === "string") out[0].content = `${prompt}\n\n${out[0].content}`;
  else out.unshift({ role: "system", content: prompt });
  return out;
}

/** Rewrites Workers AI events: hides the raw model id and converts the older `{response}` shape. */
function normalise(name) {
  const decoder = new TextDecoder();
  const encoder = new TextEncoder();
  let buffer = "";
  const convert = (line) => {
    if (!line.startsWith("data:")) return line;
    const data = line.slice(5).trim();
    if (data === "[DONE]") return line;
    let o;
    try { o = JSON.parse(data); } catch { return line; }
    if (!o.choices && !o.error) {
      if (typeof o.response !== "string" && !o.tool_calls?.length) return "";
      const delta = { content: o.response || "" };
      if (o.tool_calls?.length) {
        delta.tool_calls = o.tool_calls.map((c, index) => ({
          index, id: c.id ?? `call_${crypto.randomUUID()}`, type: "function",
          function: c.function ?? { name: c.name, arguments: typeof c.arguments === "string" ? c.arguments : JSON.stringify(c.arguments ?? {}) },
        }));
      }
      o = { object: "chat.completion.chunk", choices: [{ index: 0, delta, finish_reason: null }] };
    }
    if (!o.error) o.model = name;
    return `data: ${JSON.stringify(o)}`;
  };
  return new TransformStream({
    transform(chunk, c) {
      buffer += decoder.decode(chunk, { stream: true });
      const lines = buffer.split("\n");
      buffer = lines.pop();
      if (lines.length) c.enqueue(encoder.encode(lines.map(convert).join("\n") + "\n"));
    },
    flush(c) {
      buffer += decoder.decode();
      if (buffer) c.enqueue(encoder.encode(convert(buffer) + "\n\n"));
    },
  });
}

function explain(error) {
  const m = String(error?.message ?? error);
  if (/3036|4006|daily free allocation/.test(m)) return [429, "انتهت حصة ASTRY المجانية لهذا اليوم. تتجدد الساعة 3 فجراً بتوقيت السعودية، أو أضف مفتاحك الخاص من الإعدادات."];
  if (/3040|capacity/i.test(m)) return [503, "النموذج عليه ضغط الآن. أعد المحاولة بعد قليل."];
  if (/5035|Paid plan/i.test(m)) return [502, "النموذج المختار في السيرفر يحتاج خطة Cloudflare المدفوعة. غيّر قيمة MODEL."];
  if (/5007|3042|5028|deprecated|No such model/i.test(m)) return [502, "النموذج المختار في السيرفر غير متاح. غيّر قيمة MODEL."];
  if (/3006|too large|context/i.test(m)) return [413, "المحادثة أكبر من حد النموذج. ابدأ محادثة جديدة."];
  return [502, "تعذّر تشغيل النموذج الآن. أعد المحاولة."];
}

async function chat(request, env) {
  if (Number(request.headers.get("content-length") ?? 0) > MAX_BODY) return fail(413, "الطلب كبير جداً. أرسل صوراً أقل.");
  const raw = await request.text();
  if (raw.length > MAX_BODY) return fail(413, "الطلب كبير جداً. أرسل صوراً أقل.");
  let body;
  try { body = JSON.parse(raw); } catch { return fail(400, "صيغة الطلب غير صحيحة."); }
  const roles = ["system", "user", "assistant", "tool"];
  if (!Array.isArray(body?.messages) || !body.messages.length || !body.messages.every((m) => roles.includes(m?.role) && (m.tool_calls == null || Array.isArray(m.tool_calls)))) return fail(400, "صيغة الطلب غير صحيحة.");
  const tools = Array.isArray(body.tools) && body.tools.length ? body.tools : null;
  const messages = clean(body.messages, env.SYSTEM_PROMPT);
  const size = textLength(messages, tools);
  if (size > MAX_TEXT) return fail(413, "المحادثة أكبر من حد النموذج. ابدأ محادثة جديدة.");

  const day = new Date().toISOString().slice(0, 10);
  const units = 1 + Math.floor(size / CHARS_PER_UNIT);
  const ip = await hash(`${day} ${network(request.headers.get("cf-connecting-ip") ?? "")}`);
  const limits = [["all", number(env.TOTAL_DAILY, 400)], [`ip:${ip}`, number(env.IP_DAILY, 200)]];
  // The device id can be forged, which is why the network and overall limits exist as well.
  const device = request.headers.get("x-astry-device") ?? "";
  if (/^[\w-]{8,64}$/.test(device)) limits.push([`dev:${await hash(device)}`, number(env.DEVICE_DAILY, 100)]);
  const quota = env.QUOTA.get(env.QUOTA.idFromName("all"));
  const over = await quota.take(day, units, limits);
  if (over) {
    const who = over === "all" ? "انتهت حصة ASTRY المجانية لهذا اليوم." : "وصلت حدك اليومي المجاني من ASTRY.";
    return fail(429, `${who} تتجدد الساعة 3 فجراً بتوقيت السعودية، أو أضف مفتاحك الخاص من الإعدادات.`);
  }

  const think = Boolean(body.reasoning_effort);
  const input = { messages, stream: true, max_completion_tokens: MAX_OUTPUT };
  if (tools) input.tools = tools;
  if (/gemma|glm|qwen3/i.test(env.MODEL)) input.chat_template_kwargs = { enable_thinking: think };
  else if (think) input.reasoning_effort = body.reasoning_effort;
  try {
    const stream = await env.AI.run(env.MODEL, input);
    return new Response(stream.pipeThrough(normalise(env.MODEL_NAME)), { headers: { "content-type": "text/event-stream; charset=utf-8", "cache-control": "no-store" } });
  } catch (e) {
    await quota.refund(day, units, limits);
    console.error("model error:", String(e?.message ?? e).slice(0, 300));
    return fail(...explain(e));
  }
}

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname.replace(/\/+$/, "");
    if (request.method === "GET" && path === "") return json({ ok: true, model: env.MODEL_NAME });
    if (request.method === "GET" && path === "/v1/models") return json({ object: "list", data: [{ id: env.MODEL_NAME, object: "model", owned_by: "astry" }] });
    if (request.method === "POST" && path === "/v1/chat/completions") return chat(request, env);
    return fail(404, "غير موجود.");
  },
};
