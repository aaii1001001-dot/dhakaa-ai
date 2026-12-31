// Runs the worker in workerd with a stand-in for Workers AI; no Cloudflare account or network is needed.
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { buildSync } from "esbuild";
import { convertV4MiniflareOptions, Miniflare } from "miniflare";

const src = buildSync({
  entryPoints: [fileURLToPath(new URL("../src/index.js", import.meta.url))], bundle: true, format: "esm", external: ["cloudflare:workers"], write: false,
}).outputFiles[0].text;
const FAKE = `import { WorkerEntrypoint } from "cloudflare:workers";
export default { fetch: () => new Response("") };
export class AI extends WorkerEntrypoint {
  async run(model, input, options) {
    const last = JSON.stringify(input.messages.at(-1).content);
    if (last.includes("QUOTA")) throw new Error("4006: you have used up your daily free allocation of 10,000 neurons");
    if (last.includes("FLAKY") && !globalThis.tried) { globalThis.tried = true; throw new Error("something odd"); }
    if (last.includes("List only defects")) return { choices: [{ message: { content: last.includes("six stills") ? "OK" : "- Title is dark on dark" + (last.includes("GOAL") ? " (goal seen)" : "") } }] };
    if (last.includes("PAID")) throw new Error("5035: This model requires a Workers Paid plan");
    const events = last.includes("OLD") ? [{ response: "مر" }, { response: "حبا" }, { response: "", usage: {} }]
      : [{ model, choices: [{ index: 0, delta: { content: JSON.stringify({ model, input, options }) } }] }, { model, choices: [{ index: 0, delta: {}, finish_reason: "stop" }] }];
    const bytes = new TextEncoder().encode(events.map((e) => "data: " + JSON.stringify(e) + "\\n\\n").join("") + "data: [DONE]\\n\\n");
    // Seven bytes at a time, so lines and Arabic letters are split across chunks.
    let i = 0;
    return new ReadableStream({ type: "bytes", pull(c) { if (i >= bytes.length) return c.close(); c.enqueue(bytes.slice(i, i += 7)); } });
  }
}
// Does what the real render page does at the end: posts the film, or the error, to the address it was given.
export class Browser extends WorkerEntrypoint {
  async quickAction(action, { html, url: page }) {
    if (action === "snapshot") {
      if (!globalThis.busy) { globalThis.busy = true; return new Response("slow down", { status: 429 }); }
      const probed = await (await this.env.SERVER.fetch(page)).text();
      if (!/<head><script>\\(function probe/.test(probed)) return new Response("no probe", { status: 500 });
      const report = btoa(encodeURIComponent(JSON.stringify(["JavaScript error: x"])));
      return Response.json({ success: true, result: { screenshot: btoa("jpeg"), content: '<i id="astry-probe" data-report="' + report + '"></i>' } });
    }
    const [, scene, target] = /\\)\\((\\{.*\\}),(".*")\\)<\\/script>$/s.exec(html);
    const code = JSON.parse(scene).code;
    if (code.includes("SLOW")) return new Response("timeout", { status: 422 });
    const bad = code.includes("BAD");
    const url = JSON.parse(target) + "&kind=" + (bad ? "error" : "video");
    const send = () => this.env.SERVER.fetch(url, { method: "POST", body: bad ? "ReferenceError: nope" : new Uint8Array(2_000_000).fill(7) });
    if (!bad) await this.env.SERVER.fetch(JSON.parse(target) + "&kind=sheet", { method: "POST", body: "sheet" });
    const first = await send(), second = await send();
    return new Response(first.status + " " + second.status);
  }
}`;

