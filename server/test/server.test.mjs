// Runs the worker in workerd with a stand-in for Workers AI; no Cloudflare account or network is needed.
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { convertV4MiniflareOptions, Miniflare } from "miniflare";

const src = fileURLToPath(new URL("../src/index.js", import.meta.url));
const FAKE = `import { WorkerEntrypoint } from "cloudflare:workers";
export default { fetch: () => new Response("") };
export class AI extends WorkerEntrypoint {
  async run(model, input) {
    const last = JSON.stringify(input.messages.at(-1).content);
    if (last.includes("QUOTA")) throw new Error("4006: you have used up your daily free allocation of 10,000 neurons");
    if (last.includes("PAID")) throw new Error("5035: This model requires a Workers Paid plan");
    const events = last.includes("OLD") ? [{ response: "مر" }, { response: "حبا" }, { response: "", usage: {} }]
      : [{ model, choices: [{ index: 0, delta: { content: JSON.stringify({ model, input }) } }] }, { model, choices: [{ index: 0, delta: {}, finish_reason: "stop" }] }];
    const bytes = new TextEncoder().encode(events.map((e) => "data: " + JSON.stringify(e) + "\\n\\n").join("") + "data: [DONE]\\n\\n");
    // Seven bytes at a time, so lines and Arabic letters are split across chunks.
    let i = 0;
    return new ReadableStream({ type: "bytes", pull(c) { if (i >= bytes.length) return c.close(); c.enqueue(bytes.slice(i, i += 7)); } });
  }
}`;

let mf;
before(async () => {
  mf = new Miniflare(convertV4MiniflareOptions({ workers: [
    {
      name: "server", modules: [{ type: "ESModule", path: "index.js", contents: readFileSync(src, "utf8") }], compatibilityDate: "2026-06-01",
      durableObjects: { QUOTA: { className: "Quota", useSQLite: true } },
      serviceBindings: { AI: { name: "fake", entrypoint: "AI" } },
      bindings: { MODEL: "@cf/google/gemma-4-26b-a4b-it", MODEL_NAME: "ASTRY Nova 1.0", SYSTEM_PROMPT: "OWNER", DEVICE_DAILY: "3", IP_DAILY: "5", TOTAL_DAILY: "12" },
    },
    { name: "fake", modules: [{ type: "ESModule", path: "fake.js", contents: FAKE }], compatibilityDate: "2026-06-01" },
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

test("lists the ASTRY model only", async () => {
  const r = await mf.dispatchFetch("http://x/v1/models");
  assert.deepEqual((await r.json()).data.map((m) => m.id), ["ASTRY Nova 1.0"]);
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
  assert.deepEqual(input.messages, [{ role: "system", content: "OWNER\n\nAPP" }, { role: "user", content: "مرحبا" }]);
  assert.deepEqual(input.tools, tools);
  assert.equal(input.chat_template_kwargs.enable_thinking, true);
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
  // 2 + 3 + 5 used so far, of 12.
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
