# سُفرة — تطبيق أندرويد

- Application id: `com.esamkarm.sofra`
- يفتح سُفرة عبر الرابط الثابت `https://links.esamkarm.workers.dev/sofra`.
- تسجيل الدخول مرة واحدة: رمز الجهاز يُحفظ في التطبيق.
- يُبنى تلقائياً على GitHub Actions عند كل رفع إلى `main` (Actions → Build Sofra APK → Artifacts).
- لإصدار جديد: ارفع `versionCode` و`versionName` في `app/build.gradle`.
- تنبيه: `app/sofra-release.jks` هو مفتاح التوقيع. احتفظ بنسخة منه، فبدونه لا يمكن تحديث التطبيق فوق النسخة المثبتة. اجعل المستودع Private.
