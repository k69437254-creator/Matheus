# Matheus

تطبيق Android لفحص APK وتحليل ديناميكي مصرح به.

## MATHEUS 2.0 Intelligence Core

تحتوي النسخة الحالية على نواة موحدة للأدلة والنتائج، ومحركات مستقلة لفحص APK وDEX وELF، مؤشرات Crypto، اكتشاف API الثابت، تحليل Network metadata، فحص JSON/XML والملفات، ومستودع تقارير JSON. ترتبط النتائج بالمصدر ودرجة الثقة؛ وجود اسم خوارزمية أو URL لا يُعامل وحده كإثبات لسلوك أمني.

المحركات الجديدة التي تعمل offline قابلة لاختبارات JVM. أما VpnService الفعلي وSQLite/Keystore الخاص بـAndroid ومراقبة Crypto عبر Frida فتحتاج طبقات Android/instrumentation وجهاز اختبار؛ لا تُعرض كميزات مكتملة قبل اختبارها فعليًا. التفاصيل موجودة في `MATHEUS_2_IMPLEMENTATION_REPORT.md`.

### مساحة APK المحلية

استيراد APK من منتقي ملفات Android يحفظ نسخة أصلية في مساحة Matheus الخاصة قبل التحليل. تتحقق طبقة Workspace من ZIP ووجود `AndroidManifest.xml`، وتدعم البصمة SHA-256 وإزالة التكرار وقائمة المشاريع والتصدير والحذف من داخل التطبيق. الحدود الافتراضية 512 MiB للملف و2 GiB للمخزن، ولا تُطلب صلاحية تخزين عامة.

## Frida Engine — embedded self-instrumentation phase

شاشة Frida الأساسية تعمل الآن دون Termux: تحتوي الحزمة على Frida Gadget 16.7.19 لأربع ABI، ويستخدم `LocalGadgetRuntime` التحقق من SHA-256 وABI، ثم يهيّئ Gadget لتحميل JavaScript داخل **عملية Matheus نفسها**. يربط `NativeGadgetBridge` عبر JNI/C++ محمّل Gadget في مساحة التطبيق، وتُحفظ السكربتات والأحداث في مخزن خاص محدود الحجم. يدعم السكربت `Matheus.emit(kind, message)` و`Matheus.track(handle)`؛ ويحوّل زر الإيقاف المحرك إلى سكربت خامل، بينما تبقى المكتبة محمّلة حتى إنهاء عملية Matheus لتجنب `dlclose` غير الآمن.

هذه المرحلة لا تحقن تطبيقات أخرى ولا تتجاوز Sandbox أو قيود Android. تحليل تطبيق خارجي ما زال يتطلب Root وبيئة اختبار مصرحاً بها، أو Gadget مدمجاً في APK يحق للمستخدم تعديله. المحرك الداخلي هنا instrumented self-analysis داخل Matheus فقط. تفاصيل نسخة Frida وترخيصها وبصماتها في `FRIDA-GADGET-NOTICE.md` و`app/src/main/assets/frida/gadget-manifest.json`.

اختبار `LocalGadgetInstrumentationTest` يحمّل المكتبة الأصلية ويشغّل سكربتاً ثم ينتظر وصول event إلى مخزن التطبيق على Android Emulator أو جهاز. اختبارات JVM وحدها لا تثبت تحميل Gadget. لا يوجد جهاز Android فعلي متاح في بيئة التطوير هذه؛ لذلك يجب الإبلاغ عن emulator test منفصلاً عن real-device test.

## البناء والاختبار

```bash
gradle --no-daemon testDebugUnitTest assembleDebug
# على Emulator/جهاز متصل، بعد تثبيت Android NDK 27.2.12479018 وCMake 3.22.1:
gradle --no-daemon connectedDebugAndroidTest
```

GitHub Actions تبني APK، تشغّل JVM tests، ثم تشغّل اختبار Frida Gadget instrumentation على Android Emulator x86_64. نجاح هذا المسار لا يُعرض كاختبار على هاتف فعلي.

## Web & API Intelligence

تتضمن النسخة الحالية ماسحاً محلياً لمرشحات الأسرار داخل APK/ZIP وملفات JavaScript وHTML وJSON وملفات الإعداد التي يختارها المستخدم. لا يحفظ الماسح قيم الأسرار الأصلية ولا يتحقق من صلاحيتها؛ وتُعرض النتائج كمرشحات تحتاج مراجعة.

يتضمن HTTP Workbench عميلاً لطلبات HTTPS التي ينشئها Matheus إلى مضيف محدد يطابق نطاق الاختبار، مع حدود للحجم والمهلة وتعطيل التحويل التلقائي وإخفاء القيم الحساسة. كما يمكن استيراد HAR من Proxy أو أدوات المطور لمراجعة طلبات واستجابات جُمعت في بيئة اختبار.

هذا الإصدار لا يوفّر اعتراضاً شفافاً لحركة تطبيقات أخرى ولا VPNService ولا MITM عامّاً ولا تجاوز Certificate Pinning. لا تُعتبر نتائج الاكتشاف تحققاً من صلاحية المفاتيح.
