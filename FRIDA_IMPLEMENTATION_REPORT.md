# تقرير تنفيذ Frida Engine — Matheus

## النتيجة

تم تحويل قسم Frida من رسالة شكلية إلى تكامل برمجي حقيقي محافظ. التطبيق لا يضع بيانات أو أحداثًا وهمية: حالة المحرك والاتصال والجلسة تعتمد على اكتشاف executable وتشغيل عملية Frida فعلية.

## الوظائف المنفذة

- `RuntimeManager`: فحص Frida CLI/Server، قراءة الإصدار، حالات `READY` و`MISSING` و`INCOMPATIBLE` و`ERROR`، ورسائل تشخيص عربية.
- `TargetManager`: قراءة التطبيقات المثبتة القابلة للتشغيل، اسم التطبيق والحزمة، حالة التشغيل الفعلية عبر `pidof`، وعلامة Gadget عند العثور على `frida-gadget*.so` داخل APK.
- `ScriptManager`: إنشاء وحفظ وتحميل وحذف ملفات JavaScript في مساحة التطبيق الخاصة.
- `FridaSession`: تشغيل أمر Frida فعلي، التقاط stdout/stderr، تحويل السطور إلى أحداث زمنية، وإيقاف العملية.
- `SessionManager`: حفظ واستعادة JSON وتوليد تقرير HTML.
- واجهة عربية متجاوبة: حالة المحرك، الأهداف، محرر السكربت، تشغيل/إيقاف، سجل مباشر، ورسائل فشل صريحة.
- أضيفت صلاحية `QUERY_ALL_PACKAGES` اللازمة لاكتشاف التطبيقات على Android الحديث.

## الاختبارات

نجح الأمر:

```text
:app:testDebugUnitTest
:app:assembleDebug
BUILD SUCCESSFUL
```

الاختبارات الحالية تتحقق فعليًا من:

- حفظ وتحميل وحذف JavaScript.
- حفظ واستعادة جلسة وأحداثها من JSON.
- تصدير تقرير HTML.
- فحص سلامة الفرق عبر `git diff --check`.

لم يُجرَ اختبار Instrumentation أو جلسة Frida حيّة في هذا الـsandbox لعدم توفر جهاز Android متصل أو Root أو Frida Runtime. لذلك لا أدعي نجاح استقبال حدث من هدف حقيقي هنا.

## المتطلبات والقيود

- Android العادي لا يسمح بحقن عملية تطبيق آخر. يلزم Root مع `frida-server` أو APK اختباري مملوك مدمج فيه Gadget.
- وجود Gadget داخل APK لا يثبت قابلية الاتصال؛ يجب أن يكون Gadget مهيأً ومتوافق ABI ويستمع بطريقة تسمح بالاتصال.
- لا تُضمَّن ثنائيات Frida الأصلية تلقائيًا ولا تتم إعادة توقيع أو تعديل APK للمستخدم.
- يلزم توفر Frida CLI قابل للتنفيذ للتشغيل من داخل التطبيق، أو تهيئة بيئة اختبار توفر قناة Frida فعلية. عند غيابه تظهر حالة Missing ولا تُنشأ جلسة.
- لا يتجاوز التطبيق DRM أو حماية تطبيقات الغير ولا يستخرج أسرارًا أو بيانات اعتماد.

## الملفات الرئيسية

- `app/src/main/java/com/matheus/app/FridaEngine.kt`
- `app/src/main/java/com/matheus/app/MainActivity.kt`
- `app/src/test/java/com/matheus/app/FridaEngineTest.kt`
- `app/src/main/AndroidManifest.xml`
- `app/build.gradle.kts`
- `README.md`

## APK

- المسار المحلي: `app/build/outputs/apk/debug/app-debug.apk`
- SHA-256: `fbd638bc9e9f0f9eda33109e9eca3466a053f5412e57ef5be30b4ab670c9d28d`
