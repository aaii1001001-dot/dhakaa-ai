import { DurableObject } from "cloudflare:workers";
import { fail, hash, json } from "./http.js";
import { renderPage } from "./render.js";
import { look, withProbe } from "./review.js";

const MAX_TEXT_FILE = 2_000_000; // bytes
const MAX_VIDEO = 24_000_000; // bytes
const CHUNK = 1_500_000;
const KEEP_DAYS = 30;
const TYPES = {
  html: "text/html; charset=utf-8", css: "text/css; charset=utf-8", js: "text/javascript; charset=utf-8", json: "application/json; charset=utf-8",
  svg: "image/svg+xml", md: "text/plain; charset=utf-8", txt: "text/plain; charset=utf-8", csv: "text/csv; charset=utf-8", mp4: "video/mp4",
};

/** One file. It deletes itself after KEEP_DAYS without a change. */
export class Files extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec("CREATE TABLE IF NOT EXISTS part (i INTEGER PRIMARY KEY, data BLOB)");
  }

  async save(meta, bytes) {
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM part");
      for (let i = 0; i * CHUNK < bytes.length; i++) this.sql.exec("INSERT INTO part VALUES (?, ?)", i, bytes.slice(i * CHUNK, (i + 1) * CHUNK));
    });
    await this.ctx.storage.put("meta", { ...meta, size: bytes.length });
    await this.ctx.storage.setAlarm(Date.now() + KEEP_DAYS * 86_400_000);
  }

  async meta() { return (await this.ctx.storage.get("meta")) ?? null; }

  async read() {
    const meta = await this.meta();
    if (!meta || meta.size === undefined) return null;
    const bytes = new Uint8Array(meta.size);
    for (const row of this.sql.exec("SELECT i, data FROM part ORDER BY i")) bytes.set(new Uint8Array(row.data), row.i * CHUNK);
    return { meta, bytes };
  }

  /** Reserves this object for one upload from the render page. */
  async expect(meta, token) {
    await this.ctx.storage.put({ meta, token });
    await this.ctx.storage.setAlarm(Date.now() + 600_000);
  }

  async receive(token, kind, bytes) {
    const want = await this.ctx.storage.get("token");
    if (!want || want !== token) return false;
    if (kind === "sheet") {
      if (bytes.length < 1_000_000) await this.ctx.storage.put("sheet", bytes);
      return true;
    }
    await this.ctx.storage.delete("token");
    if (kind === "error") await this.ctx.storage.put("error", new TextDecoder().decode(bytes.slice(0, 1500)));
    else await this.save(await this.meta(), bytes);
    return true;
  }

  async sheet() { return (await this.ctx.storage.get("sheet")) ?? null; }
  async outcome() { return { meta: await this.meta(), error: await this.ctx.storage.get("error") }; }
  async alarm() { await this.ctx.storage.deleteAll(); }
}

const newId = () => btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(15)))).replaceAll("+", "-").replaceAll("/", "_");
const stub = (env, id) => env.FILES.get(env.FILES.idFromName(id));
const goodId = (id) => /^[\w-]{20}$/.test(id ?? "");
const owner = (request) => hash(request.headers.get("x-astry-device") ?? "");
const link = (request, id, name) => `${new URL(request.url).origin}/f/${id}/${encodeURIComponent(name)}`;

