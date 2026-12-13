# Matheus

تطبيق Android لفحص APK وتحليل ديناميكي مصرح به.

## MATHEUS 2.0 Intelligence Core

تحتوي النسخة الحالية على نواة موحدة للأدلة والنتائج، ومحركات مستقلة لفحص APK وDEX وELF، مؤشرات Crypto، اكتشاف API الثابت، تحليل Network metadata، فحص JSON/XML والملفات، ومستودع تقارير JSON. ترتبط النتائج بالمصدر ودرجة الثقة؛ وجود اسم خوارزمية أو URL لا يُعامل وحده كإثبات لسلوك أمني.

المحركات الجديدة التي تعمل offline قابلة لاختبارات JVM. أما VpnService الفعلي وSQLite/Keystore الخاص بـAndroid ومراقبة Crypto عبر Frida فتحتاج طبقات Android/instrumentation وجهاز اختبار؛ لا تُعرض كميزات مكتملة قبل اختبارها فعليًا. التفاصيل موجودة في `MATHEUS_2_IMPLEMENTATION_REPORT.md`.

## Frida Engine

يفصل التطبيق بين Frida CLI Client و`frida-server` وFrida Gadget. لا تعني قراءة إصدار العميل أو العثور على ملف تنفيذي أو فتح TCP أن Backend جاهز. تظهر `BACKEND_VERIFIED` فقط بعد تشغيل أداة Frida الفعلية `frida-ps` بنجاح عبر endpoint؛ ولا يُستخدم Spawn للتحقق من جاهزية الخادم.

يعرض Runtime حالات مستقلة مثل `CLIENT_MISSING` و`SERVER_MISSING` و`SERVER_REACHABLE_UNVERIFIED` و`VERSION_MISMATCH` و`CONNECTION_FAILED` و`BACKEND_VERIFIED`. عدم وجود هدف لا يُعرض كجلسة جاهزة؛ التحقق من الهدف الجاري يتم عبر تعداد عمليات Frida، بينما Spawn يحدث مرة واحدة فقط عند بدء جلسة حقيقية.

من شاشة Frida يمكن استيراد Client وServer عبر Android Storage Access Framework. ينسخ التطبيق الملف إلى مساحة التطبيق، يمنحه صلاحية التنفيذ، ويتطلب أن يعرض إصدار Frida صالحًا. لا يفترض أن Termux مرئي تلقائيًا، ولا ينزّل أو يضمّن ثنائيات غير موثوقة.

يفصل فحص Gadget بين المكتبة التنفيذية وملف الإعداد، ويدعم `libfrida-gadget.so` و`libgadget.so` وأسماء الإعدادات الشائعة. يُحلّل JSON المتداخل `interaction.type/address/port`، ويتحقق من ABI، ويميز بين العثور على المكتبة، العثور على الإعداد، صلاحية الإعداد، الوصول إلى endpoint، والتحقق من بروتوكول Frida. إعداد `connect` لا يُعامل كـ endpoint `listen` قابل للاتصال من Matheus.

دورة الجلسة صريحة: `IDLE → ATTACHED` أو `SPAWNING → CONNECTED → SCRIPT_LOADING → RUNNING → STOPPING → STOPPED` أو `FAILED`. تُقرأ stdout وstderr بشكل منفصل، ولا تُعد أسطر التشغيل العادية أحداث `send`، وتُحفظ الأحداث ورمز الخروج في JSON مع تصدير HTML.

## القيود ومتطلبات التشغيل

Android العادي لا يسمح بحقن عملية تطبيق آخر. لتشغيل جلسة حقيقية يلزم جهاز اختبار مملوك أو مصرح به بأحد المسارات التالية:

- Root مصرح به، و`frida-server` متوافق مع Frida CLI Client وABI، ويستجيب على TCP المحلي.
- APK اختباري مملوك مدمج فيه Frida Gadget، مع إعداد JSON صحيح وABI ومنفذ متاحين.

لا يضمّن المشروع ثنائيات Frida، ولا يعيد توقيع أو يعدل APK للمستخدم، ولا يتجاوز DRM أو يستخرج أسرارًا. عند غياب Backend حقيقي يرفض التطبيق بدء الجلسة بدل عرض نجاح أو أحداث مختلقة.

## البناء والاختبار

```bash
gradle --no-daemon testDebugUnitTest assembleDebug
```

تُشغّل GitHub Actions اختبارات الوحدة قبل `assembleDebug`، ثم تنشئ SHA-256 وترفع APK وبصمته فقط بعد نجاح الاختبارات والبناء. اختبار Frida الحي يتطلب جهاز Android فعليًا مجهزًا بـRoot أو Gadget؛ لا تُعد اختبارات الوحدة المحاكية دليلًا على اتصال حي.


## Web & API Intelligence

تتضمن النسخة الحالية ماسحاً محلياً لمرشحات الأسرار داخل APK/ZIP وملفات JavaScript وHTML وJSON وملفات الإعداد التي يختارها المستخدم. لا يحفظ الماسح قيم الأسرار الأصلية ولا يتحقق من صلاحيتها؛ وتُعرض النتائج كمرشحات تحتاج مراجعة.

يتضمن HTTP Workbench عميلاً لطلبات HTTPS التي ينشئها Matheus إلى مضيف محدد يطابق نطاق الاختبار، مع حدود للحجم والمهلة وتعطيل التحويل التلقائي وإخفاء القيم الحساسة. كما يمكن استيراد HAR من Proxy أو أدوات المطور لمراجعة طلبات واستجابات جُمعت في بيئة اختبار.

هذا الإصدار لا يوفّر اعتراضاً شفافاً لحركة تطبيقات أخرى ولا VPNService ولا MITM عامّاً ولا تجاوز Certificate Pinning. لا تُعتبر نتائج الاكتشاف تحققاً من صلاحية المفاتيح.