let mf;
before(async () => {
  mf = new Miniflare(convertV4MiniflareOptions({ workers: [
    {
      name: "server", modules: [{ type: "ESModule", path: "index.js", contents: src }], compatibilityDate: "2026-06-01",
      durableObjects: { QUOTA: { className: "Quota", useSQLite: true }, FILES: { className: "Files", useSQLite: true } },
      serviceBindings: { AI: { name: "fake", entrypoint: "AI" }, BROWSER: { name: "fake", entrypoint: "Browser" } },
      bindings: { MODEL: "@cf/google/gemma-4-26b-a4b-it", MODEL_NAME: "ASTRY Nova 1.0", SYSTEM_PROMPT: "OWNER {name} on {base}", MODEL_BASE: "B1", PRO_NAME: "ASTRY Pro 1.0", PRO_MODEL: "@cf/openai/gpt-oss-120b", PRO_BASE: "B2", ULTRA_NAME: "ASTRY Ultra 1.0", ULTRA_MODEL: "@cf/zai-org/glm-5.3", ULTRA_BASE: "B3", ULTRA_DAILY: "2", GATEWAY: "gw", VIDEO_DEVICE_DAILY: "3", BROWSER_WAIT: "1", DEVICE_DAILY: "3", IP_DAILY: "5", TOTAL_DAILY: "16" },
    },
    { name: "fake", modules: [{ type: "ESModule", path: "fake.js", contents: FAKE }], compatibilityDate: "2026-06-01", serviceBindings: { SERVER: "server" } },
  ] }));
  await mf.ready;
});
after(() => mf.dispose());

const ask = (content, { ip = "1.1.1.1", device, ...more } = {}) => mf.dispatchFetch("http://x/v1/chat/completions", {
  method: "POST", headers: { "cf-connecting-ip": ip, ...(device && { "x-astry-device": device }) },
  body: JSON.stringify({ model: "m", stream: true, messages: [{ role: "system", content: "APP" }, { role: "user", content }], ...more }),
});
const events = (t) => t.split("\n").filter((l) => l.startsWith("data: {")).map((l) => JSON.parse(l.slice(6)));
const text = (t) => events(t).map((e) => e.choices[0].delta.content ?? "").join("");

test("lists the ASTRY models only", async () => {
  const r = await mf.dispatchFetch("http://x/v1/models");
  assert.deepEqual((await r.json()).data.map((m) => m.id), ["ASTRY Nova 1.0", "ASTRY Pro 1.0", "ASTRY Ultra 1.0"]);
});

test("streams, merges both system prompts, passes tools and thinking", async () => {
  const tools = [{ type: "function", function: { name: "t", parameters: {} } }];
  const r = await ask("مرحبا", { ip: "2.0.0.1", tools, reasoning_effort: "high" });
  assert.match(r.headers.get("content-type"), /event-stream/);
  const raw = await r.text();
  assert.ok(raw.trimEnd().endsWith("data: [DONE]"));
  assert.ok(events(raw).every((e) => e.model === "ASTRY Nova 1.0"));
  const { model, input } = JSON.parse(text(raw));
  assert.equal(model, "@cf/google/gemma-4-26b-a4b-it");
  assert.deepEqual(input.messages, [{ role: "system", content: "OWNER ASTRY Nova 1.0 on B1\n\nAPP" }, { role: "user", content: "مرحبا" }]);
  assert.deepEqual(input.tools, tools);
  assert.equal(input.chat_template_kwargs.enable_thinking, true);
});

test("Pro runs its own model and costs three", async () => {
  const o = { ip: "2.0.0.9", device: "pro-device", model: "ASTRY Pro 1.0", reasoning_effort: "medium" };
  const { model, input } = JSON.parse(text(await (await ask("hi", o)).text()));
  assert.equal(model, "@cf/openai/gpt-oss-120b");
  assert.equal(input.reasoning_effort, "medium");
  assert.match(input.messages[0].content, /^OWNER ASTRY Pro 1.0 on B2/);
  assert.equal((await ask("hi", o)).status, 429); // 3 of 3 used
});

