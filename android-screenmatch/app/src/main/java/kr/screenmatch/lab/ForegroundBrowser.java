package kr.screenmatch.lab;

import android.app.*;
import android.app.usage.*;
import android.content.Context;
import android.os.*;

final class ForegroundBrowser {
    private final Context context;
    private ForegroundAppTracker tracker = new ForegroundAppTracker();
    private long lastQuery;
    ForegroundBrowser(Context context) { this.context = context; }
    static boolean hasAccess(Context context) {
        AppOpsManager ops = context.getSystemService(AppOpsManager.class);
        int mode = Build.VERSION.SDK_INT >= 29
            ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.getPackageName())
            : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }
    String current() {
        if (!hasAccess(context) || !context.getSystemService(PowerManager.class).isInteractive()
            || context.getSystemService(KeyguardManager.class).isKeyguardLocked()) return "";
        long now = System.currentTimeMillis();
        if (now < lastQuery) { tracker = new ForegroundAppTracker(); lastQuery = 0; }
        try {
            UsageEvents events = context.getSystemService(UsageStatsManager.class)
                .queryEvents(lastQuery == 0 ? now - 60000 : lastQuery - 1000, now);
            if (events == null) return "";
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                tracker.event(event.getTimeStamp(), event.getEventType(), event.getPackageName(), event.getClassName());
            }
            lastQuery = now;
            return tracker.browser();
        } catch (SecurityException error) { return ""; }
    }
}
