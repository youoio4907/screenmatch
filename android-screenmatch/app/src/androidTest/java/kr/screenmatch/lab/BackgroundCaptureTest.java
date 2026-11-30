package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BackgroundCaptureTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private final UiDevice device = UiDevice.getInstance(instrumentation);
    private void ui(Runnable action) { instrumentation.runOnMainSync(action); }
    private void until(BooleanSupplier condition, long timeout) {
        long deadline = SystemClock.elapsedRealtime()+timeout;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(50);
        assertTrue("Timed out: " + BackgroundState.message + "; " + ScanState.get().phase,condition.getAsBoolean());
    }
    private void startSession() throws Exception {
        device.executeShellCommand("am start -n kr.screenmatch.lab/.MainActivity");
        UiScrollable scroll = new UiScrollable(new UiSelector().scrollable(true));
        assertTrue(scroll.scrollIntoView(new UiSelector().resourceId("kr.screenmatch.lab:id/background_start")));
        device.findObject(new UiSelector().resourceId("kr.screenmatch.lab:id/background_start")).click();
        UiObject consent = device.findObject(new UiSelector().resourceId("android:id/button1"));
        assertTrue("MediaProjection consent must appear",consent.waitForExists(5000)); consent.click();
        until(() -> BackgroundState.running,5000);
    }
    private void chrome(String url) throws Exception {
        device.executeShellCommand("am start -a android.intent.action.VIEW -d " + url + " -p com.android.chrome");
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.chrome").depth(0)),5000));
    }
    @Test public void periodicChromeCapturePopupPauseLockAndStop() throws Exception {
        device.executeShellCommand("appops set kr.screenmatch.lab GET_USAGE_STATS allow");
        device.executeShellCommand("appops set kr.screenmatch.lab SYSTEM_ALERT_WINDOW allow");
        device.executeShellCommand("pm grant kr.screenmatch.lab android.permission.POST_NOTIFICATIONS");
        Set<String> completed = ConcurrentHashMap.newKeySet();
        List<Long> starts = new CopyOnWriteArrayList<>();
        Runnable record = () -> {
            ScanState.Snapshot s = ScanState.get();
            if ("CAPTURING".equals(s.phase)) starts.add(SystemClock.elapsedRealtime());
            if ("DONE".equals(s.phase) && s.screenshot != null) completed.add(s.screenshot);
        };
        ScanState.addListener(record);
        File output = new File(context.getFilesDir(),"background-validation"); assertTrue(output.isDirectory() || output.mkdirs());
        try (Page page = new Page()) {
            startSession(); chrome(page.url());
            until(() -> completed.size() >= 1,30000);
            ScanState.Snapshot result = ScanState.lastResult();
            assertEquals("",result.error); assertEquals("",result.searchError); assertNotNull(result.ocr);
            assertTrue(result.ocr.latinText,result.ocr.latinText.replaceAll("\\s","").contains("PERIODICPAGE"));
            assertFalse(result.ocr.latinText.contains("ScreenMatch"));
            Files.copy(new File(result.screenshot).toPath(),new File(output,"chrome-capture.png").toPath(),StandardCopyOption.REPLACE_EXISTING);
            assertTrue(device.wait(Until.hasObject(By.res("kr.screenmatch.lab:id/result_popup")),2000));
            device.takeScreenshot(new File(output,"result-popup.png"));
            SystemClock.sleep(1000);
            assertTrue("Bubble should not disappear early",device.hasObject(By.res("kr.screenmatch.lab:id/result_popup")));
            assertTrue("Bubble expires after four seconds",device.wait(Until.gone(By.res("kr.screenmatch.lab:id/result_popup")),4500));

            until(() -> completed.size() >= 2,18000);
            assertTrue(device.wait(Until.hasObject(By.res("kr.screenmatch.lab:id/result_popup_open")),1500));
            device.findObject(By.res("kr.screenmatch.lab:id/result_popup_open")).click();
            assertTrue(device.wait(Until.hasObject(By.pkg("kr.screenmatch.lab").depth(0)),5000));
            assertTrue("Opening results must not stop the session",BackgroundState.running);
            int pausedCount = completed.size(); SystemClock.sleep(6500);
            assertEquals("Own activity is excluded",pausedCount,completed.size());

            chrome(page.url()); until(() -> "SEARCH".equals(ScanState.get().phase),15000);
            device.pressHome(); SystemClock.sleep(6000);
            assertEquals("Leaving Chrome during analysis discards the result",pausedCount,completed.size());
            assertTrue(BackgroundState.running);
            device.sleep(); until(() -> !BackgroundState.running,4000);
            device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard");
            assertFalse("Unlocking cannot silently reuse the consent token",BackgroundState.running);

            startSession(); chrome(page.url()); until(() -> completed.size()>pausedCount,20000);
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            StatusBarNotification running = Arrays.stream(manager.getActiveNotifications()).filter(n -> n.getId()==23).findFirst().orElseThrow();
            NotificationChannel channel = manager.getNotificationChannel(running.getNotification().getChannelId());
            assertNull(channel.getSound()); assertFalse(channel.shouldVibrate());
            running.getNotification().actions[0].actionIntent.send(); until(() -> !BackgroundState.running,3000);
            int stoppedCount = completed.size(); SystemClock.sleep(5500);
            assertEquals(stoppedCount,completed.size());
            assertFalse(device.hasObject(By.res("kr.screenmatch.lab:id/result_popup")));
            for (int i=1;i<starts.size();i++) assertTrue("Captures must not overlap or catch up",starts.get(i)-starts.get(i-1)>=4900);
            Files.write(new File(output,"checks.txt").toPath(),("PASS: captures="+completed.size()+", start_times_ms="+starts+"\nChrome background, four-second popup, tap result, other-app pause, stale discard, lock, re-consent, notification stop.\n").getBytes(StandardCharsets.UTF_8));
        } finally {
            ui(() -> { context.stopService(new Intent(context,BackgroundCaptureService.class)); ResultPopup.hide(); });
            ScanState.removeListener(record); device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard");
        }
    }
    private static final class Page implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0,10,InetAddress.getByName("127.0.0.1"));
        private final ExecutorService worker = Executors.newSingleThreadExecutor();
        Page() throws IOException {
            worker.execute(() -> {
                while (!server.isClosed()) {
                    try (Socket client = server.accept()) {
                        BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(),StandardCharsets.US_ASCII));
                        String line; while ((line=in.readLine())!=null && !line.isEmpty()) {}
                        byte[] html=("<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                            +"<style>body{font:24px sans-serif;background:#f4fff8;color:#12392d;margin:24px}h1{font-size:30px}</style>"
                            +"<h1>PERIODIC PAGE</h1><p>브라우저 자동 검사 테스트</p><p>LOCAL TEST PAGE</p><p>NO LOGIN OR SUBMISSION</p>").getBytes(StandardCharsets.UTF_8);
                        OutputStream out=client.getOutputStream();
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "+html.length+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.write(html);out.flush();
                    } catch (IOException ignored) {}
                }
            });
        }
        String url() { return "http://127.0.0.1:"+server.getLocalPort()+"/"; }
        @Override public void close() throws IOException { server.close();worker.shutdownNow(); }
    }
}
