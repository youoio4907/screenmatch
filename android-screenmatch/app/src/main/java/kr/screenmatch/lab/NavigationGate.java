package kr.screenmatch.lab;

/** Navigation identity, independent of scroll events and independent of Android. */
public final class NavigationGate {
    private long generation, finished = -1, inspected = -1;
    private String url = "";
    public long started(String nextUrl) {
        url = documentUrl(nextUrl); finished = -1; return ++generation;
    }
    public boolean finished(String finishedUrl, String visibleUrl) {
        if (url.isEmpty() || !url.equals(documentUrl(finishedUrl)) || !url.equals(documentUrl(visibleUrl))) return false;
        finished = generation; return true;
    }
    public long ready() { return finished == generation && inspected != generation ? generation : -1; }
    public boolean isCurrent(long token) { return token == generation && finished == token; }
    public void inspected(long token) { if (isCurrent(token)) inspected = token; }
    public String url() { return url; }
    public static String documentUrl(String value) {
        if (value == null) return "";
        int fragment = value.indexOf('#');
        return fragment < 0 ? value : value.substring(0, fragment);
    }
}
