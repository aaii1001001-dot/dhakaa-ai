import { DurableObject } from "cloudflare:workers";
import { fail, hash, json } from "./http.js";
import { Files, readFile, review, saveFile, serveFile, takeUpload, video } from "./files.js";

export { Files };

const MAX_BODY = 6_000_000; // bytes, mostly images
const MAX_TEXT = 200_000; // characters of text and tool definitions
const MAX_OUTPUT = 24_000; // tokens, enough for a whole single-file game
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

function textLength(messages, tools) {
  let n = tools ? JSON.stringify(tools).length : 0;
  for (const m of messages) {
    if (typeof m.content === "string") n += m.content.length;
    else if (Array.isArray(m.content)) for (const p of m.content) n += p?.text?.length ?? 0;
    if (m.tool_calls) n += JSON.stringify(m.tool_calls).length;
  }
  return n;
}

/** One half-written call would make the model refuse every later turn of the conversation, so it is replaced. */
function repair(f) {
  let args = f?.arguments;
  try {
    if (typeof args !== "string") args = JSON.stringify(args ?? {});
    const v = JSON.parse(args);
    if (v === null || typeof v !== "object" || Array.isArray(v)) args = "{}";
  } catch { args = "{}"; }
  return { name: /^[\w-]{1,64}$/.test(f?.name) ? f.name : "unknown", arguments: args };
}

const hasImage = (m) => Array.isArray(m?.content) && m.content.some((p) => p?.type === "image_url");