test("a broken tool call in the history no longer blocks the conversation", async () => {
  const call = (name, args) => ({ id: "c", type: "function", function: { name, arguments: args } });
  const messages = [{ role: "user", content: "x" }, { role: "assistant", content: null, tool_calls: [call("write_file", '{"path":"/a","cont'), call("bad name!", "[1]"), call("ok", '{"a":1}')] }, { role: "tool", tool_call_id: "c", content: "Error" }, { role: "user", content: "FLAKY" }];
  const { input } = JSON.parse(text(await (await ask("", { ip: "2.0.0.8", messages })).text())); // also survives one passing fault
  assert.deepEqual(input.messages[2].tool_calls.map((c) => [c.function.name, c.function.arguments]), [["write_file", "{}"], ["unknown", "{}"], ["ok", '{"a":1}']]);
});

test("converts the older event shape", async () => {
  assert.equal(text(await (await ask("OLD", { ip: "2.0.0.2" })).text()), "مرحبا");
});

test("limits a device, and failed calls cost nothing", async () => {
  const o = { ip: "3.0.0.1", device: "device-one" };
  for (const [word, status] of [["QUOTA", 429], ["PAID", 502], ["QUOTA", 429], ["PAID", 502]]) {
    const r = await ask(word, o);
    assert.equal(r.status, status);
    assert.match((await r.json()).error.message, /ASTRY|MODEL/);
  }
  for (let i = 0; i < 3; i++) { const r = await ask("hi", o); assert.equal(r.status, 200); await r.text(); }
  const r = await ask("hi", o);
  assert.equal(r.status, 429);
  assert.match((await r.json()).error.message, /حدك اليومي/);
});

test("a new device id does not escape the network limit, then the total applies", async () => {
  const status = async (ip, device) => { const r = await ask("hi", { ip, device }); await r.text(); return r.status; };
  const got = [];
  for (let i = 0; i < 6; i++) got.push(await status(`2001:db8:1:2::${i + 1}`, `fresh-device-${i}`));
  assert.deepEqual(got, [200, 200, 200, 200, 200, 429]);
  // 2 + 3 + 1 + 3 + 5 used so far, of 16.
  assert.deepEqual([await status("9.0.0.1"), await status("9.0.0.2"), await status("9.0.0.3")], [200, 200, 429]);
});

test("rejects bad and oversized requests", async () => {
  const post = (body) => mf.dispatchFetch("http://x/v1/chat/completions", { method: "POST", body });
  assert.equal((await post("nope")).status, 400);
  assert.equal((await post("{}")).status, 400);
  assert.equal((await post('{"messages":[null]}')).status, 400);
  assert.equal((await ask("x".repeat(200_001), { ip: "8.0.0.1" })).status, 413);
  assert.equal((await mf.dispatchFetch("http://x/other")).status, 404);
});

const post = (path, body, device = "owner-device") => mf.dispatchFetch(`http://x${path}`, { method: "POST", headers: { "x-astry-device": device }, body: JSON.stringify(body) });

test("saves, serves, reads and replaces a cloud file", async () => {
  const r = await (await post("/v1/files", { name: "../لعبة.html", content: "<h1>هلا</h1>" })).json();
  assert.equal(r.name, "لعبة.html");
  const page = await mf.dispatchFetch(r.url);
  assert.equal(await page.text(), "<h1>هلا</h1>");
  assert.match(page.headers.get("content-type"), /text\/html/);
  assert.match(page.headers.get("content-security-policy"), /form-action 'none'/);
  assert.match((await mf.dispatchFetch(`${r.url}?download=1`)).headers.get("content-disposition"), /^attachment/);
  const read = (d) => mf.dispatchFetch(`http://x/v1/files/${r.id}`, { headers: { "x-astry-device": d } });
  assert.equal((await (await read("owner-device")).json()).content, "<h1>هلا</h1>");
  assert.equal((await read("other-device")).status, 404);
  assert.equal((await post("/v1/files", { id: r.id, content: "hacked" }, "other-device")).status, 404);
  const again = await (await post("/v1/files", { id: r.id, content: "v2" })).json();
  assert.equal(again.url, r.url);
  assert.equal(await (await mf.dispatchFetch(r.url)).text(), "v2");
  assert.equal((await post("/v1/files", { name: "a.exe", content: "x" })).status, 400);
  assert.equal((await mf.dispatchFetch("http://x/f/AAAAAAAAAAAAAAAAAAAA/a.html")).status, 404);
});