function cleanName(raw, ext) {
  let name = String(raw ?? "").split(/[\\/]/).pop().replace(/[\u0000-\u001f<>:"|?*#%]/g, "").trim().slice(0, 80);
  if (ext && !name.toLowerCase().endsWith(`.${ext}`)) name = `${name || "video"}.${ext}`;
  return name;
}

const extension = (name) => (name.includes(".") ? name.split(".").pop().toLowerCase() : "");

/** Creates a text file, or replaces the one named by `id` if this device made it. */
export async function saveFile(request, env) {
  const body = await request.json().catch(() => null);
  if (typeof body?.content !== "string") return fail(400, "content is required");
  const bytes = new TextEncoder().encode(body.content);
  if (bytes.length > MAX_TEXT_FILE) return fail(413, "The file is larger than 2 MB");
  const me = await owner(request);
  let name = cleanName(body.name);
  let id = body.id;
  if (id) {
    const old = goodId(id) ? await stub(env, id).meta() : null;
    if (!old || old.owner !== me) return fail(404, "No cloud file with this id. It may have expired.");
    name ||= old.name;
  } else id = newId();
  const ext = extension(name);
  if (!TYPES[ext] || ext === "mp4") return fail(400, `Use a file name ending in one of: ${Object.keys(TYPES).filter((x) => x !== "mp4").join(", ")}`);
  await stub(env, id).save({ name, owner: me }, bytes);
  return json({ id, name, size: bytes.length, url: link(request, id, name) });
}

/** Source of a text file, for its own device only. */
export async function readFile(request, env, id) {
  const f = goodId(id) ? await stub(env, id).read() : null;
  if (!f || f.meta.owner !== (await owner(request))) return fail(404, "No cloud file with this id. It may have expired.");
  if (extension(f.meta.name) === "mp4") return fail(400, "This is a video, not a text file");
  return json({ id, name: f.meta.name, content: new TextDecoder().decode(f.bytes) });
}

/** Public address of a file. The id can't be guessed, and search engines are told to stay away. */
export async function serveFile(request, env, id) {
  const f = goodId(id) ? await stub(env, id).read() : null;
  if (!f) return new Response("الملف غير موجود أو انتهت مدته.", { status: 404, headers: { "content-type": "text/plain; charset=utf-8" } });
  const { meta } = f;
  const { searchParams } = new URL(request.url);
  let { bytes } = f;
  if (searchParams.has("probe") && extension(meta.name) === "html") bytes = new TextEncoder().encode(withProbe(new TextDecoder().decode(bytes), searchParams.get("probe") === "play"));
  const headers = new Headers({
    "content-type": TYPES[extension(meta.name)] ?? "application/octet-stream",
    "cache-control": "no-cache", "x-robots-tag": "noindex, nofollow", "x-content-type-options": "nosniff", "referrer-policy": "no-referrer", "accept-ranges": "bytes",
    // Pages may be games or tools, but never a form that collects someone's details.
    "content-security-policy": `form-action 'none'; frame-ancestors ${searchParams.get("probe") === "play" ? "'self'" : "'none'"}`,
  });
  if (searchParams.has("download")) headers.set("content-disposition", `attachment; filename*=UTF-8''${encodeURIComponent(meta.name)}`);
  const range = /^bytes=(\d*)-(\d*)$/.exec(request.headers.get("range") ?? "");
  let part = bytes;
  let status = 200;
  if (range && (range[1] || range[2])) {
    const start = range[1] ? Number(range[1]) : Math.max(0, bytes.length - Number(range[2]));
    const end = range[1] && range[2] ? Math.min(Number(range[2]), bytes.length - 1) : bytes.length - 1;
    if (start > end) return new Response(null, { status: 416, headers: { "content-range": `bytes */${bytes.length}` } });
    part = bytes.subarray(start, end + 1);
    status = 206;
    headers.set("content-range", `bytes ${start}-${end}/${bytes.length}`);
  }
  headers.set("content-length", String(part.length));
  return new Response(request.method === "HEAD" ? null : part, { status, headers });
}

const clamp = (v, low, high, fallback) => Math.min(high, Math.max(low, Number.isFinite(Number(v)) && v != null ? Number(v) : fallback));
const even = (v) => Math.round(v / 2) * 2;

/** The free plan starts one browser action every 10 seconds, so a refusal is worth one more try. */
async function browse(env, action, options) {
  const r = await env.BROWSER.quickAction(action, options);
  if (r.status !== 429) return r;
  await r.body?.cancel();
  await new Promise((ok) => setTimeout(ok, Number(env.BROWSER_WAIT ?? 10_500)));
  return env.BROWSER.quickAction(action, options);
}

/** Opens a page (or takes the stills of a film) and says what is visibly wrong with it. */
export async function review(request, env) {
  if (!env.BROWSER) return fail(501, "This server has no browser");
  const body = await request.json().catch(() => null);
  const file = goodId(body?.id) ? stub(env, body.id) : null;
  const meta = file && (await file.meta());
  if (!meta?.size || meta.owner !== (await owner(request))) return fail(404, "No cloud file with this id. It may have expired.");
  const ext = extension(meta.name);
  const goal = String(body.goal ?? "").slice(0, 600);
  if (ext === "mp4") {
    const sheet = await file.sheet();
    return sheet ? json(await look(env, "video", goal, sheet)) : fail(400, "This video has no stills to look at");
  }
  if (ext !== "html") return fail(400, "Only html and mp4 files can be reviewed");
  const r = await browse(env, "snapshot", {
    url: `${link(request, body.id, meta.name)}?probe=1`, viewport: { width: 360, height: 740 }, waitForSelector: { selector: "#astry-probe", timeout: 20_000 },
    screenshotOptions: { type: "jpeg", quality: 75 }, actionTimeout: 40_000,
  });
  if (!r.ok) {
    console.error("review:", r.status, (await r.text()).slice(0, 300));
    return r.status === 429 ? fail(429, "The browser is busy or its free minutes are over for today") : fail(422, "The page did not finish loading. Look for an endless loop or a script that blocks it.");
  }
  const { result } = await r.json();
  return json(await look(env, "page", goal, Uint8Array.from(atob(result.screenshot.replace(/^data:[^,]*,/, "")), (c) => c.charCodeAt(0)), result.content));
}

/** Draws a film frame by frame in a cloud browser, which encodes it and uploads the MP4 back here. */
export async function video(request, env) {
  if (!env.BROWSER) return fail(501, "This server has no browser to render videos");
  const body = await request.json().catch(() => null);
  if (typeof body?.code !== "string" || !/\bdraw\b/.test(body.code)) return fail(400, "code must define function draw(ctx, t, W, H)");
  if (body.code.length > 100_000) return fail(413, "code is longer than 100,000 characters");
  const scene = {
    code: body.code, width: even(clamp(body.width, 160, 1280, 720)), height: even(clamp(body.height, 160, 1280, 1280)),
    fps: Math.round(clamp(body.fps, 10, 30, 30)), seconds: clamp(body.seconds, 1, 20, 8),
  };
  const id = newId();
  const token = newId();
  const name = cleanName(body.name, "mp4");
  const file = stub(env, id);
  await file.expect({ name, owner: await owner(request) }, token);
  const html = renderPage(scene, `${new URL(request.url).origin}/upload/${id}?token=${token}`);
  const r = await browse(env, "content", { html, waitForSelector: { selector: "#done", timeout: 100_000 }, actionTimeout: 110_000 });
  const note = r.ok ? "" : (await r.text()).slice(0, 300);
  if (r.ok) await r.body?.cancel();
  const { meta, error } = await file.outcome();
  if (error) return fail(422, `The scene code failed: ${error}`);
  if (meta?.size) return json({ id, name, size: meta.size, seconds: scene.seconds, width: scene.width, height: scene.height, url: link(request, id, name) });
  console.error("render:", r.status, note);
  if (r.status === 429) return fail(429, "الرندر مشغول أو انتهت دقائقه المجانية لهذا اليوم. جرّب بعد نصف دقيقة، وإلا فبعد الساعة 3 فجراً.");
  return fail(422, "The render did not finish in time. Use fewer seconds, a smaller size, or simpler drawing.");
}

export async function takeUpload(request, env, id) {
  const q = new URL(request.url).searchParams;
  if (!goodId(id) || Number(request.headers.get("content-length") ?? 0) > MAX_VIDEO) return fail(413, "too large");
  const bytes = new Uint8Array(await request.arrayBuffer());
  if (bytes.length > MAX_VIDEO) return fail(413, "too large");
  return (await stub(env, id).receive(q.get("token"), q.get("kind"), bytes)) ? json({ ok: true }) : fail(403, "not expected");
}
