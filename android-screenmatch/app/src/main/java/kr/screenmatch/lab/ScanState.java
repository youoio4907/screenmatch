package kr.screenmatch.lab;

import android.os.Handler;
import android.os.Looper;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

public final class ScanState {
    public static final class Snapshot {
        public final String phase, screenshot, error, searchError;
        public final List<VisualSearch.Match> matches;
        public final OcrEngine.Result ocr;
        public final long searchMs, ocrMs;
        public final ScanConfig config;
        public Snapshot(String phase, String screenshot, String error, String searchError,
                        List<VisualSearch.Match> matches, OcrEngine.Result ocr, long searchMs, long ocrMs) {
            this(phase,screenshot,error,searchError,matches,ocr,searchMs,ocrMs,null);
        }
        public Snapshot(String phase, String screenshot, String error, String searchError,
                        List<VisualSearch.Match> matches, OcrEngine.Result ocr, long searchMs, long ocrMs,ScanConfig config) {
            this.phase = phase; this.screenshot = screenshot; this.error = error; this.searchError = searchError;
            this.matches = List.copyOf(matches); this.ocr = ocr; this.searchMs = searchMs; this.ocrMs = ocrMs;
            this.config=config;
        }
        public boolean busy() { return Set.of("ARMED", "CAPTURING", "SEARCH", "OCR").contains(phase); }
    }
    private static volatile Snapshot current = new Snapshot("IDLE", null, "", "", List.of(), null, 0, 0);
    private static volatile Snapshot completed;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    public static Snapshot get() { return current; }
    public static Snapshot lastResult() { return completed; }
    public static void publish(Snapshot value) {
        current = value;
        if ("DONE".equals(value.phase)) completed = value;
        // Only stages and timings, never captured content, OCR text or URLs.
        android.util.Log.i("ScreenMatch", value.phase + " searchMs=" + value.searchMs + " ocrMs=" + value.ocrMs);
        for (Runnable listener : LISTENERS) MAIN.post(listener);
    }
    public static void phase(String phase) { publish(new Snapshot(phase, null, "", "", List.of(), null, 0, 0)); }
    public static void error(String message) { publish(new Snapshot("ERROR", null, message, "", List.of(), null, 0, 0)); }
    public static void addListener(Runnable listener) { LISTENERS.add(listener); }
    public static void removeListener(Runnable listener) { LISTENERS.remove(listener); }
    private ScanState() {}
}