test("renders a film once, streams parts of it, and reports a scene's error", async () => {
  const r = await (await post("/v1/video", { name: "عيد", code: "function draw(){} // </script>", seconds: 99, width: 721 })).json();
  assert.deepEqual([r.name, r.size, r.seconds, r.width], ["عيد.mp4", 2_000_000, 20, 722]); // the second upload was refused
  const part = await mf.dispatchFetch(r.url, { headers: { range: "bytes=1499990-1500009" } });
  assert.equal(part.status, 206);
  assert.equal((await part.arrayBuffer()).byteLength, 20);
  const bad = await post("/v1/video", { name: "b", code: "function draw(){ BAD }" });
  assert.equal(bad.status, 422);
  assert.match((await bad.json()).error.message, /nope/);
  assert.match((await (await post("/v1/video", { code: "function draw(){ SLOW }" })).json()).error.message, /in time/);
  assert.equal((await post("/v1/video", { code: "function draw(){}" })).status, 429);
  assert.equal((await mf.dispatchFetch(`http://x/upload/${r.id}?token=x&kind=video`, { method: "POST", body: "x" })).status, 403);
});

test("reviews a page and a film, for their owner only", async () => {
  const page = await (await post("/v1/files", { name: "a.html", content: "<!doctype html><html><head><title>x</title></head><body>hi</body></html>" })).json();
  const r = await (await post("/v1/review", { id: page.id, goal: "GOAL" })).json(); // the first, busy answer is tried again
  assert.deepEqual(r, { problems: ["JavaScript error: x", "Title is dark on dark (goal seen)"], seen: true });
  assert.equal((await post("/v1/review", { id: page.id }, "other-device")).status, 404);
  assert.doesNotMatch(await (await mf.dispatchFetch(page.url)).text(), /probe/);
  // The copy that is played may only be framed by the file's own page; the public address by nobody.
  const played = await mf.dispatchFetch(`${page.url}?probe=play`);
  assert.match(played.headers.get("content-security-policy"), /frame-ancestors 'self'/);
  assert.match(await played.text(), /<script>\(function play/);
  assert.match((await mf.dispatchFetch(page.url)).headers.get("content-security-policy"), /frame-ancestors 'none'/);
  const film = await (await post("/v1/video", { code: "function draw(){}" }, "film-device")).json();
  assert.deepEqual(await (await post("/v1/review", { id: film.id }, "film-device")).json(), { problems: [], seen: true });
});

test("a model that can't see says so, and skips older pictures", async () => {
  const pic = { role: "user", content: [{ type: "text", text: "look" }, { type: "image_url", image_url: { url: "data:," } }] };
  const o = { ip: "2.0.0.7", model: "ASTRY Pro 1.0" };
  const no = await ask("", { ...o, messages: [pic] });
  assert.equal(no.status, 400);
  assert.match((await no.json()).error.message, /ASTRY Nova 1.0/);
});

test("a paid model has its own limits, its own route and always thinks", async () => {
  const go = (more) => ask("hi", { ip: "77.1.1.1", device: "device-ultra-1", model: "ASTRY Ultra 1.0", ...more });
  const a = JSON.parse(text(await (await go()).text()));
  assert.equal(a.model, "@cf/zai-org/glm-5.3");
  assert.deepEqual(a.options, { gateway: { id: "gw" } });
  assert.equal(a.input.reasoning_effort, "low");
  assert.equal(a.input.chat_template_kwargs, undefined);
  assert.equal(JSON.parse(text(await (await go({ reasoning_effort: "high" })).text())).input.reasoning_effort, "high");
  const over = await go();
  assert.equal(over.status, 429);
  assert.match(await over.text(), /ASTRY Ultra 1.0/);
});
