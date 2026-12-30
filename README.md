# ASTRYcode

تطبيق ذكاء اصطناعي لأندرويد بواجهة سوداء بسيطة، فيه 16 وكيلاً ذكياً ومدير ملفات حقيقي.

- **الوكلاء:** 16 وكيلاً لكل منهم شخصية وتعليمات وأدوات. بعضها مبني على تعليمات Hermes Agent وOpenCode (رخصة MIT). يمكنك تعديلهم أو صنع وكلاء جدد.
- **النماذج الجاهزة:** ASTRY Nova 1.0 للاستخدام اليومي وASTRY Pro 1.0 للكود، بدون مفتاح، عبر سيرفرك على Cloudflare. وتصنع الوكلاء ملفات HTML وفيديو MP4 في السحابة وتعطيك رابطها. طريقة نشره في [`server/`](server/README.md).
- **برومبت النظام:** تكتبه من الإعدادات فيمشي عليه كل الوكلاء والنماذج.
- **نماذج أخرى:** OpenCode Zen وNous وOpenRouter وClaude وOpenAI وGemini وDeepSeek وGroq، أو أي خادم متوافق مع OpenAI. تحتاج إلى مفتاحك الخاص.
- **الملفات:** عبر Storage Access Framework، ضمن المجلدات التي تختارها فقط. الحذف يحتاج موافقتك دائماً.

## البناء

يحتاج JDK 17 أو أحدث وAndroid SDK 36.

```sh
./gradlew :app:testDebugUnitTest   # الاختبارات، وصور الشاشات في app/build/screens
./gradlew :app:assembleRelease
```

لتوقيع نسخة Release أنشئ `keystore.properties` في جذر المشروع (مستثنى من git):

```properties
storeFile=/path/to/astrycode-release.jks
storePassword=...
keyAlias=astrycode
keyPassword=...
```

أو استخدم المتغيرات `ASTRY_STORE_FILE` و`ASTRY_STORE_PASSWORD` و`ASTRY_KEY_ALIAS` و`ASTRY_KEY_PASSWORD`.

## بنية الكود

| المجلد | الدور |
|---|---|
| `llm/` | الاتصال بالنماذج والبث واستدعاء الأدوات |
| `agent/` | الوكلاء وأدواتهم وحلقة التنفيذ |
| `files/` | الوصول إلى الملفات |
| `data/` | المحادثات والإعدادات وتشفير المفاتيح |
| `ui/` | الواجهة (Jetpack Compose) |
| `art/` | مصدر الشعار وشخصيات الوكلاء |
