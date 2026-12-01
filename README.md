# ماسح المكرر

تطبيق خفيف يجد الملفات المكررة في الجهاز كله. الأصل يبقى، وكل المكررات تُؤشَّر ✓ تلقائيًا، ثم تُحذف أو تُنقل إلى مجلد «المكررات» بضغطة.

## البناء: قالب واحد لكل الأنظمة

| المجلد | ما فيه |
|---|---|
| `www/` | الواجهة المشتركة (HTML/CSS/JS) بنمط «تسويق». تعمل كما هي على كل نظام. |
| `android/` | غلاف أندرويد (Java خالص بلا مكتبات) ومحرك المسح `Scanner.java`. |
| `ios/` | غلاف آيفون وآيباد (Swift) ومحرك المسح على مكتبة الصور ومجلدات «الملفات». |
| `tools/` | محرك وهمي لتجربة الواجهة في المتصفح، وبناء APK محلي بلا Gradle. |

### العقد بين الواجهة والمحرك

الواجهة ترسل أوامر JSON عبر `AndroidBridge.post` أو `webkit.messageHandlers.bridge`:

- `{cmd:"ready"}`، `{cmd:"permission"}`، `{cmd:"cancel"}`
- `{cmd:"scan", types:["image","video","audio","other"|"folder"], hidden:bool}`
- `{cmd:"delete"|"move", ids:[…]}`

والمحرك يرد بـ`Bridge.emit(اسم، بيانات)`:

- `caps` `{platform, types, move:"folder"|"album", granted, sd}`
- `progress` `{phase:"list"|"hash", done, total}`
- `result` ثم تجلب الواجهة `api/result` ← `{groups:[{type,size,files:[{id,name,dir,date}]}]}` وأول ملف في كل مجموعة هو الأصل
- `opprogress` `{done,total}`، `done` `{op, failed:[ids], dest?, cancelled?}`، `error` `{msg}`، `cancelled`
- الصور المصغّرة: `api/thumb?id=…&s=…`

لإضافة نظام جديد يكفي غلاف يطبّق هذا العقد.

## المطابقة

حجم متساوٍ، ثم بصمة أول 16 ك.ب، ثم بصمة MD5 للملف كله. لا يُعدّ مكررًا إلا المتطابق حرفيًا.
الأصل: الاسم الخالي من علامات النسخ، ثم الأقدم تاريخًا، ثم الأقصر مسارًا.

## أندرويد

- يمسح الذاكرة الداخلية وكل بطاقة ذاكرة، ما عدا `Android/data` و`Android/obb` ومجلد «المكررات».
- يحتاج إذن «الوصول إلى كل الملفات». **للنشر على Google Play** يلزم تعبئة إقرار هذا الإذن في Play Console.
- البناء: كل دفع إلى `main` يبني `mukarrar.apk` وينشره في الإصدار `latest` (GitHub Actions).
- التوقيع: `android/sideload.p12` للتثبيت المباشر. للرفع إلى المتجر أضف أسرار `KS_B64` و`KS_PASSWORD` (المفتاح `mukarrar-upload.jks`، الاسم `mukarrar`).
- محليًا بـGradle: انسخ `www` إلى `android/app/src/main/assets/www` ثم `gradle :app:assembleRelease`.

## آيفون وآيباد

أبل لا تسمح بمسح الجهاز كله. النسخة تعمل على مكتبة الصور والفيديو، وعلى مجلد تختاره من «الملفات»، و«النقل» يصير ألبومًا باسم «المكررات».

```
brew install xcodegen
cd ios && xcodegen && open Mukarrar.xcodeproj
```

## تجربة الواجهة في المتصفح

شغّل خادمًا على `www/` وحمّل `tools/mock.js` قبل `app.js`.

---
حركات الواجهة مستوحاة من UI Moments (guanmo-ai، رخصة MIT). خط تجوال برخصة OFL.
