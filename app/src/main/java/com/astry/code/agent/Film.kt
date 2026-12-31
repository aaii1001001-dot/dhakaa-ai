package com.astry.code.agent

/**
 * Drawing helpers placed around every film's code, so a model writes scenes instead of the same plumbing.
 * The first part forgives slips that would otherwise stop the whole render: a colour stop outside 0..1, a missing colour, a negative radius, a helper called without ctx.
 */
private const val KIT = """
let END = 0, PEN = null, FROM = 0;
const AR = /[\u0600-\u06FF]/;
const fix = (o, k, f) => { const was = o[k]; o[k] = function (...a) { return was.apply(this, f(a)); }; };
const pos = (n) => Number.isFinite(+n) ? Math.max(0, +n) : 0;
fix(CanvasGradient.prototype, 'addColorStop', (a) => a.length < 2 ? [typeof a[0] === 'string' ? 1 : pos(a[0]) > 1 ? 1 : pos(a[0]), typeof a[0] === 'string' ? a[0] : 'rgba(0,0,0,0)'] : [Math.min(1, pos(a[0])), a[1]]);
fix(CanvasRenderingContext2D.prototype, 'arc', (a) => (a.length > 2 && (a[2] = pos(a[2])), a.length === 3 ? [...a, 0, Math.PI * 2] : a));
fix(CanvasRenderingContext2D.prototype, 'createRadialGradient', (a) => (a[2] = pos(a[2]), a[5] = pos(a[5]), a));
function clamp(x, a = 0, b = 1) { return Math.max(a, Math.min(b, x)); }
function ease(t, a, b) { const x = clamp((t - a) / (b - a || 1)); return x * x * (3 - 2 * x); }
function pop(t, a, b) { const x = clamp((t - a) / (b - a || 1)) - 1; return x <= -1 ? 0 : 1 + 2.4 * x * x * x + 1.4 * x * x; }
function show(t, a, b) { return ease(t, a, a + .4) * (FROM + b >= END - .05 ? 1 : 1 - ease(t, b - .35, b)); }
function scene(ctx, t, a, b, paint) { if (t < a || t >= b) return; ctx.save(); ctx.globalAlpha = show(t, a, b); FROM = a; try { paint(t - a, (t - a) / (b - a)); } finally { FROM = 0; } ctx.restore(); }
function text(ctx, s, x, y, size = 64, color = '#fff', alpha = 1) {
  s = String(s); ctx.save(); ctx.globalAlpha *= clamp(alpha); ctx.fillStyle = color; ctx.textAlign = 'center'; ctx.textBaseline = 'middle'; ctx.direction = AR.test(s) ? 'rtl' : 'ltr';
  const room = 2 * Math.min(x, ctx.canvas.width - x) - ctx.canvas.width * .12;
  ctx.font = '700 ' + size + 'px sans-serif';
  const wide = ctx.measureText(s).width; if (wide > room && room > 0) ctx.font = '700 ' + size * room / wide + 'px sans-serif';
  ctx.fillText(s, x, y); ctx.restore();
}
function typed(ctx, s, x, y, size, color, p) {
  s = String(s); const rtl = AR.test(s); ctx.save(); ctx.fillStyle = color; ctx.font = '600 ' + size + 'px sans-serif'; ctx.textAlign = rtl ? 'right' : 'left'; ctx.textBaseline = 'middle'; ctx.direction = rtl ? 'rtl' : 'ltr';
  ctx.fillText(s.slice(0, Math.round(clamp(p) * s.length)), x, y); ctx.restore();
}
function box(ctx, x, y, w, h, r = 24, fill = '#1B1B1F', line) { w = pos(w); h = pos(h); ctx.beginPath(); ctx.roundRect(x, y, w, h, Math.min(pos(r), w / 2, h / 2)); if (fill) { ctx.fillStyle = fill; ctx.fill(); } if (line) { ctx.strokeStyle = line; ctx.lineWidth = 3; ctx.stroke(); } }
function dot(ctx, x, y, r, color = '#fff') { ctx.beginPath(); ctx.arc(x, y, r, 0, 7); ctx.fillStyle = color; ctx.fill(); }
function glow(ctx, x, y, r, color = '#7DB7E8', strength = .5) { if (!(r > 0)) return; ctx.save(); ctx.globalAlpha *= clamp(strength); const g = ctx.createRadialGradient(x, y, 0, x, y, r); g.addColorStop(0, color); g.addColorStop(1, 'transparent'); ctx.fillStyle = g; ctx.fillRect(x - r, y - r, 2 * r, 2 * r); ctx.restore(); }
function button(ctx, label, x, y, w, h, fill = '#F1F1F4', color = '#0B0B0D', press = 0) { const s = 1 - .08 * clamp(press); box(ctx, x - w * s / 2, y - h * s / 2, w * s, h * s, h / 2, fill); text(ctx, label, x, y, h * .42 * s, color); }
function chat(ctx, s, x, y, ...rest) {
  const w = rest[0] > 2 ? rest.shift() : ctx.canvas.width - 120, [progress = 1, press = 0] = rest;
  const h = 230, l = x - w / 2, u = y - h / 2, rtl = AR.test(s), side = rtl ? l + 66 : l + w - 66, size = Math.min(48, (w - 90) / (String(s).length * .5));
  box(ctx, l, u, w, h, 42, '#1B1B1F', '#3A3B43'); typed(ctx, s, rtl ? l + w - 44 : l + 44, u + 76, size, '#F1F1F4', progress);
  const r = 36 * (1 - .15 * clamp(press)); if (press > 0) glow(ctx, side, u + h - 62, 120, '#7DB7E8', press); dot(ctx, side, u + h - 62, r, '#7DB7E8');
  ctx.save(); ctx.strokeStyle = '#08121C'; ctx.lineWidth = 6; ctx.lineCap = 'round'; ctx.beginPath(); ctx.moveTo(side, u + h - 46); ctx.lineTo(side, u + h - 78); ctx.moveTo(side - 14, u + h - 64); ctx.lineTo(side, u + h - 78); ctx.lineTo(side + 14, u + h - 64); ctx.stroke(); ctx.restore();
}
function backdrop(ctx, t, W, H, top = '#0A0F18', bottom = '#000', stars = 'rgba(190,210,235,.35)') {
  const g = ctx.createLinearGradient(0, 0, 0, H); g.addColorStop(0, top); g.addColorStop(1, bottom); ctx.fillStyle = g; ctx.fillRect(0, 0, W, H);
  if (stars) for (let i = 0; i < 70; i++) { const d = 1 + i % 3; ctx.fillStyle = stars; ctx.fillRect((i * 197.3) % W, (((i * 331.7 - t * 14 * d) % H) + H) % H, d, d); }
}
function orbit(ctx, x, y, r, n, t, color = '#7DB7E8') { for (let i = 0; i < n; i++) { const a = i * Math.PI * 2 / n + t * .9 * (i % 2 ? 1 : -1), R = r * (i % 2 ? 1 : .78), px = x + Math.cos(a) * R, py = y + Math.sin(a) * R * .8; glow(ctx, px, py, 34, color, .6); dot(ctx, px, py, 9, i % 2 ? color : '#fff'); } }
function phone(ctx, x, y, w, h, paint) { box(ctx, x - 12, y - 12, w + 24, h + 24, w * .15, '#2A2B31', '#8E8F98'); ctx.save(); ctx.beginPath(); ctx.roundRect(x, y, w, h, w * .12); ctx.clip(); ctx.fillStyle = '#070B18'; ctx.fillRect(x, y, w, h); if (paint) paint(x, y, w, h); ctx.restore(); }
function eye(ctx, x, y, width, open = 1, t = 0) {
  const c = ctx, s = width / 844, m = c.createLinearGradient(80, 280, 900, 750), k = .5 + .3 * Math.sin(t * .9); open = clamp(open);
  c.save(); c.translate(x, y); c.scale(s, s); c.translate(-502, -517);
  m.addColorStop(0, '#6E6F78'); m.addColorStop(k - .18, '#8E8F98'); m.addColorStop(k, '#FFF'); m.addColorStop(k + .18, '#8E8F98'); m.addColorStop(1, '#5A5B63');
  const shut = (1 - open) * 70;
  if (open > .03) {
    c.save(); c.translate(0, 540); c.scale(1, open); c.translate(0, -540);
    c.beginPath(); c.moveTo(228, 548); c.bezierCurveTo(330, 480, 430, 466, 640, 474); c.lineTo(775, 522); c.bezierCurveTo(690, 620, 600, 658, 510, 660); c.bezierCurveTo(400, 655, 290, 620, 228, 548); c.closePath(); c.fillStyle = '#33343A'; c.fill(); c.clip();
    const g = c.createRadialGradient(511, 517, 40, 511, 517, 146); g.addColorStop(0, '#1B2E42'); g.addColorStop(.45, '#DCE9F5'); g.addColorStop(.8, '#5E9FD6'); g.addColorStop(1, '#0B1A28');
    dot(c, 511, 517, 146, g); c.lineWidth = 2;
    for (let i = 0; i < 90; i++) { const a = i * Math.PI / 45, r = 62 + 14 * Math.sin(i * 7.3); c.strokeStyle = i % 2 ? 'rgba(255,255,255,.35)' : 'rgba(20,60,100,.45)'; c.beginPath(); c.moveTo(511 + Math.cos(a) * r, 517 + Math.sin(a) * r); c.lineTo(511 + Math.cos(a + .04) * 132, 517 + Math.sin(a + .04) * 132); c.stroke(); }
    dot(c, 511, 517, 44 + 4 * Math.sin(t * 2), '#08121C'); glow(c, 511, 517, 34, '#7DB7E8', .95); dot(c, 511, 517, 7); c.restore();
  }
  c.fillStyle = m;
  c.save(); c.translate(0, shut * .6); c.beginPath(); c.moveTo(152, 555); c.quadraticCurveTo(330, 300, 660, 281); c.quadraticCurveTo(390, 330, 152, 555); c.fill();
  c.beginPath(); c.moveTo(336, 451); c.bezierCurveTo(430, 345, 570, 350, 640, 357); c.bezierCurveTo(715, 365, 745, 400, 775, 435); c.lineTo(924, 621); c.bezierCurveTo(830, 545, 740, 490, 650, 448); c.bezierCurveTo(540, 405, 430, 410, 336, 451); c.fill(); c.restore();
  c.save(); c.translate(0, shut); c.beginPath(); c.moveTo(80, 613); c.bezierCurveTo(230, 460, 420, 435, 640, 474); c.bezierCurveTo(440, 465, 280, 490, 80, 613); c.fill(); c.restore();
  c.save(); c.translate(0, -shut * .4); c.beginPath(); c.moveTo(175, 581); c.bezierCurveTo(330, 705, 610, 715, 838, 576); c.bezierCurveTo(700, 690, 500, 745, 312, 750); c.closePath(); c.fill(); c.restore();
  c.restore();
}
const pen = (f) => (...a) => a[0] instanceof CanvasRenderingContext2D ? f(...a) : f(PEN, ...(a[0] == null ? a.slice(1) : a));
scene = pen(scene); text = pen(text); typed = pen(typed); box = pen(box); dot = pen(dot); glow = pen(glow); button = pen(button); chat = pen(chat); backdrop = pen(backdrop); orbit = pen(orbit); phone = pen(phone); eye = pen(eye);
"""

