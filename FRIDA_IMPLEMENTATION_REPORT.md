# تقرير إصلاح Frida Engine — Matheus

## النتيجة

أُصلحت المعمارية بحيث لا تختلط مكونات Frida ولا تتحول عملية `ProcessBuilder` وحدها إلى جلسة ناجحة. صار المحرك يميز بين Frida CLI Client وfrida-server وFrida Gadget، ولا يعرض `READY` إلا بعد التحقق من Backend متصل فعليًا عبر TCP.

## ما تم إصلاحه

`RuntimeManager` يبحث عن Frida CLI فقط كعميل، ويبحث عن `frida-server` منفصلًا. يتحقق من الإصدارين والتوافق، ويتحقق من `su` ونتيجة `id` قبل اعتبار Root متاحًا. عند وجود خادم Root مصرح به، يستطيع تشغيل `frida-server` على `127.0.0.1:27042` ثم يفحص المنفذ قبل السماح بالجلسة، ويوقف العملية التي بدأها عند إيقاف المحرك.

أُزيل استخدام `-U` كمسار اتصال عام داخل التطبيق. جلسة Root تستخدم `-H 127.0.0.1:27042`، وجلسة Gadget تستخدم عنوان ومنفذ الإعداد المقروء من Gadget، ولا يُسمح بالمسار إذا لم ينجح فحص TCP. وجود ملف تنفيذي أو مكتبة `.so` أو إصدار وحده لا يكفي.

يقرأ `TargetManager` مكتبة Gadget والـABI وملف `frida-gadget.config` إن كان ضمن APK، ويستخرج العنوان والمنفذ عند وجودهما. عدم وجود إعداد قابل للقراءة أو عدم استجابة المنفذ يظهر كفشل واضح، وليس كهدف جاهز.

أصبحت دورة حياة الجلسة صريحة: `IDLE → CONNECTING → CONNECTED → SCRIPT_LOADING → RUNNING → STOPPING → STOPPED` مع `FAILED` عند فشل الاتصال أو العملية. لا تصبح الجلسة `RUNNING` إلا عند استقبال رسالة Frida من نوع `send`، ولا تُصنف كل أسطر stdout كأحداث سكربت؛ رسائل Frida JSON تُصنف إلى message/error/console، والأسطر الأخرى runtime.

أُضيفت صلاحية `INTERNET` لاتصالات TCP، كما عُدلت الواجهة لتعرض حالة Backend وحالة الجلسة بدل Boolean مضلل.

## الاختبارات

نجح البناء والاختبارات:

```text
:app:testDebugUnitTest
:app:assembleDebug
BUILD SUCCESSFUL
```

تغطي اختبارات الوحدة حفظ وتحميل وحذف JavaScript، رفض JavaScript غير المتوازن، حفظ واستعادة جلسة كاملة مع Backend والحالة ورمز الخروج، تصدير HTML، وعدم إعلان `READY` عند غياب Client/Backend.

لم يُنفذ اختبار Android Instrumentation أو سيناريو Frida حي في هذا الـsandbox، لأن البيئة لا تحتوي جهاز Android متصلًا أو Root أو Frida CLI/server/Gadget فعليًا. لذلك لم يتم استبدال الاختبار الحقيقي بـMock ولم تُضاف ثنائيات Frida إلى المستودع. يلزم جهاز اختبار مملوك أو مصرح به لتشغيل السيناريو: تطبيق Gadget مهيأ أو frida-server متوافق، ثم تشغيل `send()` واستقبالها والتحقق من التقرير.

## القيود الصريحة

- Android العادي لا يسمح بحقن عملية تطبيق آخر؛ يلزم Root مع frida-server أو APK اختباري مملوك مدمج فيه Gadget.
- اكتشاف Gadget من APK لا يثبت قابلية الاتصال؛ يجب أن يكون config والـABI والمنفذ صحيحين وأن يستجيب الطرف الآخر.
- التطبيق لا يوقع أو يعدل APK للمستخدم ولا يتجاوز DRM أو يستخرج أسرارًا.
- لا يتوفر مسار USB/ADB عام داخل التطبيق؛ الاتصال المدعوم في هذه المعمارية هو TCP المحلي لخادم Root أو TCP الخاص بـGadget.

## الملفات الرئيسية

- `app/src/main/java/com/matheus/app/FridaEngine.kt`
- `app/src/main/java/com/matheus/app/MainActivity.kt`
- `app/src/test/java/com/matheus/app/FridaEngineTest.kt`
- `app/src/main/AndroidManifest.xml`
- `README.md`

## APK الجديد

- المسار المحلي: `app/build/outputs/apk/debug/app-debug.apk`
- SHA-256: `64c81c536d91467c202f00796f3fe9a4cfcf3de048f5e314b1640310df171155`
