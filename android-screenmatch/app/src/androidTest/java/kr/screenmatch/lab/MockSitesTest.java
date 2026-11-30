package kr.screenmatch.lab;

import android.app.Instrumentation;
import android.content.*;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.SystemClock;
import android.webkit.*;
import android.widget.LinearLayout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MockSitesTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private void ui(Runnable action) { instrumentation.runOnMainSync(action); }
    private void until(BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 45000;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25);
        assertTrue("Timed out; phase=" + ScanState.get().phase, condition.getAsBoolean());
    }
    @Test public void mockRequestsStayLocalIncludingErrors() throws Exception {
        for (MockSites.Site site : MockSites.ALL) {
            assertFalse(DomainRules.matches(site.host, DomainRules.DOMAINS.get(site.brandId).get(0)));
            try (InputStream in = MockSites.intercept(context.getAssets(), Uri.parse(site.url() + "screen"), "GET").getData()) {
                assertNotNull("Bundled image must decode", BitmapFactory.decodeStream(in));
            }
            assertEquals(404, MockSites.intercept(context.getAssets(), Uri.parse(site.url() + "missing"), "GET").getStatusCode());
            assertEquals(405, MockSites.intercept(context.getAssets(), Uri.parse(site.url()), "POST").getStatusCode());
            assertNull("Lookalike host suffixes must not be intercepted", MockSites.intercept(context.getAssets(), Uri.parse("https://" + site.host + ".example/"), "GET"));
        }
        assertNull(MockSites.intercept(context.getAssets(), Uri.parse("https://www.gov.kr/"), "GET"));
    }
    @Test public void fiveButtonsLoadImagesAndRunRealScans() throws Exception {
        boolean previousMode = AppSettings.automatic(context);
        AppSettings.automatic(context, true);
        BrowserActivity activity = null;
        JSONArray report = new JSONArray();
        File output = new File(context.getExternalFilesDir(null), "mock-validation");
        assertTrue(output.isDirectory() || output.mkdirs());
        try {
            activity = (BrowserActivity) instrumentation.startActivitySync(new Intent(context, BrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            BrowserActivity browser = activity;
            WebView web = browser.findViewById(R.id.browser_view);
            LinearLayout buttons = browser.findViewById(R.id.browser_mock_sites);
            assertEquals(5, buttons.getChildCount());
            for (MockSites.Site site : MockSites.ALL) {
                ScanState.Snapshot previous = ScanState.lastResult();
                ui(() -> buttons.findViewWithTag(site.brandId).performClick());
                until(() -> ScanState.lastResult() != null && ScanState.lastResult() != previous);
                ScanState.Snapshot result = ScanState.lastResult();
                assertEquals("", result.error); assertEquals("", result.searchError);
                assertNotNull(result.ocr); assertTrue(result.matches.isEmpty() || result.matches.size() == 5);
                ui(() -> assertEquals(site.url(), web.getUrl()));
                CountDownLatch ready = new CountDownLatch(1);
                String[] dom = {null};
                ui(() -> web.evaluateJavascript("document.images.length===1 && document.images[0].complete && document.images[0].naturalWidth>0 && document.querySelectorAll('input,form,iframe,script').length===0",
                    value -> { dom[0] = value; ready.countDown(); }));
                assertTrue(ready.await(5, TimeUnit.SECONDS)); assertEquals("true", dom[0]);
                // Record actual model/OCR outcomes; a mock URL never forces a phishing verdict.
                VisualSearch.Match top = result.matches.isEmpty() ? null : result.matches.get(0);
                report.put(new JSONObject().put("fixture", site.brandId).put("url", site.url())
                    .put("top_brand", top == null ? "unknown" : top.brandId).put("top_id", top == null ? "" : top.id).put("similarity", top == null ? JSONObject.NULL : top.similarity)
                    .put("ocr_hosts", new JSONArray(result.ocr.hosts))
                    .put("verdict", ResultAssessment.assess(result, AppSettings.threshold(context), null).status)
                    .put("search_ms", result.searchMs).put("ocr_ms", result.ocrMs));
                Files.copy(new File(result.screenshot).toPath(), new File(output, site.brandId + ".png").toPath(), StandardCopyOption.REPLACE_EXISTING);
                Files.write(new File(output, "results.json").toPath(), report.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            if (activity != null) { BrowserActivity browser = activity; ui(browser::finish); }
            AppSettings.automatic(context, previousMode);
        }
    }
}
