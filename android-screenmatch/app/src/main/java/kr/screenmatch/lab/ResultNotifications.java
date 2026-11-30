package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.os.Build;

/** Every completed scan updates a single, deliberately silent result notification. */
public final class ResultNotifications {
    public static final String CHANNEL = "scan_results_silent_v1";
    public static final int ID = 22;
    public static void post(Context context, ScanState.Snapshot result) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "검사 결과 · 무음", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("의심·일치·보류 결과를 소리와 진동 없이 표시합니다.");
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setShowBadge(true);
        manager.createNotificationChannel(channel);
        DomainRules.Assessment assessment = ResultAssessment.assess(result, AppSettings.threshold(context), null);
        ResultPopup.show(context, result, assessment);
        if (!manager.areNotificationsEnabled()) return;
        Intent open = new Intent(context, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("show_result", true);
        PendingIntent content = PendingIntent.getActivity(context, 22, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ResultAssessment.notificationTitle(assessment))
            .setContentText(ResultAssessment.notificationText(result, assessment))
            .setStyle(new Notification.BigTextStyle().bigText(ResultAssessment.notificationText(result, assessment)))
            .setContentIntent(content).setAutoCancel(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS).setVisibility(Notification.VISIBILITY_PRIVATE);
        if (Build.VERSION.SDK_INT >= 29) builder.setAllowSystemGeneratedContextualActions(false);
        try { manager.notify(ID, builder.build()); } catch (SecurityException ignored) {
            // Permission may be revoked while a scan is running; the result stays in the app.
        }
    }
    private ResultNotifications() {}
}
