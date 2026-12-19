# إصلاح انهيار Frida Gadget في عملية `:gadget` — تقرير

## المشكلة كما ظهرت على جهاز آرام (arm64)
بعد عزل Gadget في عملية `:gadget` بقي التطبيق الرئيسي حياً، لكن عملية Gadget
انهارت أصلياً أثناء التحميل. آخر حدث وصل:
`native: JNI loadGadget path=/data/user/0/com.matheus.app/files/frida/local-gadget/libfrida-gadget.so alreadyLoaded=false`
أي أن الموت حدث داخل `dlopen` (منشئ Gadget / بدء تفاعل السكربت) أو مباشرة بعده،
قبل وصول حدث تنفيذ السكربت.

## الجذر المرجح والدليل
ثلاثة عوامل مجتمعة في المسار القديم، كلها أُزيلت:

1. **تحميل كود قابل للتنفيذ من مجلد قابل للكتابة.** كان `prepareEmbeddedGadget`
   ينسخ Gadget المدمج إلى `filesDir/frida/local-gadget` فقط ليضع
   `libfrida-gadget.config.so` بجانبه، ثم يُحمَّل بالـ`dlopen` من هناك.
   هذا بالضبط ما تقيّده سياسات W^X/SELinux الحديثة وفحوص
   writable-executable في Android الحديث (targetSdk 35). المسار الموثق من
   Frida هو العكس: Gadget وإعداده معاً في مجلد مكتبات APK الأصلية
   (`lib/<abi>/libfrida-gadget.so` + `libfrida-gadget.config.so`، والاسم
   `lib*.so` هو ما يجعل مدير الحزم يستخرجهما للقراءة فقط)، ومسار السكربت في
   الإعداد يجوز أن يكون مطلقاً. المرجع: https://frida.re/docs/gadget/
2. **Gadget قديم 16.7.19 بمحاذاة 4KiB.** فحص ELF محلياً: كل `PT_LOAD` في
   النسخ الأربع القديمة `p_align=0x1000`. أجهزة صفحات 16KiB تُجهض في الـlinker
   مع مكتبات كهذه، وخط 16.7.x منتهي الدعم فلا يتلقى إصلاحات Android/ART
   الحديثة. الإصدار الرسمي الحالي 17.32.1 محاذاته `0x4000` على arm64 وx86_64
   (تحقق محلياً بـ`readelf`).
3. **حدث السكربت معتمد على Java bridge.** كان `Matheus.emit` يستدعي
   `Java.perform` + `Java.use('...FridaEventStore')`، فحتى فحص
   `matheus-self-check` البسيط يحتاج تهيئة جسر Java داخل عملية `:gadget`
   بلا Activity — مرشح قوي للانهيار الأصلي مع ART حديث وGadget قديم،
   ومستحيل أصلاً على Frida 17 حيث الجسر غير مضمّن في الـruntime.

فرضيات فُحصت ولم تكن الجذر وحده: `teardown: minimal` هو الافتراضي الموثق
لدورة حياة مرتبطة بالعملية؛ `RTLD_NOW` يُبقى عمداً لأن فشل رمز مفقود يظهر
كـ`dlerror` نظيف بدل انهيار ربط كسول لاحق؛ مسار السكربت المطلق في الإعداد
موثق وصحيح؛ فحص المحاذاة القديم كان يسمح بمرور محاذاة غير قابلة للقراءة
(`alignment == 0`) — أصبح الآن fail-closed.

## المسار الجديد
- Gadget **17.32.1** الرسمي لكل ABI في `jniLibs`، مع بصمات SHA-256 للمستخرج
  والأرشيف في `gadget-manifest.json` وتُتحقق قبل التحميل.
- بجانبه في كل ABI: `libfrida-gadget.config.so` (JSON: تفاعل script،
  `path=/data/user/0/com.matheus.app/files/frida/local-gadget/agent.js`،
  `on_change=reload`، `teardown=minimal`) و
  `libfrida-java-bridge.script.so` (frida-java-bridge 7.1.0 مبني بـ
  `frida-compile -S -c -B iife`).
- `GadgetLoadPlan.choose` (نقي وقابل لاختبار JVM) يختار التحميل من
  `nativeLibraryDir` فقط إذا وُجد Gadget والإعداد المضمّن وكان مسار سكربته
  يطابق `filesDir` لهذا المستخدم فعلياً. عند عدم التطابق (مستخدم ثانوي/
  ملف عمل/تخزين متبنّى) يرجع لنسخة خاصة في `filesDir` بإعداد مولّد للمسار
  الحقيقي، وتُجعل النسخة للقراءة والتنفيذ فقط (0555) قبل `dlopen`.
