package com.almaateeq.mukarrar;

import android.app.Activity;
import android.app.AlertDialog;
import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.InstallStateUpdatedListener;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.InstallStatus;
import com.google.android.play.core.install.model.UpdateAvailability;

/**
 * تحديثات Google Play من داخل التطبيق:
 * - مرن (الافتراضي): يُنزَّل التحديث في الخلفية ويُكمل المستخدم استعمال التطبيق، ثم يُسأل عن إعادة التشغيل.
 * - إجباري: حين تُرفع النسخة بأولوية تحديث 4 أو 5 (inAppUpdatePriority في Play)، تُغطّى الشاشة حتى يكتمل التحديث.
 * لا يعمل إلا في نسخة مثبّتة من Google Play؛ وفي غيرها يُتجاهل بصمت.
 */
final class InAppUpdates {
    static final int REQ_UPDATE = 21;
    /** الأولوية من 0 إلى 5 تُحدَّد عند الرفع؛ 4 فما فوق = تحديث ضروري إجباري. */
    static final int FORCED_PRIORITY = 4;

    private final Activity activity;
    private final AppUpdateManager manager;
    private int lastType = -1;
    private boolean askedRestart = false;

    private final InstallStateUpdatedListener listener = state -> {
        if (state.installStatus() == InstallStatus.DOWNLOADED) askRestart();
    };

    InAppUpdates(Activity a) {
        activity = a;
        manager = AppUpdateManagerFactory.create(a);
        manager.registerListener(listener);
    }

    /** يُستدعى عند فتح التطبيق. */
    void check() {
        manager.getAppUpdateInfo().addOnSuccessListener(info -> {
            if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) return;
            boolean forced = info.updatePriority() >= FORCED_PRIORITY;
            if (forced && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) start(info, AppUpdateType.IMMEDIATE);
            else if (info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) start(info, AppUpdateType.FLEXIBLE);
        });
    }

    /** يُستدعى عند العودة إلى التطبيق: يكمل التحديث الإجباري إن قُطع، ويذكّر بتثبيت المرن إن اكتمل تنزيله. */
    void onResume() {
        manager.getAppUpdateInfo().addOnSuccessListener(info -> {
            if (info.installStatus() == InstallStatus.DOWNLOADED) { askRestart(); return; }
            if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
                    && info.updatePriority() >= FORCED_PRIORITY) start(info, AppUpdateType.IMMEDIATE);
        });
    }

    /** يعيد true إذا كانت النتيجة لطلب التحديث. */
    boolean onActivityResult(int code, int result) {
        if (code != REQ_UPDATE) return false;
        // من ألغى التحديث الإجباري يُعرض عليه من جديد، فلا يستعمل التطبيق قبل التحديث.
        if (result != Activity.RESULT_OK && lastType == AppUpdateType.IMMEDIATE) check();
        return true;
    }

    void release() { manager.unregisterListener(listener); }

    private void start(AppUpdateInfo info, int type) {
        try {
            lastType = type;
            manager.startUpdateFlowForResult(info, activity, AppUpdateOptions.newBuilder(type).build(), REQ_UPDATE);
        } catch (Exception ignored) { }
    }

    private void askRestart() {
        if (askedRestart || activity.isFinishing()) return;
        askedRestart = true;
        activity.runOnUiThread(() -> new AlertDialog.Builder(activity)
                .setTitle("تحديث «ماسح المكرر» جاهز")
                .setMessage("نُزِّلت النسخة الجديدة. أعد تشغيل التطبيق الآن لتثبيتها؟")
                .setPositiveButton("إعادة التشغيل", (d, w) -> manager.completeUpdate())
                .setNegativeButton("لاحقًا", (d, w) -> askedRestart = false)
                .setCancelable(true)
                .show());
    }
}
