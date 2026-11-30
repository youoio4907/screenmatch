package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.WindowManager;

/** A single user-approved projection session, with one frame requested per eligible interval. */
public final class BackgroundCaptureService extends Service {
    public static final String START = "background_start", STOP = "background_stop";
    static final long INTERVAL_MS = 5000;
    private static final String CHANNEL = "background_capture_silent_v1";
    private static final int NOTICE = 23;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private ForegroundBrowser foreground;
    private volatile boolean closed;
    private volatile String eligible = "";
    private volatile long generation;
    private boolean processing, waitingFrame, started;
    private int width, height;
    private String stopReason = "백그라운드 검사 중지됨";
    private final Runnable frameTimeout = () -> stop("화면 캡처 응답이 없습니다. 다시 시작해 주세요.");
    private final Runnable monitor = new Runnable() {
        @Override public void run() {
            if (closed) return;
            refreshTarget();
            if (!closed) main.postDelayed(this,500);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (closed) return;
            refreshTarget();
            if (!closed && !eligible.isEmpty() && !processing && !ResultPopup.isShowing() && !ScanState.get().busy()) capture();
            if (!closed) main.postDelayed(this,INTERVAL_MS);
        }
    };
    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() { if (!closed) stop("화면 공유가 종료됐습니다. 다시 시작하려면 캡처를 허용해 주세요."); }
        @Override public void onCapturedContentResize(int w, int h) {
            if (display != null && w > 0 && h > 0 && (width != w || height != h)) {
                generation++; detachReader(); width = w; height = h;
                display.resize(w,h,getResources().getDisplayMetrics().densityDpi);
            }
        }
    };
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || STOP.equals(intent.getAction())) { stop("사용자가 백그라운드 검사를 중지했습니다."); return START_NOT_STICKY; }
        if (!START.equals(intent.getAction()) || started) return START_NOT_STICKY;
        started = true;
        try {
            NotificationChannel channel = new NotificationChannel(CHANNEL,"브라우저 자동 검사 · 무음",NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null,null); channel.enableVibration(false); getSystemService(NotificationManager.class).createNotificationChannel(channel);
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else startForeground(NOTICE,notification());
            if (!ForegroundBrowser.hasAccess(this)) throw new IllegalStateException("사용정보 접근 권한이 필요합니다.");
            if (!Settings.canDrawOverlays(this)) throw new IllegalStateException("말풍선을 위한 다른 앱 위에 표시 권한이 필요합니다.");
            Intent consent = Build.VERSION.SDK_INT >= 33 ? intent.getParcelableExtra("consent",Intent.class) : intent.getParcelableExtra("consent");
            if (consent == null) throw new IllegalStateException("화면 캡처 동의가 없습니다.");
            foreground = new ForegroundBrowser(this);
            projection = getSystemService(MediaProjectionManager.class).getMediaProjection(intent.getIntExtra("result",Activity.RESULT_CANCELED),consent);
            projection.registerCallback(callback,main);
            Point size = displaySize(); width = size.x; height = size.y;
            // Android 14+: createVirtualDisplay exactly once for this consent token.
            // No surface is attached between scans; other apps' frames are not read or stored.
            display = projection.createVirtualDisplay("ScreenMatchPeriodic",width,height,getResources().getDisplayMetrics().densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,null,main);
            BackgroundState.set(true,"대기 중 · Chrome·삼성 인터넷을 열면 5초 간격으로 검사");
            main.post(monitor); main.postDelayed(tick,INTERVAL_MS);
        } catch (Exception error) { stop("백그라운드 검사 시작 실패: " + error.getMessage()); }
        return START_NOT_STICKY;
    }
    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this,23,new Intent(this,MainActivity.class),PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this,24,new Intent(this,BackgroundCaptureService.class).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle("브라우저 자동 검사 실행 중")
            .setContentText("Chrome·삼성 인터넷 · 5초 간격 · 분석/말풍선 표시 중에는 건너뜀")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(new Notification.Action.Builder(null,"중지",stop).build()).build();
    }
    private void refreshTarget() {
        if (closed || foreground == null) return;
        if (!ForegroundBrowser.hasAccess(this) || !Settings.canDrawOverlays(this)) { stop("권한이 해제되어 중지했습니다. 권한을 확인하고 다시 시작하세요."); return; }
        if (!getSystemService(PowerManager.class).isInteractive() || getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            stop("화면이 꺼지거나 잠겨 검사를 중지했습니다. 앱에서 다시 시작해 주세요."); return;
        }
        String next = foreground.current();
        if (!next.equals(eligible)) {
            eligible = next; generation++;
            if (waitingFrame) detachReader();
        }
        if (!processing) BackgroundState.set(true,eligible.isEmpty()
            ? "대기 중 · Chrome·삼성 인터넷을 열면 검사합니다."
            : "실행 중 · 5초 간격으로 검사 · 분석/말풍선 표시 중에는 건너뜀");
    }
    private boolean valid(long token, String browser) {
        if (Looper.myLooper() == Looper.getMainLooper()) refreshTarget();
        return !closed && token == generation && browser.equals(eligible) && !browser.isEmpty();
    }
    private void capture() {
        final long token = generation;
        final String browser = eligible;
        processing = true; waitingFrame = true;
        BackgroundState.set(true,"브라우저 화면 캡처 중…"); ScanState.phase("CAPTURING");
        try {
            Point size = displaySize();
            if (width != size.x || height != size.y) {
                width = size.x; height = size.y;
                display.resize(width,height,getResources().getDisplayMetrics().densityDpi);
            }
            reader = ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2);
            reader.setOnImageAvailableListener(source -> {
                if (closed || !waitingFrame || source != reader) return;
                Bitmap screenshot = null;
                try (Image image = source.acquireLatestImage()) {
                    if (image == null) return;
                    if (!valid(token,browser)) { main.post(this::detachReader); return; }
                    Image.Plane plane = image.getPlanes()[0];
                    Bitmap padded = Bitmap.createBitmap(plane.getRowStride()/plane.getPixelStride(),image.getHeight(),Bitmap.Config.ARGB_8888);
                    padded.copyPixelsFromBuffer(plane.getBuffer());
                    screenshot = Bitmap.createBitmap(padded,0,0,image.getWidth(),image.getHeight());
                    if (screenshot != padded) padded.recycle();
                } catch (Exception error) { if (screenshot != null) screenshot.recycle(); stop("화면 캡처 실패: " + error.getMessage()); return; }
                Bitmap frame = screenshot;
                // Close the acquired Image before detaching/closing its reader.
                detachReader();
                if (frame == null) return;
                if (!valid(token,browser)) { frame.recycle(); return; }
                processing = true;
                ScanPipeline.submit(this,frame,new ScanPipeline.Observer() {
                    @Override public boolean isCurrent() { return valid(token,browser); }
                    @Override public void progress(String phase) {
                        BackgroundState.set(true,"OCR".equals(phase) ? "한국어·영어 OCR 중…" : "이미지 검색 중…");
                    }
                    @Override public void finished(ScanState.Snapshot result) {
                        processing = false;
                        if (!closed && result == null && ScanState.get().busy()) ScanState.phase("IDLE");
                        if (!closed) refreshTarget();
                    }
                });
            },main);
            display.setSurface(reader.getSurface()); main.postDelayed(frameTimeout,3000);
        } catch (Exception error) { stop("화면 캡처 시작 실패: " + error.getMessage()); }
    }
    private Point displaySize() {
        WindowManager wm = getSystemService(WindowManager.class);
        if (Build.VERSION.SDK_INT >= 30) { Rect bounds = wm.getMaximumWindowMetrics().getBounds(); return new Point(bounds.width(),bounds.height()); }
        DisplayMetrics metrics = new DisplayMetrics(); wm.getDefaultDisplay().getRealMetrics(metrics);
        return new Point(metrics.widthPixels,metrics.heightPixels);
    }
    private void detachReader() {
        main.removeCallbacks(frameTimeout);
        if (display != null) display.setSurface(null);
        if (reader != null) { reader.setOnImageAvailableListener(null,null); reader.close(); reader = null; }
        if (waitingFrame) {
            waitingFrame = false; processing = false;
            if ("CAPTURING".equals(ScanState.get().phase)) ScanState.phase("IDLE");
        }
    }
    private void stop(String reason) { stopReason = reason; shutdown(); stopSelf(); }
    private void shutdown() {
        if (closed) return;
        closed = true; generation++; main.removeCallbacksAndMessages(null);
        boolean ownedJob = processing;
        detachReader(); ResultPopup.hide();
        if (display != null) { display.release(); display = null; }
        if (projection != null) { projection.unregisterCallback(callback); projection.stop(); projection = null; }
        if (ownedJob && ScanState.get().busy()) ScanState.phase("IDLE");
        BackgroundState.set(false,stopReason); stopForeground(STOP_FOREGROUND_REMOVE);
    }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }
}
