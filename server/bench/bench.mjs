// Scores models on the fixed tasks. Usage: node bench/bench.mjs "ASTRY Nova 1.0" ... (--check tests the checkers offline)
// ASTRY_URL and ASTRY_KEY point it at any other OpenAI-compatible service.
import { spawnSync } from "node:child_process";
import { isDeepStrictEqual } from "node:util";
import { TASKS } from "./tasks.mjs";

const URL_ = process.env.ASTRY_URL ?? "https://astry-server.astry-app.workers.dev/v1";

/** Runs the model's function in a separate process that can't touch files or start programs. */
function passes(text, { name, cases }) {
  const src = /```\w*\n([\s\S]*?)```/.exec(text)?.[1] ?? text;
  if (name === "evaluate" && /\beval\s*\(|\bFunction\s*\(/.test(src)) return false;
  const run = `${src}\n;process.stdout.write("\\n@@"+JSON.stringify(${JSON.stringify(cases.map((c) => c[0]))}.map(a=>{try{const v=${name}(...a);return v===undefined?"undefined":v}catch(e){return "threw"}})))`;
  const r = spawnSync(process.execPath, ["--permission", "--input-type=commonjs", "-"], { input: run, timeout: 5000, encoding: "utf8", env: {} });
  try { return isDeepStrictEqual(JSON.parse(r.stdout.split("\n@@").at(-1)), cases.map((c) => c[1])); } catch { return false; }
}
const grade = (t, r) => (t.cases ? passes(r.text, t) : t.check(r));

async function ask(model, t) {
  const r = await fetch(`${URL_}/chat/completions`, {
    method: "POST", signal: AbortSignal.timeout(180_000),
    headers: { "content-type": "application/json", ...(process.env.ASTRY_KEY && { authorization: `Bearer ${process.env.ASTRY_KEY}` }) },
    body: JSON.stringify({ model, stream: true, reasoning_effort: "medium", messages: [{ role: "user", content: t.ask }], ...(t.tools && { tools: t.tools }) }),
  });
  if (!r.ok) throw new Error(`${r.status} ${(await r.text()).slice(0, 200)}`);
  let text = "", name = "", args = "";
  for (const line of (await r.text()).split("\n")) {
    if (!line.startsWith("data: {")) continue;
    const o = JSON.parse(line.slice(6));
    if (o.error) throw new Error(JSON.stringify(o.error));
    const d = o.choices?.[0]?.delta ?? {};
    text += d.content ?? "";
    const f = d.tool_calls?.find((c) => (c.index ?? 0) === 0)?.function;
    if (f?.name && !name) name = f.name;
    args += f?.arguments ?? "";
  }
  let parsed; try { parsed = JSON.parse(args); } catch { /* an unreadable call fails its check */ }
  return { text, call: name ? { name, args: parsed } : undefined };
}

if (process.argv[2] === "--check") {
  const wrong = TASKS.filter((t) => !grade(t, typeof t.good === "string" ? { text: t.good } : { text: "", ...t.good }) || grade(t, { text: "لا أعرف" }));
  console.log(wrong.length ? `broken checkers: ${wrong.map((t) => t.name)}` : `all ${TASKS.length} checkers accept a right answer and refuse a wrong one`);
  process.exit(wrong.length ? 1 : 0);
}
for (const model of process.argv.slice(2)) {
  const started = Date.now();
  // Three at a time: quick, without looking like a flood to the service.
  const queue = [...TASKS]; const out = {};
  await Promise.all([1, 2, 3].map(async () => { for (let t; (t = queue.shift());) out[t.name] = await ask(model, t).then((r) => (grade(t, r) ? "ok" : "FAIL"), (e) => `ERROR ${e.message}`); }));
  // A task that never got an answer says nothing about the model, so it is not counted as a failure.
  const seen = Object.values(out).filter((v) => !v.startsWith("ERROR"));
  console.log(`\n${model}: ${seen.filter((v) => v === "ok").length}/${seen.length}${seen.length < TASKS.length ? ` (${TASKS.length - seen.length} not measured)` : ""} in ${Math.round((Date.now() - started) / 1000)}s`);
  for (const t of TASKS) if (out[t.name] !== "ok") console.log(`  ${t.name}: ${out[t.name]}`);
}
