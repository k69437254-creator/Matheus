# MATHEUS 2.0 — تقرير التدقيق والتنفيذ

## حالة المستودع عند بدء التدقيق

في 13 ديسمبر 2026 جرى جلب `main` من المستودع الأصلي والتحقق من HEAD. كان HEAD هو `da511fa6c36be7fa77b50c6cf6e9db99b3c1fe32`، وهو نفسه آخر SHA الوارد في الطلب؛ لم توجد commits أحدث أو تغييرات بعده. كان أحدث GitHub Actions run هو `49072346634` على SHA نفسه وانتهى بنجاح، كما نجح `testDebugUnitTest` و`assembleDebug` وفق سجل الخطوات.

لم يرفع ذلك التشغيل ملفات JUnit XML أو ملخصاً قابلاً لاستخراج عدد الاختبارات منه؛ لذلك لا يُعاد اعتماد أعداد الاختبارات القديمة الواردة في تقارير سابقة بوصفها نتيجة CI مثبتة. الـArtifact القديم احتوى APK وSHA-256 والتقرير فقط. لا توجد في ذلك التشغيل أدلة على اختبار Android حقيقي أو Frida/Network backend حي.

## التدقيق والإصلاحات

- **Crypto Lab:** أزيل الربط الخاطئ بين `MessageDigest` العام وMD5. أضيف تمييز مستقل لـMD5 وSHA-1 وSHA-256، وفصل AES/GCM عن AES/ECB، وتحسين قرائن DES/3DES/DESede بالسياق. Android Keystore يظهر كمعلومة محايدة لا كإثبات أمن أو ضعف. لكل نتيجة Evidence بالمصدر والثقة، مع حد قراءة لكل DEX وتحذير عند الاقتصاص، ومع دعم ملفات DEX المتعددة.
- **Network Engine:** تحولت قراءة البايتات إلى unsigned، وأضيفت صحة IPv4/IHL/Total Length وحدود الحزمة. عولجت fragmentation بحيث لا تُقرأ المنافذ من fragment غير أول، وأضيف تحقق TCP Data Offset وUDP Length. يعرض IPv6 كغير مدعوم بوضوح. مجمّع التدفقات يدمج الاتجاهين للـ5-tuple مع عدادات inbound/outbound وحد أقصى للتدفقات. هذا parser لحزم يزوده بها المستدعي، وليس التقاطاً حياً أو VPNService.
- **Storage Inspector:** صار JSON يمر عبر parser مع رفض المستند التالف والبيانات الزائدة ودعم الجذر object/array/scalar. أُمن XML ضد DOCTYPE وXXE وexternal entities. تُكتشف SQLite من ترويسة الملف وتُعلن `SQLITE_DETECTED` دون ادعاء تحليلها؛ الامتداد وحده لا يكفي. توجد حدود قراءة فعلية وحالات واضحة للملفات التالفة وغير المقروءة.
- **Evidence Repository:** صار المخطط versioned (الإصدار 2 مع قراءة بيانات الإصدار 1)، والحفظ يستخدم ملفاً مؤقتاً في المجلد نفسه ومزامنة ثم `ATOMIC_MOVE` والتحقق من البايتات. تُحفظ روابط Findings إلى Evidence، وremediation، وdetails، ووقت جمع الدليل، وتُستعاد الحقول كاملة. تُرفض التقارير ذات الروابط المكسورة أو الحجم غير المقبول، ويُتجاوز التقرير التالف مع تحذير دون إسقاط بقية التقارير.
- **AnalysisCoordinator:** يجمع SHA-256 والجلسة وتشغيل APK/Crypto/API على APK فقط، أو Storage على ملف عام؛ ويسجل `SKIPPED` صراحةً لكل محرك غير ملائم أو لم يبدأ بسبب الإلغاء. يبلغ عن Frida وNetwork كـ`UNAVAILABLE` لعدم وجود backend حي متحقق، ويتابع الفشل لكل محرك، ويتحقق من روابط evidence، ويحفظ الجلسة وينتج `UnifiedAnalysisReport` مع تقدم ونتيجة مستقلة لمحرك `EVIDENCE` (`EXECUTED` أو `FAILED`).
- **واجهة Android:** أُخرج تحليل APK من Main Thread إلى `Dispatchers.IO`، مع إلغاء وتقدم بين المحركات وحالة منفصلة لكل محرك وإحصاء findings/evidence/warnings، مع الاحتفاظ بالنتيجة السابقة عند بدء الفحص. حُذفت الملفات المؤقتة في `finally`.
- **GitHub Actions:** الاختبارات تسبق البناء كما كان مطلوباً. أضيف جمع عدد الاختبارات من JUnit XML الناتج فعلياً، ورفع XML والملخص حتى عند فشل الاختبارات، وإرفاق تقارير الاختبار وSHA و`SOURCE_COMMIT.txt` مع Artifact APK. SHA المصدر هو commit الذي تعمل عليه عملية checkout نفسها.

