package com.omega.arabify

/**
 * What the app tells the user before it does anything they cannot undo.
 * Kept out of the Compose tree so the wording and the support rule are unit-tested.
 */
internal object HonestyCopy {
    /** True only when one of the app's real localization paths can act on this game. */
    fun isSupported(engine: GameEngine, candidateFiles: List<String>): Boolean =
        engine == GameEngine.ANDROID || engine == GameEngine.UNITY || candidateFiles.isNotEmpty()

    fun unsupportedMessage(engineName: String): String =
        "ARABIFY لا يستطيع تعريب هذه اللعبة حاليًا (المحرك: $engineName). لم نجد ملفات نصوص يمكن تعريبها بأمان، ولن نعدّل أي شيء. " +
            "التعريب يعمل فقط على ألعاب تحمل نصوصها في ملفات لغة قابلة للقراءة، وعلى بعض ألعاب Unity، وعلى نصوص تطبيقات Android العادية. ليست كل لعبة مدعومة."

    /** Shown before localization starts. The original stays installed until the user deletes it. */
    fun startDialog(label: String): String =
        "تم اختيار $label. التعريب ينشئ نسخة جديدة ولا يحذف اللعبة المثبتة الآن. " +
            "لكن تثبيت النسخة المعربة يتطلب لاحقًا حذف اللعبة الأصلية، وحذفها يمسح تقدمك وملفات الحفظ فيها. سنوضح ذلك ونعرض عليك النسخة الاحتياطية قبل أي حذف."

    const val DELETE_WARNING =
        "إزالة اللعبة الأصلية تمسح معها تقدمك وملفات الحفظ. ARABIFY لا يستطيع نسخ ملفات الحفظ احتياطيًا: النسخة الاحتياطية هنا تحفظ ملف اللعبة نفسه فقط حتى تتمكن من استعادة الأصلية، وليس تقدمك. " +
            "إن كانت اللعبة تدعم الحفظ السحابي أو تصدير التقدم من إعداداتها، فافعل ذلك أولًا."

    const val BACKUP_SCOPE =
        "تحفظ هذه النسخة ملف اللعبة (APK وSplit) فقط. لا تشمل تقدمك ولا ملفات الحفظ."

    const val INSTALL_PERMISSION_TITLE = "سيطلب أندرويد إذنًا لتثبيت التطبيق"
    const val INSTALL_PERMISSION_BODY =
        "لأن النسخة المعربة تأتي من ARABIFY وليس من متجر، يطلب أندرويد إذنك قبل أن يسمح لهذا التطبيق بتثبيت تطبيقات. هذا إجراء حماية من النظام وليس خطأ.\n" +
            "ما ستفعله: اضغط «فتح الإعدادات»، ثم فعّل «السماح من هذا المصدر» لتطبيق ARABIFY، ثم ارجع إلى ARABIFY واضغط «تثبيت النسخة المعربة» مرة أخرى. يمكنك إيقاف الإذن بعد التثبيت من نفس الشاشة."
    const val INSTALL_PERMISSION_OPEN = "فتح الإعدادات"
    const val INSTALL_PERMISSION_LATER = "ليس الآن"

    const val COPY_KEPT =
        "قبل الحذف ينسخ ARABIFY ملف اللعبة الأصلية داخل التطبيق ويحتفظ به حتى يتأكد تثبيت النسخة المعربة. إن فشل التثبيت يمكنك إعادة تثبيت الأصلية. هذا لا يشمل تقدمك ولا ملفات الحفظ."
    /** Offered first, for games that can export or cloud-save their own progress. */
    const val EXPORT_FIRST =
        "لو اللعبة بتصدّر تقدمك أو عندها حفظ سحابي، اعمل التصدير الأول من إعدادات اللعبة قبل التثبيت."
    const val ALONGSIDE_EXPLANATION =
        "النسخة العربية بتتثبت كتطبيق مستقل جنب اللعبة الأصلية، والأصلية مش بتتمسح. النسخة العربية بتبدأ من الأول."
    const val ALONGSIDE_CTA = "ثبّت النسخة المعربة جنب الأصلية"
    const val ALONGSIDE_INSTALLED = "النسخة العربية متثبتة جنب الأصلية، والأصلية لسه متثبتة."
    const val COPY_FAILED = "تعذر حفظ نسخة من اللعبة الأصلية، لذلك لم نحذف شيئًا."
    const val RESTORE_ORIGINAL_NOTE =
        "اللعبة الأصلية غير مثبتة الآن، ونسختها محفوظة داخل ARABIFY. يمكنك إعادة تثبيتها. تقدمك وملفات الحفظ لا تعود."
}
