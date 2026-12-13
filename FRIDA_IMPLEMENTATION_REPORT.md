# تقرير تصحيح Frida Engine — Matheus

## الحالة

تم تصحيح العيوب المتبقية في مسار Gadget والاتصال. المحرك يفصل بين Frida CLI Client و`frida-server` وFrida Gadget، ولا يعتبر وجود executable أو فتح TCP دليلًا كافيًا على الجاهزية.

## الإصلاحات الأخيرة

أصبح أمر Gadget يستخدم عنوان الاتصال مع الهدف الصريح `-n Gadget` ويحمل ملف JavaScript. أوامر Root تستخدم Attach للهدف الجاري وSpawn للهدف المتوقف، مع رفض أي هدف فارغ قبل بناء الأمر.

بعد فتح TCP، يشغل المحرك اختبار مصافحة فعليًا بواسطة Frida CLI نفسه (`-H host:port` مع تعداد/الوصول إلى الهدف و`send('matheus-frida-probe')`). إذا كان المنفذ مفتوحًا لكنه لا يتكلم بروتوكول Frida، تُرفض الجلسة ولا تظهر `READY`.

تم توسيع اكتشاف Gadget ليدعم `libgadget.so` و`libgadget.config.so` و`libfrida-gadget.so`. يقرأ المحرك ABI وملف الإعداد ونوع `interaction` والعنوان والمنفذ، ويتحقق من ABI الجهاز ومن `interaction=listen` قبل محاولة المصافحة. وجود المكتبة وحده لا يجعل الهدف جاهزًا.

تم تحسين تحليل مخرجات CLI ليقبل رسائل JSON الخاصة بـ`send` و`error` و`log`، إضافة إلى الصيغ النصية `message:` و`error:` و`console:` ورسائل attach/spawn/connect والأخطاء النصية. لا تُصنف كل أسطر stdout كأحداث سكربت. تصبح الجلسة `RUNNING` فقط بعد رسالة سكربت فعلية.

## الاختبارات المنفذة

نجح:

```text
:app:testDebugUnitTest
:app:assembleDebug
BUILD SUCCESSFUL
```

وتشمل الاختبارات الحالية إدارة السكربتات، رفض JavaScript غير المتوازن، حفظ واستعادة JSON وHTML، عدم إعلان READY عند غياب Backend، بناء أمر Gadget الذي يحتوي `-n Gadget` وملف السكربت، ورفض الهدف الفارغ.

لم يُنفذ اختبار Instrumentation أو اتصال Frida حي في بيئة البناء الحالية؛ لا يوجد جهاز Android متصل أو Root أو Frida CLI/server/Gadget حقيقي. لذلك لم يتم تحويل اختبار التكامل إلى Mock ولم تُضاف ثنائيات Frida غير مرخصة. اختبار `send()` الحي ونجاح Attach/Gadget ما زال يتطلب جهاز اختبار مملوكًا أو مصرحًا ومجهزًا فعليًا.

## اعتماد Frida على Android

لا يفترض التطبيق أن Termux مرئي تلقائيًا للتطبيق. عميل Frida يجب أن يكون executable متاحًا في مساحة التطبيق الخاصة أو عبر مسار بيئي مصرح به، بينما `frida-server` يحتاج Root ومطابقة إصدار/ABI. لا يضمّن المشروع ثنائيات Frida، ولا يوقع أو يعدل APK تلقائيًا.

## APK

- المسار: `app/build/outputs/apk/debug/app-debug.apk`
- SHA-256: `a8b0adc77e041daae6586f0419fe7561f5ef063b7a6a9034a10bd2899e0fb2ad`
