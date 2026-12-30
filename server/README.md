# سيرفر ASTRY

يعطي تطبيق ASTRYcode نموذجاً جاهزاً بدون مفتاح، اسمه **ASTRY Nova 1.0**. يعمل على Cloudflare Workers AI، والنموذج الفعلي هو Gemma 4 من Google.

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/aaii1001001-dot/dhakaa-ai/tree/claude/astrycode-app/server)

النسخة التي يستخدمها التطبيق الآن: `https://astry-server.astry-app.workers.dev`، والرابط محفوظ في `gradle.properties` باسم `astryUrl`.

لنشر نسخة خاصة بك استخدم الزر أعلاه، ثم انسخ رابط السيرفر (ينتهي بـ `workers.dev`) والصقه في التطبيق: الإعدادات ← المزود والمفتاح ← ASTRY Nova 1.0.
لتثبيت الرابط داخل التطبيق نفسه، ابنه مع ‎`-PastryUrl=https://...workers.dev`.

## الإعدادات

في `wrangler.jsonc`، أو من لوحة Cloudflare: السيرفر ← Settings ← Variables. تعديلات اللوحة يستبدلها النشر التالي، فعدّل الملف إذا أردتها دائمة.

| الاسم | الدور |
|---|---|
| `SYSTEM_PROMPT` | شخصية النموذج لكل المستخدمين |
| `MODEL` | النموذج الفعلي |
| `MODEL_NAME` | الاسم الظاهر. إذا غيّرته فغيّر `ASTRY_MODEL` في التطبيق |
| `DEVICE_DAILY` و`IP_DAILY` و`TOTAL_DAILY` | الحد اليومي لكل جهاز، ولكل شبكة، وللجميع. الطلب الكبير يُحسب بأكثر من واحد |

السيرفر لا يحفظ المحادثات. يحفظ عدّاد اليوم فقط، مع بصمة مشفّرة للجهاز والشبكة.

## الاختبار

```sh
npm install && npm test
```
