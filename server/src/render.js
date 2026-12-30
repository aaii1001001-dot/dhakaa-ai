const ENCODER = "https://cdn.jsdelivr.net/npm/h264-mp4-encoder@2.0.0/embuild/dist/h264-mp4-encoder.web.js";
const INTEGRITY = "sha384-gNfawVPoH7w0q7Tb0DYo/AEr3jeint9txABag8gythPcaytxvT86N8K4Z0NfE3BE";

/** Runs inside the render page. Kept free of outside references: it is sent there as text. */
async function film(scene, target) {
  // A simple request (no custom headers), so the page needs no permission from the server to send it.
  const send = (kind, data) => fetch(`${target}&kind=${kind}`, { method: "POST", mode: "no-cors", body: data });
  try {
    const { width, height, fps, seconds, code } = scene;
    // The same scene must give the same film, so chance and time are fixed.
    let seed = 7;
    Math.random = () => { seed = (seed + 0x6d2b79f5) | 0; let x = Math.imul(seed ^ (seed >>> 15), 1 | seed); x = (x + Math.imul(x ^ (x >>> 7), 61 | x)) ^ x; return ((x ^ (x >>> 14)) >>> 0) / 4294967296; };
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext("2d");
    const draw = new Function(`${code}\n;return draw;`)();
    if (typeof draw !== "function") throw new Error("draw is not a function");
    const encoder = await HME.createH264MP4WorkerEncoder({ width, height, frameRate: fps });
    const total = Math.round(seconds * fps);
    // Six moments of the film side by side, so it can be looked at without playing it.
    const sheet = document.createElement("canvas");
    const cell = 360 / Math.max(width, height);
    sheet.width = Math.round(width * cell) * 3;
    sheet.height = Math.round(height * cell) * 2;
    const moments = [0, 1, 2, 3, 4, 5].map((k) => Math.floor(((k + 0.5) * total) / 6));
    const start = Date.now();
    for (let i = 0; i < total; i++) {
      ctx.reset();
      ctx.fillStyle = "#000";
      ctx.fillRect(0, 0, width, height);
      ctx.fillStyle = "#fff";
      await draw(ctx, i / fps, width, height, seconds);
      await encoder.addFrame(canvas);
      const k = moments.indexOf(i);
      if (k >= 0) sheet.getContext("2d").drawImage(canvas, (k % 3) * (sheet.width / 3), Math.floor(k / 3) * (sheet.height / 2), sheet.width / 3, sheet.height / 2);
      if (Date.now() - start > 80000) throw new Error(`too slow: ${i + 1} of ${total} frames in 80 seconds. Simplify the drawing.`);
    }
    await send("sheet", await new Promise((ok) => sheet.toBlob(ok, "image/jpeg", 0.8)));
    await send("video", new Blob([await encoder.finalize()]));
  } catch (e) {
    await send("error", String((e && e.stack) || e).slice(0, 1200));
  }
  document.body.appendChild(Object.assign(document.createElement("i"), { id: "done" }));
}

export function renderPage(scene, target) {
  const safe = (v) => JSON.stringify(v).replaceAll("<", "\\u003c").replaceAll("\u2028", "\\u2028").replaceAll("\u2029", "\\u2029");
  return `<!doctype html><meta charset="utf-8"><body><script src="${ENCODER}" integrity="${INTEGRITY}" crossorigin></script><script>(${film})(${safe(scene)},${safe(target)})</script>`;
}
