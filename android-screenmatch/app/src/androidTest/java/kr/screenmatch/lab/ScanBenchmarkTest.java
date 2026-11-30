package kr.screenmatch.lab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Same real-pipeline benchmark executable against v0.6 and v0.7 APKs. */
@RunWith(AndroidJUnit4.class)
public class ScanBenchmarkTest {
    @Test public void repeatedScreenshot() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("Run explicitly with -e benchmark true", "true".equals(args.getString("benchmark")));
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context test = InstrumentationRegistry.getInstrumentation().getContext();
        String run = args.getString("benchmarkRun", "run");
        assertTrue(run.matches("[a-zA-Z0-9_-]+"));
        int measured = Integer.parseInt(args.getString("benchmarkIterations", "20"));
        assertTrue(measured > 0 && measured <= 100);
        JSONObject report = new JSONObject();
        report.put("run", run);
        report.put("version", app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName);
        report.put("sdk", Build.VERSION.SDK_INT);
        report.put("abi", Build.SUPPORTED_ABIS[0]);
        report.put("fixture", "benchmark-screen.png");
        report.put("warmup_runs_after_first", 2);
        JSONArray rows = new JSONArray();
        report.put("samples", rows);
        String[] fixtures = args.getString("benchmarkFixtures", "benchmark-screen.png").split(",");
        java.util.Map<String,ScanState.Snapshot> firstByFixture = new java.util.HashMap<>();
        JSONObject outputs = new JSONObject(); report.put("outputs",outputs);
        report.put("fixtures",new JSONArray(java.util.Arrays.asList(fixtures)));
        int warmups = fixtures.length == 1 ? 2 : fixtures.length; report.put("warmup_runs_after_first",warmups);
        for (int i = 0; i < measured + 1 + warmups; i++) {
            String asset = fixtures[i == 0 ? 0 : (i-1)%fixtures.length];
            Bitmap bitmap;
            try (InputStream in = test.getAssets().open(asset)) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inScaled = false;
                bitmap = BitmapFactory.decodeStream(in, null, options);
            }
            assertNotNull(bitmap);
            int width=bitmap.getWidth(),height=bitmap.getHeight();
            report.put("width",width);report.put("height",height);
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<ScanState.Snapshot> result = new AtomicReference<>();
            AtomicLong finished = new AtomicLong();
            long start = SystemClock.elapsedRealtimeNanos();
            ScanPipeline.submit(app, bitmap, new ScanPipeline.Observer() {
                @Override public boolean isCurrent() { return true; }
                @Override public void progress(String phase) {}
                @Override public void finished(ScanState.Snapshot value) {
                    finished.set(SystemClock.elapsedRealtimeNanos());
                    result.set(value);
                    done.countDown();
                }
            });
            assertTrue("pipeline timed out", done.await(60, TimeUnit.SECONDS));
            ScanState.Snapshot value = result.get();
            assertNotNull(value);
            assertEquals("", value.error);
            assertEquals("", value.searchError);
            assertNotNull(value.ocr);
            assertEquals("", value.ocr.warning);
            assertTrue(value.matches.size()==140 || value.matches.size()==5 || value.matches.isEmpty());
            ScanState.Snapshot first = firstByFixture.get(asset);
            if (first == null) {
                firstByFixture.put(asset,value);
                JSONObject fixtureOutput=new JSONObject().put("width",width).put("height",height);
                JSONArray ranking = new JSONArray();
                for (VisualSearch.Match m : value.matches) ranking.put(new JSONObject()
                    .put("id", m.id).put("similarity", m.similarity));
                fixtureOutput.put("ranking",ranking);
                fixtureOutput.put("korean_text",value.ocr.koreanText);
                fixtureOutput.put("latin_text",value.ocr.latinText);
                fixtureOutput.put("hosts",new JSONArray(value.ocr.hosts));
                outputs.put(asset,fixtureOutput);
                if (fixtures.length == 1) {
                    report.put("ranking",ranking).put("korean_text",value.ocr.koreanText)
                        .put("latin_text",value.ocr.latinText).put("hosts",new JSONArray(value.ocr.hosts));
                }
            } else {
                assertEquals(first.matches.size(),value.matches.size());
                for (int j = 0; j < value.matches.size(); j++) {
                    assertEquals(first.matches.get(j).id, value.matches.get(j).id);
                    assertEquals(first.matches.get(j).similarity, value.matches.get(j).similarity, 1e-6f);
                }
                assertEquals(first.ocr.koreanText, value.ocr.koreanText);
                assertEquals(first.ocr.latinText, value.ocr.latinText);
                assertEquals(first.ocr.hosts, value.ocr.hosts);
            }
            JSONObject row = new JSONObject().put("iteration", i)
                .put("phase", i == 0 ? "first" : i <= warmups ? "warmup" : "measured")
                .put("fixture",asset).put("match_count",value.matches.size())
                .put("search_ms", value.searchMs).put("ocr_ms", value.ocrMs)
                .put("pipeline_ms", (finished.get() - start) / 1_000_000.0);
            rows.put(row);
            android.util.Log.i("ScanBenchmark", run + " " + row);
        }
        File output = new File(app.getFilesDir(), "benchmark-" + run + ".json");
        try (FileOutputStream out = new FileOutputStream(output)) {
            out.write(report.toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }
}