private val FENCE = Regex("^\\s*```[\\w-]*\\s*\\n(.*?)\\n?\\s*```\\s*$", RegexOption.DOT_MATCHES_ALL)
private val AT = Regex("<anonymous>:(\\d+):\\d+")

private fun bare(code: String) = FENCE.find(code)?.groupValues?.get(1) ?: code

/** The film's own code sits in an inner scope, so it may reuse any helper's name. The helpers take one line, which keeps error lines easy to map. */
internal fun filmCode(code: String): String =
    "const draw = (() => { " + KIT.trim().lines().joinToString(" ") { it.trim() } + " const film = (() => {\n" + bare(code) + "\n;return draw; })(); return (c, t, W, H, d) => { END = d; PEN = c; return film(c, t, W, H, d); }; })();"

/** Adds the line of the film's code that failed: models repair a line they can see, and guess at a number. */
internal fun filmError(message: String, code: String): String {
    val lines = bare(code).lines()
    // The browser puts two lines before the code it is given, and the helpers are the first line of that.
    val n = AT.findAll(message).map { it.groupValues[1].toInt() - 3 }.firstOrNull { it in 1..lines.size } ?: return message
    return message.lineSequence().first() + "\nIt failed at line $n of your code: ${lines[n - 1].trim().take(300)}\nFix this and anything like it, and keep the rest as it was."
}