## تغطية الاختبارات المضافة

أضيفت اختبارات JVM اصطناعية تشمل: مراجع تشفير سالبة وإيجابية، SHA-1/SHA-256، AES/GCM، DES context وحد DEX؛ حزم IPv4 صحيحة وتالفة، fragments، IPv6 unsupported، اتجاهي التدفق وحد الذاكرة؛ JSON وXML/XXE وSQLite والتجاوز؛ round-trip لجميع الحقول واستعادة ملف تالف؛ ودورة APK متعددة DEX مع مكتبة ELF صالحة وغير صالحة وموارد ومؤشرات API عبر المنسق والمستودع، إضافة إلى حالات `SKIPPED` للمصادر غير الملائمة والإلغاء ونتيجة حفظ الأدلة.

أعداد الاختبارات ونتيجة البناء لهذا التغيير تُستخرج من GitHub Actions وملفات JUnit المرفوعة بعد تشغيل الـcommit النهائي؛ ولا تسجل هنا أعداداً يدوية. تصنيفها هو JVM Unit/Integration tests وليست Instrumentation أو Live Device tests.

## ما لم يثبت أو بقي غير منفذ

- لم يجر اختبار Instrumentation على جهاز Android فعلي، ولم يتوفر جهاز Android متصل أو Root/Gadget أو frida-server لاختبار Frida حي.
- لا يوجد التقاط شبكة حي أو `VpnService` أو اعتراض/فك HTTPS؛ Network Engine يحلل فقط الحزم المقدمة إليه.
- لا يوجد Android SQLite adapter في هذا التغيير؛ الترويسة تُكتشف فقط ولا تُحلل قاعدة البيانات.
- لم تُنفذ مرحلة Web & API Intelligence الإضافية؛ تظل مؤجلة إلى ما بعد اجتياز التصحيحات والتحقق من CI.
- لم تُعد كتابة Frida Engine؛ التعديل لم يمس تنفيذ Frida. لا تستنتج من اختبار JVM وجود Backend متحقق على جهاز حقيقي.

## أدلة النشر

سيكون SHA النهائي ونتيجة الاختبارات ورابط Workflow وArtifact وبصمة APK النهائية موثقة في نتيجة التسليم بعد انتهاء GitHub Actions للـcommit الذي يحتوي هذه التغييرات. يُحسب SHA-256 المطلوب مباشرة من APK المنزّل، ويُقارن مع ملف البصمة المرفق.


## Web & API Intelligence — Phase 1

- Local Secret Discovery scans user-selected APK/ZIP, DEX, JavaScript, HTML, JSON, configuration and source files with archive-entry, byte and finding limits.
- Findings retain only classification, source, line, confidence and a one-way fingerprint. Raw credential values are not persisted or displayed.
- HTTP Workbench issues scoped HTTPS requests created by Matheus to an exact host allowlist. Redirect following is disabled and sensitive headers/body fields are redacted in the preview.
- HAR import displays captured request/response records with common credential redaction and input-size/count limits.
- This is not transparent interception of other apps. VPN capture, general MITM, HTTPS decryption and pinning tests remain unimplemented and unclaimed.
