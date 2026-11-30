package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.webkit.WebView;
import android.widget.Switch;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserNavigationTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private void ui(Runnable action) { instrumentation.runOnMainSync(action); }
    private void until(BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 30000;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25);
        assertTrue("Timed out; phase=" + ScanState.get().phase, condition.getAsBoolean());
    }
    @Test public void navigationToggleScrollStaleResultsAndSilentNotification() throws Exception {
        UiDevice.getInstance(instrumentation).executeShellCommand("pm grant kr.screenmatch.lab android.permission.POST_NOTIFICATIONS");
        Set<String> completed = ConcurrentHashMap.newKeySet();
        Runnable record = () -> {
            ScanState.Snapshot state = ScanState.get();
            if ("DONE".equals(state.phase) && state.screenshot != null) completed.add(state.screenshot);
        };
        ScanState.addListener(record);
        AppSettings.automatic(context, true);
        BrowserActivity activity = null;
        try (Pages pages = new Pages()) {
            activity = (BrowserActivity) instrumentation.startActivitySync(new Intent(context, BrowserActivity.class)
                .putExtra("start_url", pages.url("one")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            BrowserActivity browser = activity;
            WebView web = browser.findViewById(R.id.browser_view);
            Switch mode = browser.findViewById(R.id.browser_mode);
            until(() -> completed.size() == 1);
            assertEquals("DONE", ScanState.get().phase);
            ui(() -> web.scrollBy(0, 800));
            SystemClock.sleep(1600);
            assertEquals("Scrolling must not trigger a scan", 1, completed.size());
            ui(() -> web.evaluateJavascript("location.hash='section'", null));
            SystemClock.sleep(1000);
            assertEquals("Anchor jumps must not trigger a scan", 1, completed.size());

            ui(() -> web.loadUrl(pages.url("two")));
            until(() -> completed.size() == 2);
            ui(web::reload);
            until(() -> completed.size() == 3);

            ui(() -> mode.setChecked(false));
            ui(() -> web.loadUrl(pages.url("manual")));
            until(() -> {
                boolean[] done = {false};
                ui(() -> done[0] = web.getProgress() == 100 && web.getUrl().endsWith("/manual"));
                return done[0];
            });
            SystemClock.sleep(1200);
            assertEquals("Manual mode must not auto scan", 3, completed.size());
            ui(() -> browser.findViewById(R.id.browser_capture).performClick());
            until(() -> completed.size() == 4);

            ui(() -> mode.setChecked(true));
            ui(() -> web.loadUrl(pages.url("obsolete")));
            until(() -> "SEARCH".equals(ScanState.get().phase));
            ui(() -> web.loadUrl(pages.url("final")));
            until(() -> completed.size() == 5);
            SystemClock.sleep(800);
            assertEquals("Obsolete page must not publish a result", 5, completed.size());
            ScanState.Snapshot latest = ScanState.lastResult();
            assertNotNull(latest.ocr);
            assertTrue(latest.ocr.latinText, latest.ocr.latinText.replaceAll("\\s", "").contains("FINALPAGE"));

            NotificationManager manager = context.getSystemService(NotificationManager.class);
            NotificationChannel channel = manager.getNotificationChannel(ResultNotifications.CHANNEL);
            assertNotNull(channel); assertNull(channel.getSound()); assertFalse(channel.shouldVibrate());
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.getImportance());
            StatusBarNotification notice = Arrays.stream(manager.getActiveNotifications()).filter(n -> n.getId() == ResultNotifications.ID).findFirst().orElseThrow();
            assertEquals(ResultNotifications.CHANNEL, notice.getNotification().getChannelId());
            assertNotNull(notice.getNotification().contentIntent);
            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(MainActivity.class.getName(), null, false);
            notice.getNotification().contentIntent.send();
            Activity result = instrumentation.waitForMonitorWithTimeout(monitor, 5000);
            instrumentation.removeMonitor(monitor);
            assertNotNull("Notification opens the result activity", result);
            ui(result::finish);
        } finally {
            if (activity != null) { BrowserActivity a = activity; ui(a::finish); }
            ScanState.removeListener(record);
            AppSettings.automatic(context, false);
        }
    }
    @Test public void collapsedToolbarPreservesPageAndScansWithoutAddressBar() throws Exception {
        boolean previousMode = AppSettings.automatic(context);
        AppSettings.automatic(context, true);
        Set<String> completed = ConcurrentHashMap.newKeySet();
        Runnable record = () -> {
            ScanState.Snapshot state = ScanState.get();
            if ("DONE".equals(state.phase) && state.screenshot != null) completed.add(state.screenshot);
        };
        ScanState.addListener(record);
        BrowserActivity activity = null;
        try (Pages pages = new Pages()) {
            activity = (BrowserActivity) instrumentation.startActivitySync(new Intent(context, BrowserActivity.class)
                .putExtra("start_url", pages.url("toolbar")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            BrowserActivity browser = activity;
            WebView web = browser.findViewById(R.id.browser_view);
            View toolbar = browser.findViewById(R.id.browser_toolbar);
            View compactCapture = browser.findViewById(R.id.browser_compact_capture);
            Switch mode = browser.findViewById(R.id.browser_mode);
            until(() -> completed.size() == 1);
            int[] expandedHeight = {0};
            ui(() -> {
                expandedHeight[0] = web.getHeight();
                web.evaluateJavascript("window.fixtureSentinel=42", null);
                browser.findViewById(R.id.browser_collapse).performClick();
            });
            until(() -> {
                boolean[] ready = {false};
                ui(() -> ready[0] = toolbar.getVisibility() == View.GONE && compactCapture.isShown()
                    && compactCapture.isEnabled() && web.getHeight() > expandedHeight[0] + 100);
                return ready[0];
            });
            CountDownLatch samePage = new CountDownLatch(1);
            String[] sentinel = {null};
            ui(() -> {
                assertEquals(pages.url("toolbar"), web.getUrl());
                web.evaluateJavascript("window.fixtureSentinel", value -> { sentinel[0] = value; samePage.countDown(); });
            });
            assertTrue(samePage.await(5, TimeUnit.SECONDS)); assertEquals("42", sentinel[0]);
            SystemClock.sleep(1000);
            assertEquals("Folding must not auto scan an already inspected page", 1, completed.size());
            assertFalse(ScanState.get().busy());

            ui(compactCapture::performClick);
            until(() -> completed.size() == 2);
            ScanState.Snapshot folded = ScanState.lastResult();
            assertNotNull(folded.ocr); assertEquals("", folded.error); assertEquals("", folded.searchError);
            assertTrue(folded.ocr.latinText, folded.ocr.latinText.replaceAll("\\s", "").contains("TOOLBARPAGE"));
            assertFalse("Hidden test controls must not appear in OCR", folded.ocr.koreanText.contains("모의 피싱 테스트"));
            assertTrue("Fixture body has no domain; hidden address must not be injected", folded.ocr.hosts.isEmpty());
            assertEquals("INCONCLUSIVE", ResultAssessment.assess(folded, AppSettings.threshold(context), null).status);
            File output = new File(context.getFilesDir(), "toolbar-validation");
            assertTrue(output.isDirectory() || output.mkdirs());
            Files.copy(new File(folded.screenshot).toPath(), new File(output, "collapsed.png").toPath(), StandardCopyOption.REPLACE_EXISTING);

            // Navigate while collapsed, rapidly toggle during loading, then retain the final layout.
            ui(() -> {
                web.loadUrl(pages.url("foldednext"));
                browser.findViewById(R.id.browser_expand).performClick();
                browser.findViewById(R.id.browser_collapse).performClick();
            });
            until(() -> completed.size() == 3);
            assertTrue(ScanState.lastResult().ocr.latinText.replaceAll("\\s", "").contains("FOLDEDNEXTPAGE"));
            ui(() -> {
                assertEquals(View.GONE, toolbar.getVisibility());
                browser.findViewById(R.id.browser_expand).performClick();
            });
            until(() -> {
                boolean[] expanded = {false};
                ui(() -> expanded[0] = toolbar.isShown() && web.getHeight() == expandedHeight[0]);
                return expanded[0];
            });
            SystemClock.sleep(800);
            assertEquals("Unfolding must not reload or repeat a scan", 3, completed.size());
            ui(() -> {
                assertEquals(pages.url("foldednext"), web.getUrl());
                mode.setChecked(false);
                browser.findViewById(R.id.browser_collapse).performClick();
            });
            until(() -> { boolean[] enabled = {false}; ui(() -> enabled[0] = compactCapture.isEnabled()); return enabled[0]; });
            ui(compactCapture::performClick);
            until(() -> completed.size() == 4);
            assertEquals("", ScanState.lastResult().error);
        } finally {
            if (activity != null) { BrowserActivity browser = activity; ui(browser::finish); }
            ScanState.removeListener(record);
            AppSettings.automatic(context, previousMode);
        }
    }
    /** Local HTTP fixtures; no internet page or external account is involved. */
    private static final class Pages implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        private final ExecutorService connections = Executors.newCachedThreadPool();
        Pages() throws IOException {
            connections.execute(() -> {
                while (!server.isClosed()) {
                    try { Socket socket = server.accept(); connections.execute(() -> respond(socket)); }
                    catch (IOException ignored) { break; }
                }
            });
        }
        String url(String page) { return "http://127.0.0.1:" + server.getLocalPort() + "/" + page; }
        private void respond(Socket socket) {
            try (Socket client = socket) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                String request = reader.readLine(); if (request == null) return;
                String line; while ((line = reader.readLine()) != null && !line.isEmpty()) {}
                String page = request.split(" ")[1].substring(1).toUpperCase(Locale.ROOT);
                byte[] body = ("<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><meta charset='utf-8'>"
                    + "<style>body{background:white;color:#122e29;font:26px sans-serif;margin:24px}h1{font-size:32px}section{height:2200px}</style>"
                    + "<h1>" + page + "PAGE</h1><p>테스트 페이지</p><p>SCREEN MATCH TEST</p><section>본문 스크롤 확인</section><div id='section'>END</div>").getBytes(StandardCharsets.UTF_8);
                OutputStream out = client.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(body); out.flush();
            } catch (IOException ignored) {}
        }
        @Override public void close() throws IOException { server.close(); connections.shutdownNow(); }
    }
}
