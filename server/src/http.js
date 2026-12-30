export const json = (body, status = 200) => Response.json(body, { status, headers: { "cache-control": "no-store" } });
export const fail = (status, message) => json({ error: { message } }, status);

/** Devices and addresses are stored only in this form. */
export async function hash(text) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(d).slice(0, 12)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
