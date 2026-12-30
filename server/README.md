# سيرفر ASTRY

يعطي تطبيق ASTRYcode نموذجين جاهزين بدون مفتاح، وملفات سحابية، ورندر فيديو. يعمل كله على Cloudflare.

| الاسم | النموذج الفعلي | يناسب |
|---|---|---|
| **ASTRY Nova 1.0** | Gemma 4 26B من Google | الاستخدام اليومي |
| **ASTRY Pro 1.0** | GPT-OSS 120B من OpenAI | الكود والمهام الصعبة. يستهلك الحصة أسرع 3 مرات |

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/aaii1001001-dot/dhakaa-ai/tree/claude/astrycode-app/server)

النسخة التي يستخدمها التطبيق الآن: `https://astry-server.astry-app.workers.dev`، والرابط محفوظ في `gradle.properties` باسم `astryUrl`.

لنشر نسخة خاصة بك استخدم الزر أعلاه، ثم انسخ رابط السيرفر (ينتهي بـ `workers.dev`) والصقه في التطبيق: الإعدادات ← المزود والمفتاح ← ASTRY.
لتثبيت الرابط داخل التطبيق نفسه، ابنه مع ‎`-PastryUrl=https://...workers.dev`.

## الإعدادات

في `wrangler.jsonc`، أو من لوحة Cloudflare: السيرفر ← Settings ← Variables. تعديلات اللوحة يستبدلها النشر التالي، فعدّل الملف إذا أردتها دائمة.

| الاسم | الدور |
|---|---|
| `SYSTEM_PROMPT` | شخصية النماذج لكل المستخدمين. `{name}` و`{base}` يُستبدلان باسم النموذج وأصله |
| `MODEL` و`PRO_MODEL` | النموذج الفعلي |
| `MODEL_BASE` و`PRO_BASE` | وصف النموذج الفعلي، ليجيب بصدق إذا سُئل |
| `MODEL_NAME` و`PRO_NAME` | الاسم الظاهر. إذا غيّرت الأول فغيّر `ASTRY_MODEL` في التطبيق |
| `DEVICE_DAILY` و`IP_DAILY` و`TOTAL_DAILY` | الحد اليومي لكل جهاز، ولكل شبكة، وللجميع. الطلب الكبير يُحسب بأكثر من واحد |
| `FILES_DEVICE_DAILY` و`FILES_DAILY` | حفظ الملفات السحابية وتعديلها، لكل جهاز وللجميع |
| `VIDEO_DEVICE_DAILY` و`VIDEO_DAILY` | الفيديوهات، لكل جهاز وللجميع. الخطة المجانية تعطي 10 دقائق رندر يومياً |
| `REVIEW_DEVICE_DAILY` و`REVIEW_DAILY` | مراجعات الصفحات والفيديوهات، لكل جهاز وللجميع |

السيرفر لا يحفظ المحادثات. يحفظ عدّاد اليوم مع بصمة مشفّرة للجهاز والشبكة، والملفات التي تطلب صنعها.

## الملفات والفيديو

- `POST /v1/files` يحفظ ملفاً نصياً (`html` أو `css` أو `js` أو `json` أو `svg` أو `md` أو `txt` أو `csv`) حتى 2 ميجابايت، أو يستبدله إذا أُرسل `id`. القراءة والتعديل للجهاز الذي صنعه فقط.
- `POST /v1/video` يرسم مشهداً مكتوباً بـ JavaScript إطاراً إطاراً في متصفح سحابي، ويرجع MP4 بدون صوت: حتى 20 ثانية و1280 بكسل و30 إطاراً.
- `POST /v1/review` يفتح الصفحة بمقاس الجوال، أو يأخذ ست لقطات من الفيديو، ويرجع عيوبه: قياسات (تباين، خروج عن الشاشة، أخطاء JavaScript) وما يراه نموذج الصور. لصاحب الملف فقط.
- `GET /f/<id>/<name>` رابط الملف. لا يمكن تخمينه، لكن أي شخص يملكه يفتحه. يُحذف الملف بعد 30 يوماً من آخر تعديل.
- ترميز الفيديو: [h264-mp4-encoder](https://github.com/TrevorSundberg/h264-mp4-encoder) (MIT)، يُحمَّل من jsDelivr مع التحقق من بصمته.

## الاختبار

```sh
npm install && npm test
```
