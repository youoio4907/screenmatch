package kr.screenmatch.lab;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** One inference worker and search runtime for all capture modes in this process. */
public final class ScanPipeline {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Shared across Activity/service lifetimes; Android releases it when this process exits.
    private static final SearchRuntime SEARCH = new SearchRuntime();
    public interface Observer {
        boolean isCurrent();
        void progress(String phase);
        void finished(ScanState.Snapshot result);
    }
    public static void submit(Context context, Bitmap screenshot, Observer observer) {
        Context app = context.getApplicationContext();
        ScanConfig config=AppSettings.scanConfig(app);
        WORKER.execute(() -> {
            File file = new File(app.getCacheDir(), "capture-" + System.nanoTime() + ".png");
            List<VisualSearch.Match> matches = List.of();
            String searchError = "";
            long searchMs = 0, ocrMs = 0;
            ScanState.Snapshot result = null;
            try {
                if (!observer.isCurrent()) return;
                ScanState.Snapshot previousResult = ScanState.lastResult();
                File[] leftovers = app.getCacheDir().listFiles((dir, name) -> name.startsWith("capture-") && name.endsWith(".png"));
                if (leftovers != null) for (File leftover : leftovers) {
                    if (previousResult == null || !leftover.getAbsolutePath().equals(previousResult.screenshot)) leftover.delete();
                }
                try (OutputStream out = new FileOutputStream(file)) {
                    if (!screenshot.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("캡처 저장 실패");
                }
                progress(observer, new ScanState.Snapshot("SEARCH", file.getAbsolutePath(), "", "", List.of(), null, 0, 0,config));
                long started = SystemClock.elapsedRealtime();
                try { matches = SEARCH.search(app, screenshot,config.model); }
                catch (Exception error) { searchError = "이미지 검색 실패: " + error.getMessage(); }
                searchMs = SystemClock.elapsedRealtime() - started;
                if (!observer.isCurrent()) return;
                progress(observer, new ScanState.Snapshot("OCR", file.getAbsolutePath(), "", searchError, matches, null, searchMs, 0,config));
                started = SystemClock.elapsedRealtime();
                OcrEngine.Result ocr;
                Bitmap ocrInput=OcrInput.crop(screenshot,config.ocrRegion);
                try (OcrEngine engine = new OcrEngine()) { ocr = engine.recognize(ocrInput); }
                finally {if(ocrInput!=screenshot)ocrInput.recycle();}
                ocrMs = SystemClock.elapsedRealtime() - started;
                result = new ScanState.Snapshot("DONE", file.getAbsolutePath(), "", searchError, matches, ocr, searchMs, ocrMs,config);
            } catch (Exception error) {
                result = new ScanState.Snapshot("DONE", file.isFile() ? file.getAbsolutePath() : null,
                    "검사 실패: " + error.getMessage(), searchError, matches, null, searchMs, ocrMs,config);
            } finally {
                screenshot.recycle();
                ScanState.Snapshot completed = result;
                MAIN.post(() -> {
                    boolean accepted = completed != null && observer.isCurrent();
                    if (accepted) {
                        ScanState.Snapshot old = ScanState.lastResult();
                        ScanState.publish(completed);
                        ResultNotifications.post(app, completed);
                        if (old != null && old.screenshot != null && !old.screenshot.equals(completed.screenshot)) {
                            File previous = new File(old.screenshot);
                            if (previous.getParentFile().equals(app.getCacheDir())) previous.delete();
                        }
                    } else file.delete();
                    observer.finished(accepted ? completed : null);
                });
            }
        });
    }
    private static void progress(Observer observer, ScanState.Snapshot state) {
        MAIN.post(() -> {
            if (observer.isCurrent()) { ScanState.publish(state); observer.progress(state.phase); }
        });
    }
    private ScanPipeline() {}
}
