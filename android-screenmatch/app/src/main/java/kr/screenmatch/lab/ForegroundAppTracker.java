package kr.screenmatch.lab;

/** Usage-event ordering, including pause without a replacement activity. No URL/content access. */
final class ForegroundAppTracker {
    private long latest = -1;
    private String top = "";
    private String activity = "";
    void event(long timestamp, int type, String packageName, String className) {
        if (timestamp < latest || packageName == null || (type != 1 && type != 2 && type != 23)) return;
        latest = timestamp;
        if (type == 1) { top = packageName; activity = className == null ? "" : className; }
        else if (packageName.equals(top) && (className == null || className.equals(activity))) top = "";
    }
    String browser() { return isBrowser(top) ? top : ""; }
    static boolean isBrowser(String name) {
        return "com.android.chrome".equals(name) || "com.sec.android.app.sbrowser".equals(name);
    }
}