function clean(messages, prompt, sees) {
  const out = messages.map((m) => {
    const o = { role: m.role, content: m.content ?? "" };
    if (!sees && hasImage(m)) o.content = [...m.content.filter((p) => p?.type === "text").map((p) => p.text), "[Pictures were attached here, but you can't see them.]"].join("\n");
    if (m.tool_calls?.length) o.tool_calls = m.tool_calls.map((c) => ({ id: String(c?.id ?? ""), type: "function", function: repair(c?.function) }));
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

const UNKNOWN = "تعذّر تشغيل النموذج الآن. أعد المحاولة.";

function explain(error) {
  const m = String(error?.message ?? error);
  if (/3036|4006|daily free allocation/.test(m)) return [429, `انتهت حصة ASTRY المجانية لهذا اليوم. ${RENEW}، أو أضف مفتاحك الخاص من الإعدادات.`];
  if (/3040|capacity/i.test(m)) return [503, "النموذج عليه ضغط الآن. أعد المحاولة بعد قليل."];
  if (/5035|Paid plan/i.test(m)) return [502, "النموذج المختار في السيرفر يحتاج خطة Cloudflare المدفوعة. غيّر قيمة MODEL."];
  if (/5007|3042|5028|deprecated|No such model/i.test(m)) return [502, "النموذج المختار في السيرفر غير متاح. غيّر قيمة MODEL."];
  if (/3006|too large|context/i.test(m)) return [413, "المحادثة أكبر من حد النموذج. ابدأ محادثة جديدة."];
  return [502, UNKNOWN];
}

/** The names the app shows, and what runs behind each. `cost` is how fast it uses the daily allowance. */
const models = (env) => [
  { name: env.MODEL_NAME, id: env.MODEL, base: env.MODEL_BASE, cost: 1 },
  ...(env.PRO_NAME && env.PRO_MODEL ? [{ name: env.PRO_NAME, id: env.PRO_MODEL, base: env.PRO_BASE, cost: 3 }] : []),
  // A paid model: it has daily limits of its own, so it can neither drain the free allowance nor run up a large bill.
  ...(env.ULTRA_NAME && env.ULTRA_MODEL ? [{ name: env.ULTRA_NAME, id: env.ULTRA_MODEL, base: env.ULTRA_BASE, cost: 1, paid: true }] : []),
];

/** Daily limits for one kind of work. The device id can be forged, which is why the other two exist as well. */
async function limitsFor(request, kind, total, ip, device) {
  const day = new Date().toISOString().slice(0, 10);
  const out = [[`${kind}all`, total], [`${kind}ip:${await hash(`${day} ${network(request.headers.get("cf-connecting-ip") ?? "")}`)}`, ip]];
  const id = request.headers.get("x-astry-device") ?? "";
  if (/^[\w-]{8,64}$/.test(id)) out.push([`${kind}dev:${await hash(id)}`, device]);
  return { day, out };
}

const RENEW = "تتجدد الساعة 3 فجراً بتوقيت السعودية";

async function chat(request, env) {
  if (Number(request.headers.get("content-length") ?? 0) > MAX_BODY) return fail(413, "الطلب كبير جداً. أرسل صوراً أقل.");
  const raw = await request.text();
  if (raw.length > MAX_BODY) return fail(413, "الطلب كبير جداً. أرسل صوراً أقل.");
  let body;
  try { body = JSON.parse(raw); } catch { return fail(400, "صيغة الطلب غير صحيحة."); }
  const roles = ["system", "user", "assistant", "tool"];
  if (!Array.isArray(body?.messages) || !body.messages.length || !body.messages.every((m) => roles.includes(m?.role) && (m.tool_calls == null || Array.isArray(m.tool_calls)))) return fail(400, "صيغة الطلب غير صحيحة.");
  const tools = Array.isArray(body.tools) && body.tools.length ? body.tools : null;
  const model = models(env).find((m) => m.name === body.model) ?? models(env)[0];
  const sees = !/gpt-oss|glm-4\.7|nemotron/i.test(model.id);
  if (!sees && hasImage(body.messages.findLast((m) => m.role === "user"))) return fail(400, `${model.name} لا يرى الصور ولا الفيديو. اختر ${env.MODEL_NAME} ثم أعد الإرسال.`);
  const prompt = (env.SYSTEM_PROMPT ?? "").replaceAll("{name}", model.name).replaceAll("{base}", model.base ?? "an open model");
  const messages = clean(body.messages, prompt, sees);
  const size = textLength(messages, tools);
  if (size > MAX_TEXT) return fail(413, "المحادثة أكبر من حد النموذج. ابدأ محادثة جديدة.");

  const units = model.cost * (1 + Math.floor(size / CHARS_PER_UNIT));
  const { day, out: limits } = model.paid
    ? await limitsFor(request, "ultra:", number(env.ULTRA_DAILY, 60), number(env.ULTRA_DAILY, 60), number(env.ULTRA_DEVICE_DAILY, 30))
    : await limitsFor(request, "", number(env.TOTAL_DAILY, 400), number(env.IP_DAILY, 200), number(env.DEVICE_DAILY, 100));
  const quota = env.QUOTA.get(env.QUOTA.idFromName("all"));
  const over = await quota.take(day, units, limits);
  if (over && model.paid) return fail(429, `انتهى حد ${model.name} لهذا اليوم. ${RENEW}، أو اختر ${env.MODEL_NAME}.`);
  if (over) {
    const who = over === "all" ? "انتهت حصة ASTRY المجانية لهذا اليوم." : "وصلت حدك اليومي المجاني من ASTRY.";
    return fail(429, `${who} ${RENEW}، أو أضف مفتاحك الخاص من الإعدادات.`);
  }

  const think = Boolean(body.reasoning_effort);
  const input = { messages, stream: true, max_completion_tokens: MAX_OUTPUT };
  if (tools) input.tools = tools;
  if (/glm-5/i.test(model.id)) input.reasoning_effort = think ? "high" : "low"; // it always thinks
  else if (/deepseek-v4/i.test(model.id)) input.reasoning_effort = think ? "high" : "none";
  else if (/gemma|glm|qwen3/i.test(model.id)) input.chat_template_kwargs = { enable_thinking: think };
  else if (think) input.reasoning_effort = body.reasoning_effort;
  // Prepaid credits are spent through an AI Gateway, so a paid model goes through one when it is set.
  const route = model.paid && env.GATEWAY ? { gateway: { id: env.GATEWAY } } : {};
  try {
    const stream = await env.AI.run(model.id, input, route).catch((e) => {
      // Anything without a known cause is usually a passing fault, so it gets a second chance.
      if (explain(e)[1] !== UNKNOWN) throw e;
      return env.AI.run(model.id, input, route);
    });
    return new Response(stream.pipeThrough(normalise(model.name)), { headers: { "content-type": "text/event-stream; charset=utf-8", "cache-control": "no-store" } });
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
    if (request.method === "GET" && path === "/v1/models") return json({ object: "list", data: models(env).map((m) => ({ id: m.name, object: "model", owned_by: "astry" })) });
    if (request.method === "POST" && path === "/v1/chat/completions") return chat(request, env);
    if (request.method === "POST" && ["/v1/files", "/v1/video", "/v1/review"].includes(path)) {
      const film = path === "/v1/video";
      const { day, out } = film
        ? await limitsFor(request, "video:", number(env.VIDEO_DAILY, 15), number(env.VIDEO_DAILY, 15), number(env.VIDEO_DEVICE_DAILY, 8))
        : path === "/v1/review"
        ? await limitsFor(request, "review:", number(env.REVIEW_DAILY, 80), number(env.REVIEW_DAILY, 80), number(env.REVIEW_DEVICE_DAILY, 40))
        : await limitsFor(request, "file:", number(env.FILES_DAILY, 500), number(env.FILES_DAILY, 500), number(env.FILES_DEVICE_DAILY, 100));
      const quota = env.QUOTA.get(env.QUOTA.idFromName("all"));
      if (await quota.take(day, 1, out)) return fail(429, film ? `انتهى حد الفيديوهات لهذا اليوم. ${RENEW}.` : path === "/v1/review" ? `انتهى حد المراجعات لهذا اليوم. ${RENEW}.` : `انتهى حد الملفات السحابية لهذا اليوم. ${RENEW}.`);
      const r = await (film ? video : path === "/v1/review" ? review : saveFile)(request, env).catch((e) => { console.error("file error:", String(e?.message ?? e).slice(0, 300)); return fail(502, "تعذّر تنفيذ العملية الآن. أعد المحاولة."); });
      // Only a server fault is refunded: a film whose code failed still used browser time.
      if (r.status >= 500) await quota.refund(day, 1, out);
      return r;
    }
    if (request.method === "GET" && path.startsWith("/v1/files/")) return readFile(request, env, path.slice(10));
    if (request.method === "POST" && path.startsWith("/upload/")) return takeUpload(request, env, path.slice(8));
    if ((request.method === "GET" || request.method === "HEAD") && path.startsWith("/f/")) return serveFile(request, env, path.split("/")[2]);
    return fail(404, "غير موجود.");
  },
};