- الجسر الأصلي يرفض نظيفاً أي مكتبة قابلة للكتابة من العملية، ويتحقق من
  الاسم والمجلد المسموح، ويكتب علامات مراحل أصلية
  (`native:before-dlopen` / `native:after-dlopen` / `native:dlopen-failed`
  مع `dlerror` حرفياً) في `gadget-stage.txt` مع `fsync`.
- `Matheus.emit` يكتب حدث JSONL أصلياً عبر Frida File API إلى
  `events.jsonl` — بلا Java bridge. و`Java` معرّف كسولاً: لا يُقرأ
  frida-java-bridge ولا يُقيَّم إلا عند أول وصول فعلي إلى `Java` من سكربت
  المستخدم.
- تشخيصات مراحل قبل/بعد التحميل (المصدر وسببه، المسارات، ABI، إصدار
  Android، حجم الصفحة، المحاذاة، إصدار Gadget، العملية) في الأحداث وملف
  المرحلة و`exportDiagnostics`. رسالة الانهيار السابق في العملية الرئيسية
  تتضمن الآن آخر مرحلة مسجلة. نتيجة المضيف لا تُعد نجاحاً إلا عند وصول حدث
  السكربت فعلياً (`SCRIPT_RUNNING`).
- مكتبة الجسر `matheus_native` نفسها تُبنى بمحاذاة 16KiB على 64-bit
  (`-Wl,-z,max-page-size=16384`).
- إصدار frida-server المثبّت حُدّث مع Gadget إلى 17.32.1 (أحجام رسمية).

## ما تم اختباره محلياً (لا ادعاء نجاح arm64 فعلي)
- ELF/المحاذاة لكل ABI بـ`readelf`: arm64 وx86_64 ‏`0x4000`، و32-bit ‏`0x1000`.
- بصمات Gadget المستخرجة والأرشيفات مطابقة لما في الكود والـmanifest.
- ترجمة Kotlin لكل ملفات `frida/*` + `FridaEngine.kt` بـkotlinc محلياً: نجحت.
- اختبارات JVM: `GadgetLoadPlanTest` + `OfficialGadgetDownloaderTest` +
  `FridaTargetsAndDownloadTest` = **25 اختباراً ناجحاً** (اختيار المسار،
  رجوع المستخدم الثانوي، fail-closed للمحاذاة، wrapper بلا Java.perform،
  قراءة `p_align`، أصول 17.32.1 الرسمية).
- سكربت الـwrapper المولّد شُغّل في Node مع File stub: كتب حدثي
  `Gadget script entered` و`self-test` في JSONL دون لمس Java، والوصول إلى
  `Java` فشل نظيفاً عند غياب الجسر (كسول فعلاً).
- C++ فُحص تركيبياً بـg++ ‏`-Wall -Wextra -Werror` مع jni.h stub (لا NDK
  محلياً)؛ الترجمة الحقيقية والـAPK على CI.
- اختبار instrumentation حُدّث ليعتمد `ensureReady` (المدمج) ويتحقق من
  حدث السكربت و`SCRIPT_RUNNING` وإعادة التحميل والإيقاف على المحاكي.

## ما يحتاج تجربة آرام على جهازه
1. تثبيت APK الجديد ثم «تحميل وتشغيل Gadget» بسكربت `matheus-self-check`:
   المتوقع وصول حدثي `Gadget script entered` و`self-test` وحالة
   `SCRIPT_RUNNING` دون موت عملية `:gadget`.
2. إن فشل: نسخ التشخيص — سيُظهر `loadPlan` وآخر مرحلة
   (`preflight`/`before-dlopen`/`native:after-dlopen`/`script-event-timeout`)
   و`dlerror` إن وُجد، فيتحدد مكان الموت بدقة بدل التخمين.
3. تجربة سكربت يستخدم `Java.perform` للتأكد من تحميل الجسر الكسول على جهازه.
4. ملاحظة خارج نطاق هذا الجزء: نص واجهة MainActivity ما يزال يذكر
   «الإصدار 16.7.19» — يحتاج تحديثاً من منسّق الدفعة.
