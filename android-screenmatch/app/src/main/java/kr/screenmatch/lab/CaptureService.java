package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

public final class CaptureService extends Service {
    public static final String START = "start", FINISH = "finish", CANCEL = "cancel";
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private LinearLayout overlay;
    private Button trigger;
    private WindowManager windowManager;
    private boolean captureRequested, releasing, processing;
    private volatile boolean closed;
    private int width, height;
    private final Runnable timeout = () -> fail("화면을 가져오지 못했습니다. 다시 동의한 뒤 검사해 주세요.");
    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() {
            if (!releasing && !processing && !closed) fail("화면 캡처가 중지됐습니다. 다시 시작할 수 있습니다.");
        }
        @Override public void onCapturedContentResize(int w, int h) {
            if (display != null && w > 0 && h > 0 && (w != width || h != height)) {
                width = w; height = h;
                display.setSurface(null);
                if (reader != null) reader.close();
                createReader();
                display.resize(width, height, getResources().getDisplayMetrics().densityDpi);
                display.setSurface(reader.getSurface());
            }
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        if (FINISH.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (CANCEL.equals(intent.getAction())) {
            if (ScanState.get().busy()) ScanState.error("사용자가 검사를 취소했습니다.");
            stopSelf(); return START_NOT_STICKY;
        }
        if (!START.equals(intent.getAction()) || projection != null || processing) return START_NOT_STICKY;
        try {
            NotificationManager notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel("capture", "화면 검사", NotificationManager.IMPORTANCE_LOW));
            Notification notice = notification("검사할 화면으로 이동한 뒤 떠 있는 버튼을 누르세요.");
            if (Build.VERSION.SDK_INT >= 29) startForeground(21, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else startForeground(21, notice);
            if (!Settings.canDrawOverlays(this)) throw new IllegalStateException("다른 앱 위에 표시 권한이 필요합니다.");
            Intent consent = Build.VERSION.SDK_INT >= 33 ? intent.getParcelableExtra("consent", Intent.class) : intent.getParcelableExtra("consent");
            if (consent == null) throw new IllegalStateException("화면 캡처 동의가 없습니다.");
            projection = getSystemService(MediaProjectionManager.class).getMediaProjection(intent.getIntExtra("result", Activity.RESULT_CANCELED), consent);
            projection.registerCallback(callback, main);
            windowManager = getSystemService(WindowManager.class);
            ScanState.phase("ARMED");
            showOverlay("화면 검사", this::capture);
        } catch (Exception error) { fail(error.getMessage()); }
        return START_NOT_STICKY;
    }
    private Notification notification(String text) {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("show_result", "DONE".equals(ScanState.get().phase));
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent cancel = PendingIntent.getService(this, 1, new Intent(this, CaptureService.class).setAction(CANCEL), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "capture").setSmallIcon(kr.screenmatch.lab.R.drawable.ic_notification)
            .setContentTitle("ScreenMatch Lab").setContentText(text).setContentIntent(content)
            .setOngoing(true).addAction(new Notification.Action.Builder(null, "중지", cancel).build()).build();
    }
    private void showOverlay(String text, Runnable action) {
        removeOverlay();
        overlay = new LinearLayout(this);
        overlay.setPadding(dp(8), dp(4), dp(8), dp(4)); overlay.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable(); bg.setColor(Color.rgb(10, 57, 53)); bg.setCornerRadius(dp(28)); overlay.setBackground(bg);
        trigger = new Button(this); trigger.setText(text); trigger.setTextSize(14); trigger.setTextColor(Color.WHITE);
        trigger.setAllCaps(false); trigger.setBackgroundColor(Color.TRANSPARENT);
        trigger.setContentDescription(text); trigger.setOnClickListener(v -> { if (action != null) action.run(); });
        trigger.setEnabled(action != null);
        overlay.addView(trigger, new LinearLayout.LayoutParams(dp(136), dp(48)));
        TextView close = new TextView(this); close.setText("×"); close.setTextColor(Color.WHITE); close.setTextSize(27);
        close.setGravity(Gravity.CENTER); close.setContentDescription("검사 중지");
        close.setOnClickListener(v -> {
            if (ScanState.get().busy()) ScanState.error("사용자가 검사를 취소했습니다.");
            stopSelf();
        });
        overlay.addView(close, new LinearLayout.LayoutParams(dp(40), dp(48)));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.END; params.x = dp(12); params.y = dp(180);
        windowManager.addView(overlay, params);
    }
    private void removeOverlay() {
        if (overlay != null && windowManager != null) {
            try { windowManager.removeViewImmediate(overlay); } catch (IllegalArgumentException ignored) {}
            overlay = null; trigger = null;
        }
    }
    private void capture() {
        if (captureRequested || processing || projection == null) return;
        captureRequested = true; removeOverlay(); ResultPopup.hide(); ScanState.phase("CAPTURING");
        main.postDelayed(() -> {
            if (closed || projection == null) return;
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    Rect bounds = windowManager.getMaximumWindowMetrics().getBounds(); width = bounds.width(); height = bounds.height();
                } else {
                    DisplayMetrics metrics = new DisplayMetrics(); windowManager.getDefaultDisplay().getRealMetrics(metrics);
                    width = metrics.widthPixels; height = metrics.heightPixels;
                }
                createReader();
                display = projection.createVirtualDisplay("ScreenMatchCapture", width, height,
                    getResources().getDisplayMetrics().densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, main);
                main.postDelayed(timeout, 10000);
            } catch (Exception error) { fail("캡처 시작 실패: " + error.getMessage()); }
        }, 450);
    }
    private void createReader() {
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(source -> {
            if (closed || processing) return;
            try (Image image = source.acquireLatestImage()) {
                if (image == null) return;
                Image.Plane plane = image.getPlanes()[0];
                int paddedWidth = plane.getRowStride() / plane.getPixelStride();
                Bitmap padded = Bitmap.createBitmap(paddedWidth, image.getHeight(), Bitmap.Config.ARGB_8888);
                padded.copyPixelsFromBuffer(plane.getBuffer());
                Bitmap screenshot = Bitmap.createBitmap(padded, 0, 0, image.getWidth(), image.getHeight());
                if (screenshot != padded) padded.recycle();
                processing = true; main.removeCallbacks(timeout);
                // Release ImageReader after this acquired Image is closed.
                main.post(() -> { releaseProjection(); if (!closed) analyze(screenshot); else screenshot.recycle(); });
            } catch (Exception error) { fail("화면 저장 실패: " + error.getMessage()); }
        }, main);
    }
    private void analyze(Bitmap screenshot) {
        showOverlay("이미지 검색 중", null);
        ScanPipeline.submit(this, screenshot, new ScanPipeline.Observer() {
            @Override public boolean isCurrent() { return !closed; }
            @Override public void progress(String phase) {
                if (!closed) showOverlay("OCR".equals(phase) ? "한국어·영어 OCR" : "이미지 검색 중", null);
            }
            @Override public void finished(ScanState.Snapshot result) {
                if (closed || result == null) return;
                showOverlay("결과 보기", CaptureService.this::openResults);
                getSystemService(NotificationManager.class).notify(21, notification("검사 완료 · 결과 알림에서 간단한 판정을 확인하세요."));
                main.postDelayed(CaptureService.this::stopSelf, 120000);
            }
        });
    }
    private void openResults() {
        startActivity(new Intent(this, MainActivity.class).putExtra("show_result", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        stopSelf();
    }
    private void releaseProjection() {
        releasing = true;
        if (display != null) { display.release(); display = null; }
        if (reader != null) { reader.setOnImageAvailableListener(null, null); reader.close(); reader = null; }
        if (projection != null) { projection.unregisterCallback(callback); projection.stop(); projection = null; }
        releasing = false;
    }
    private void fail(String message) {
        if (closed) return;
        ScanState.error(message == null ? "화면 검사에 실패했습니다." : message); stopSelf();
    }
    @Override public void onDestroy() {
        closed = true; main.removeCallbacksAndMessages(null); removeOverlay(); releaseProjection();
        if (ScanState.get().busy()) ScanState.error("검사가 중지됐습니다. 다시 시작해 주세요.");
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
