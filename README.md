# Matheus

تطبيق Android لفحص APK وتحليل ديناميكي مصرح به.

## Frida Engine

يفصل التطبيق صراحة بين Frida CLI Client و`frida-server` وFrida Gadget. لا تعني قراءة إصدار العميل أو العثور على ملف تنفيذي أن Backend جاهز. تظهر حالة `READY` فقط بعد توافق الإصدار واتصال TCP فعلي.

مسار Root يتحقق من `su` ونتيجة `id=uid=0`، ثم يستطيع تشغيل `frida-server` على `127.0.0.1:27042` وفحصه قبل إنشاء الجلسة. مسار Gadget يفحص مكتبة Gadget والـABI و`frida-gadget.config` ويختبر العنوان والمنفذ قبل الاتصال. لا يستخدم التطبيق `-U` كطريقة اتصال عامة ولا يخلط بين USB/ADB واتصال TCP.

بعد فتح TCP ينفذ التطبيق مصافحة عبر Frida CLI نفسه، وليس مجرد فحص Socket؛ يستخدم `-n Gadget` لمسار Gadget ويتحقق من الوصول إلى الهدف عبر `send('matheus-frida-probe')`. كما يدعم أسماء Android الشائعة `libgadget.so` و`libgadget.config.so` و`libfrida-gadget.so` ويتحقق من `interaction` وABI والمنفذ.

دورة الجلسة هي `IDLE → CONNECTING → CONNECTED → SCRIPT_LOADING → RUNNING → STOPPING → STOPPED` أو `FAILED`. لا تصبح الجلسة `RUNNING` إلا بعد وصول رسالة Frida فعلية من نوع `send`. تُحفظ الأحداث مع نوعها وتوقيتها ورمز خروج العملية في JSON، ويتوفر تصدير HTML.

## القيود ومتطلبات التشغيل

Android العادي لا يسمح بحقن عملية تطبيق آخر. لتشغيل جلسة حقيقية يلزم جهاز اختبار مملوك أو مصرح به بأحد المسارات التالية:

- Root مصرح به، و`frida-server` متوافق مع Frida CLI Client، ويستجيب على TCP المحلي.
- APK اختباري مملوك مدمج فيه Frida Gadget، مع إعداد config صحيح وABI ومنفذ متاحين.

لا يضمّن المشروع ثنائيات Frida، ولا يعيد توقيع أو يعدل APK للمستخدم، ولا يتجاوز DRM أو يستخرج أسرارًا. عند غياب Backend حقيقي يرفض التطبيق بدء الجلسة بدل عرض نجاح أو أحداث مختلقة.

## البناء والاختبار

```bash
./gradlew testDebugUnitTest assembleDebug
```

ينتج APK التصحيح في `app/build/outputs/apk/debug/app-debug.apk`. تتضمن الاختبارات الحالية التحقق من إدارة السكربتات، صحة JavaScript الأساسية، عدم إعلان READY عند غياب Backend، حفظ الجلسات واستعادتها وتصدير التقارير. اختبار Frida الحي يتطلب جهاز Android فعليًا مجهزًا بـRoot أو Gadget، ولم يكن متاحًا في بيئة البناء الحالية.
