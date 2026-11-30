package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** One silent, dismissible result bubble. Main thread only; never queues old results. */
final class ResultPopup {
    static final long DURATION_MS = 4000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static View view;
    private static WindowManager window;
    static boolean isShowing() { return view != null; }
    static void hide() {
        MAIN.removeCallbacksAndMessages(null);
        if (view != null) {
            try { window.removeViewImmediate(view); } catch (IllegalArgumentException ignored) {}
            view = null; window = null;
        }
    }
    static void show(Context context, ScanState.Snapshot result, DomainRules.Assessment assessment) {
        hide();
        Context app = context.getApplicationContext();
        if (!Settings.canDrawOverlays(app) || app.getSystemService(KeyguardManager.class).isKeyguardLocked()
            || !app.getSystemService(PowerManager.class).isInteractive()) return;
        float density = app.getResources().getDisplayMetrics().density;
        java.util.function.IntUnaryOperator dp = n -> Math.round(n * density);
        LinearLayout bubble = new LinearLayout(app); bubble.setId(R.id.result_popup);
        bubble.setGravity(Gravity.CENTER_VERTICAL); bubble.setPadding(dp.applyAsInt(16),dp.applyAsInt(12),dp.applyAsInt(4),dp.applyAsInt(12));
        GradientDrawable background = new GradientDrawable(); background.setCornerRadius(dp.applyAsInt(20));
        background.setColor("SUSPICIOUS".equals(assessment.status) ? Color.rgb(133,49,30) : Color.rgb(17,65,59));
        bubble.setBackground(background); bubble.setElevation(dp.applyAsInt(10));
        LinearLayout text = new LinearLayout(app); text.setOrientation(LinearLayout.VERTICAL); text.setId(R.id.result_popup_open);
        TextView title = new TextView(app); title.setText("ScreenMatch · " + ResultAssessment.notificationTitle(assessment));
        title.setTextSize(15); title.setTextColor(Color.WHITE); title.setTypeface(null, Typeface.BOLD); text.addView(title);
        TextView detail = new TextView(app); detail.setText(ResultAssessment.notificationText(result, assessment));
        detail.setTextSize(12); detail.setTextColor(Color.rgb(225,240,235)); detail.setMaxLines(2); detail.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(detail); text.setContentDescription("검사 결과 상세 보기");
        text.setOnClickListener(v -> {
            hide();
            try {
                app.startActivity(new Intent(app, MainActivity.class).putExtra("show_result", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            } catch (RuntimeException ignored) { /* The system notification remains available. */ }
        });
        bubble.addView(text, new LinearLayout.LayoutParams(0,-2,1));
        TextView close = new TextView(app); close.setId(R.id.result_popup_close); close.setText("×"); close.setTextSize(24);
        close.setTextColor(Color.WHITE); close.setGravity(Gravity.CENTER); close.setContentDescription("결과 말풍선 닫기");
        close.setOnClickListener(v -> hide()); bubble.addView(close, new LinearLayout.LayoutParams(dp.applyAsInt(48),dp.applyAsInt(48)));
        int width = Math.min(app.getResources().getDisplayMetrics().widthPixels - dp.applyAsInt(24), dp.applyAsInt(420));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width,-2,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; params.y = dp.applyAsInt(12);
        window = app.getSystemService(WindowManager.class);
        try { window.addView(bubble,params); view = bubble; MAIN.postDelayed(ResultPopup::hide,DURATION_MS); }
        catch (RuntimeException ignored) { view = null; window = null; }
    }
    private ResultPopup() {}
}
