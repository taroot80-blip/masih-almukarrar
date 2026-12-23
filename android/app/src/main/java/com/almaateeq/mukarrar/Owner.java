package com.almaateeq.mukarrar;

import android.accounts.AccountManager;
import android.app.Activity;
import android.content.Intent;

/**
 * تعرّف التطبيق على مالكه (حساب المطوّر) مرة واحدة، فلا يرى عبارات الاشتراك ويرى «أنت المالك».
 * يختار المالك حسابه من نافذة أندرويد الرسمية لاختيار الحساب، فيقرأ التطبيق اسم الحساب كما يعطيه النظام
 * (بلا إذن GET_ACCOUNTS)، ويحفظ النتيجة على هذا الجهاز وحده. يعمل في نسخة المعاينة ونسخة Google Play معًا.
 */
final class Owner {
    static final String EMAIL = "taroot80@gmail.com";
    static final int REQ = 7311;

    static boolean is(Activity a) { return a.getSharedPreferences("plan", 0).getBoolean("owner", false); }

    static void pick(Activity a) {
        try {
            Intent i = AccountManager.newChooseAccountIntent(null, null, new String[]{"com.google"},
                    null, null, null, null);
            a.startActivityForResult(i, REQ);
        } catch (Exception ignored) { }
    }

    /** يعيد true إن كانت النتيجة لنافذة المالك (ويحفظها إن طابق الحساب). */
    static boolean onResult(Activity a, int code, int result, Intent data, Runnable after) {
        if (code != REQ) return false;
        if (result == Activity.RESULT_OK && data != null) {
            String name = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
            boolean ok = name != null && EMAIL.equalsIgnoreCase(name.trim());
            a.getSharedPreferences("plan", 0).edit().putBoolean("owner", ok).apply();
        }
        if (after != null) after.run();
        return true;
    }
}
