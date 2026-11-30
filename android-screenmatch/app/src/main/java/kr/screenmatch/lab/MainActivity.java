package kr.screenmatch.lab;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.projection.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.InputStream;
import java.util.*;

public final class MainActivity extends Activity {
    private static final int CAPTURE = 12, OVERLAY = 13, BACKGROUND_CAPTURE = 17, BACKGROUND_USAGE = 18, BACKGROUND_OVERLAY = 19, POPUP_OVERLAY = 20;
    private static final int INK = Color.rgb(20, 43, 40), MUTED = Color.rgb(91, 110, 104), GREEN = Color.rgb(8, 127, 114);
    private LinearLayout body, resultArea;
    private ScrollView scroll;
    private ScanState.Snapshot renderedSnapshot;
    private TextView status;
    private TextView modeHelp, notificationHint, backgroundStatus, popupHint;
    private Switch mode;
    private Button startButton, backgroundButton;
    private Button searchModelButton,ocrRegionButton;
    private TextView searchModelHelp,ocrRegionHelp,thresholdLabel,thresholdHint;
    private SeekBar thresholdSeek;
    private String selectedHost, lastScreenshot;
    private float threshold = VisualSearch.DEFAULT_THRESHOLD;
    private boolean resumed;
    private final Runnable listener = () -> { if (resumed) renderState(); };
    private Bitmap previewBitmap;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        threshold = AppSettings.threshold(this);
        if (saved != null) selectedHost = saved.getString("host");
        buildUi();
        ScanState.addListener(listener);
        BackgroundState.addListener(listener);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 14);
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if ("DONE".equals(ScanState.get().phase)) stopService(new Intent(this, CaptureService.class));
        mode.setChecked(AppSettings.automatic(this));
        refreshScanSettings();
        renderState();
        if (getIntent().getBooleanExtra("show_result", false)) {
            if (ScanState.lastResult() == null) status.setText("이전 검사 결과가 메모리에 없습니다. 다시 검사해 주세요.");
            else scroll.postDelayed(() -> scroll.smoothScrollTo(0, resultArea.getTop()), 250);
        }
    }
    @Override protected void onPause() { resumed = false; super.onPause(); }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); }
    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); out.putString("host", selectedHost); }
    @Override protected void onDestroy() {
        ScanState.removeListener(listener);
        BackgroundState.removeListener(listener);
        if (previewBitmap != null) previewBitmap.recycle();
        super.onDestroy();
    }
    private void buildUi() {
        scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setBackgroundColor(Color.rgb(244, 246, 244));
        body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(22), dp(24), dp(22), dp(36));
        scroll.addView(body);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(scroll);
        TextView eyebrow = text("ON-DEVICE RESEARCH", 11, GREEN); eyebrow.setLetterSpacing(.16f); body.addView(eyebrow);
        TextView title = text("ScreenMatch Lab", 30, INK); title.setTypeface(null, Typeface.BOLD); marginAdd(body, title, 8);
        marginAdd(body, text("화면을 비교하고,\n글자와 주소를 확인해요.", 19, INK), 9);
        marginAdd(body, text("5개 브랜드 · 두 가지 검색 방식 · 한국어 + 영어\n이미지 검색과 OCR은 휴대폰 안에서 처리", 13, MUTED), 12);

        LinearLayout actionCard = card(body, 24);
        TextView flow = text("01  이미지 검색     →     02  OCR", 13, GREEN); flow.setTypeface(null, Typeface.BOLD); actionCard.addView(flow);
        mode = new Switch(this); mode.setId(R.id.main_mode); mode.setText("자동 검사 모드");
        mode.setChecked(AppSettings.automatic(this)); marginAdd(actionCard, mode, 12);
        modeHelp = text("", 14, INK); marginAdd(actionCard, modeHelp, 10);
        startButton = button("현재 화면 검사 준비", GREEN, Color.WHITE);
        startButton.setContentDescription("현재 화면 검사 준비"); startButton.setOnClickListener(v -> prepareCapture());
        marginAdd(actionCard, startButton, 18);
        Button browser = button("테스트 브라우저 열기", Color.rgb(222,241,232), INK);
        browser.setId(R.id.open_browser); browser.setOnClickListener(v -> openBrowser()); marginAdd(actionCard, browser, 9);
        status = text("준비됨 · 검색·OCR은 기기 내 실행", 12, MUTED); marginAdd(actionCard, status, 10);
        notificationHint = text("검사 결과는 소리·진동 없는 알림으로 표시합니다.", 12, MUTED);
        notificationHint.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));
        marginAdd(actionCard, notificationHint, 9);
        mode.setOnCheckedChangeListener((v, automatic) -> {
            AppSettings.automatic(this, automatic);
            if (automatic) stopService(new Intent(this, CaptureService.class));
            renderState();
        });

        LinearLayout analysisSettings=card(body,14);
        TextView analysisTitle=text("검색 방식과 OCR 범위",18,INK);analysisTitle.setTypeface(null,Typeface.BOLD);analysisSettings.addView(analysisTitle);
        searchModelButton=button("",Color.rgb(222,241,232),INK);searchModelButton.setId(R.id.search_model_button);
        searchModelButton.setOnClickListener(v->{
            SearchModel[] models=SearchModel.values();String[] titles=Arrays.stream(models).map(m->m.label).toArray(String[]::new);
            new AlertDialog.Builder(this).setTitle("검색 방식 선택").setSingleChoiceItems(titles,AppSettings.model(this).ordinal(),(dialog,index)->{
                AppSettings.model(this,models[index]);refreshScanSettings();dialog.dismiss();
            }).setNegativeButton("취소",null).show();
        });marginAdd(analysisSettings,searchModelButton,12);
        searchModelHelp=text("",13,MUTED);marginAdd(analysisSettings,searchModelHelp,6);
        ocrRegionButton=button("",Color.rgb(222,241,232),INK);ocrRegionButton.setId(R.id.ocr_region_button);
        ocrRegionButton.setOnClickListener(v->OcrRegionDialog.show(this,AppSettings.ocrRegion(this),region->{AppSettings.ocrRegion(this,region);refreshScanSettings();}));
        marginAdd(analysisSettings,ocrRegionButton,12);ocrRegionHelp=text("",13,MUTED);marginAdd(analysisSettings,ocrRegionHelp,6);
        marginAdd(analysisSettings,text("설정 변경은 다음 검사부터 적용됩니다. 결과에는 검사에 사용한 방식과 범위가 표시됩니다.",12,MUTED),9);

        LinearLayout background = card(body,14);
        TextView backgroundTitle = text("외부 브라우저 자동 검사",18,INK); backgroundTitle.setTypeface(null,Typeface.BOLD); background.addView(backgroundTitle);
        marginAdd(background,text("Chrome·삼성 인터넷을 볼 때 5초 간격으로 검사합니다. 다른 앱에서는 대기하며, 분석이나 말풍선 표시 중인 주기는 건너뜁니다.",13,MUTED),8);
        backgroundButton = button("백그라운드 검사 시작",GREEN,Color.WHITE); backgroundButton.setId(R.id.background_start);
        backgroundButton.setOnClickListener(v -> prepareBackground()); marginAdd(background,backgroundButton,12);
        backgroundStatus = text(BackgroundState.message,12,MUTED); backgroundStatus.setId(R.id.background_status); marginAdd(background,backgroundStatus,8);
        popupHint = text("",12,MUTED); marginAdd(background,popupHint,8);
        Button popupPermission = button("말풍선 표시 권한 설정",Color.rgb(222,241,232),INK); popupPermission.setId(R.id.popup_permission);
        popupPermission.setOnClickListener(v -> startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:" + getPackageName())),POPUP_OVERLAY));
        marginAdd(background,popupPermission,8);

        LinearLayout settings = card(body, 14);
        thresholdLabel = text("", 14, INK);thresholdLabel.setId(R.id.threshold_label); settings.addView(thresholdLabel);
        SeekBar seek = new SeekBar(this);thresholdSeek=seek;seek.setId(R.id.threshold_seek); seek.setMax(100); seek.setProgress(Math.round(threshold * 100)); seek.setContentDescription("유사도 임계값");
        marginAdd(settings, seek, 4);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int value, boolean user) {
                if (user) { AppSettings.threshold(MainActivity.this,value/100f);refreshScanSettings(); }
            }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        thresholdHint=text("",12,MUTED);marginAdd(settings,thresholdHint,4);
        Button resetThreshold=button("선택한 모델의 기준값 복원",Color.rgb(241,244,241),INK);
        resetThreshold.setOnClickListener(v->{SearchModel model=AppSettings.model(this);AppSettings.threshold(this,model,model.defaultThreshold);refreshScanSettings();});marginAdd(settings,resetThreshold,8);
        refreshScanSettings();
        resultArea = new LinearLayout(this); resultArea.setOrientation(LinearLayout.VERTICAL); body.addView(resultArea);
        TextView details = text("이 앱의 검사 범위 보기", 13, GREEN); details.setPadding(0, dp(24), 0, dp(8));
        details.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("실험 앱 안내")
            .setMessage("1차: YOLO 방식은 로고를 검출해 참조 24개와 비교합니다. VisualPhishNet 학생은 화면 상단 정사각형을 참조 30개와 비교합니다.\n2차: 선택한 범위에서 한국어·영어 OCR을 항상 실행합니다. 범위를 줄이면 바깥의 글자와 주소는 읽지 않습니다.\n판정: 선택한 모델의 기준을 넘은 브랜드 후보와 OCR 주소를 비교합니다. 주소가 없거나 여러 개이면 보류합니다.\n\n등록 도메인\n네이버: naver.com\n경찰청: police.go.kr\n국민건강보험: nhis.or.kr\n정부24: gov.kr\nCJ대한통운: cjlogistics.com\n\nOCR 주소는 실제 접속 주소를 인증하지 않습니다. 검색 결과나 OCR 오류는 오탐을 만들 수 있습니다. 실제 피싱 탐지율을 검증한 제품은 아닙니다.")
            .setPositiveButton("확인", null).show());
        body.addView(details);
    }
    private void refreshScanSettings() {
        SearchModel model=AppSettings.model(this);OcrRegion region=AppSettings.ocrRegion(this);threshold=AppSettings.threshold(this,model);
        if(searchModelButton!=null){searchModelButton.setText(model.label);searchModelHelp.setText(model.description);}
        if(ocrRegionButton!=null){ocrRegionButton.setText("OCR 범위 · "+region.label());ocrRegionHelp.setText(region.description());}
        if(thresholdLabel!=null){thresholdLabel.setText(String.format(Locale.KOREA,"%s · 후보 기준 %.4f",model.label,threshold));thresholdSeek.setProgress(Math.round(threshold*100));
            thresholdHint.setText(String.format(Locale.KOREA,"모델별로 기준을 저장합니다. 선택한 모델의 초기값은 %.4f입니다. 유사도는 피싱 확률이 아닙니다.",model.defaultThreshold));}
    }
    private void prepareCapture() {
        if (AppSettings.automatic(this)) { openBrowser(); return; }
        boolean backgroundWasRunning = BackgroundState.running;
        if (backgroundWasRunning) stopService(new Intent(this, BackgroundCaptureService.class));
        if (ScanState.get().busy() && !backgroundWasRunning) {
            startService(new Intent(this, CaptureService.class).setAction(CaptureService.CANCEL)); return;
        }
        if (!Settings.canDrawOverlays(this)) {
            new AlertDialog.Builder(this).setTitle("화면 검사 버튼 표시")
                .setMessage("다른 앱을 보면서 검사를 시작할 수 있도록 ‘다른 앱 위에 표시’를 허용해 주세요.")
                .setPositiveButton("설정 열기", (d,w) -> startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())), OVERLAY))
                .setNegativeButton("취소", null).show();
            return;
        }
        requestCapture();
    }
    private void openBrowser() {
        stopService(new Intent(this, CaptureService.class));
        startActivity(new Intent(this, BrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }
    private void requestCapture() {
        requestCapture(CAPTURE);
    }
    private void requestCapture(int requestCode) {
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        Intent request = Build.VERSION.SDK_INT >= 34 ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) : manager.createScreenCaptureIntent();
        startActivityForResult(request, requestCode);
    }
    private void prepareBackground() {
        if (BackgroundState.running) { stopService(new Intent(this,BackgroundCaptureService.class)); return; }
        if (!ForegroundBrowser.hasAccess(this)) {
            new AlertDialog.Builder(this).setTitle("브라우저 사용 여부 확인")
                .setMessage("Chrome·삼성 인터넷이 앞에 있는지 확인하려면 ‘사용정보 접근 허용’이 필요합니다. 앱 전환 기록의 앱 이름만 확인하며, 이 권한으로 웹페이지 내용이나 주소를 읽지 않습니다. 설정에서 ScreenMatch Lab을 허용해 주세요.")
                .setPositiveButton("설정 열기",(d,w) -> startActivityForResult(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,Uri.parse("package:" + getPackageName())),BACKGROUND_USAGE))
                .setNegativeButton("취소",null).show(); return;
        }
        if (!Settings.canDrawOverlays(this)) {
            new AlertDialog.Builder(this).setTitle("4초 결과 말풍선 표시")
                .setMessage("다른 앱 위에 검사 결과를 소리·진동 없이 4초간 표시합니다. ‘다른 앱 위에 표시’를 허용해 주세요. 말풍선을 누르면 상세 결과를 엽니다.")
                .setPositiveButton("설정 열기",(d,w) -> startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:" + getPackageName())),BACKGROUND_OVERLAY))
                .setNegativeButton("취소",null).show(); return;
        }
        stopService(new Intent(this,CaptureService.class));
        requestCapture(BACKGROUND_CAPTURE);
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == BACKGROUND_USAGE || request == BACKGROUND_OVERLAY) {
            boolean allowed = request == BACKGROUND_USAGE ? ForegroundBrowser.hasAccess(this) : Settings.canDrawOverlays(this);
            if (allowed) prepareBackground();
            else BackgroundState.set(false,"필요한 권한을 허용한 뒤 다시 시작해 주세요.");
        }
        if (request == BACKGROUND_CAPTURE) {
            if (result != RESULT_OK || data == null) { BackgroundState.set(false,"화면 캡처를 취소했습니다. 다시 시작할 수 있습니다."); return; }
            try {
                startForegroundService(new Intent(this,BackgroundCaptureService.class).setAction(BackgroundCaptureService.START)
                    .putExtra("result",result).putExtra("consent",data));
                moveTaskToBack(true);
            } catch (Exception error) { BackgroundState.set(false,"시작 실패: " + error.getMessage()); }
        }
        if (request == OVERLAY) {
            if (Settings.canDrawOverlays(this)) requestCapture();
            else status.setText("표시 권한을 허용하면 화면 검사를 시작할 수 있습니다.");
        }
        if (request == CAPTURE) {
            if (result != RESULT_OK || data == null) { status.setText("화면 캡처를 취소했습니다. 다시 시작할 수 있습니다."); return; }
            selectedHost = null;
            ScanState.phase("ARMED");
            try {
                startForegroundService(new Intent(this, CaptureService.class).setAction(CaptureService.START).putExtra("result", result).putExtra("consent", data));
                moveTaskToBack(true);
            } catch (Exception error) {
                ScanState.error("검사를 시작하지 못했습니다: " + error.getMessage());
            }
        }
    }
    private void renderState() {
        if (status == null || isDestroyed()) return;
        ScanState.Snapshot state = ScanState.get();
        boolean automatic = AppSettings.automatic(this);
        if (backgroundButton != null) {
            backgroundButton.setText(BackgroundState.running ? "백그라운드 검사 중지" : "백그라운드 검사 시작");
            backgroundStatus.setText(BackgroundState.message);
            popupHint.setText(Settings.canDrawOverlays(this)
                ? "모든 결과를 상단 말풍선으로 4초간 표시 · 소리/진동 없음"
                : "말풍선 표시 권한이 필요합니다. 허용 전에는 기존 결과 알림을 사용합니다.");
        }
        modeHelp.setText(automatic
            ? "앱 안의 테스트 브라우저에서 새 페이지 로딩이 끝나면 검사합니다. 스크롤은 검사하지 않습니다."
            : "다른 앱에서는 떠 있는 ‘화면 검사’ 버튼으로 촬영합니다. 테스트 브라우저에서도 수동 검사할 수 있습니다.");
        notificationHint.setText(getSystemService(NotificationManager.class).areNotificationsEnabled()
            ? "모든 검사 결과를 무음 알림으로 표시합니다. · 알림 설정"
            : "결과 알림이 꺼져 있습니다. 눌러서 알림을 허용하세요.");
        String label = switch (state.phase) {
            case "ARMED" -> "대기 중 · 검사할 화면에서 떠 있는 버튼을 누르세요.";
            case "CAPTURING" -> "화면 한 장을 캡처하고 있습니다.";
            case "SEARCH" -> "01 · "+(state.config==null?"이미지 검색":state.config.model.label)+" 중";
            case "OCR" -> "02 · 검색 완료, 한국어·영어 OCR 실행 중";
            case "DONE" -> "완료 · 아래에서 검색 후보와 OCR 결과를 확인하세요.";
            case "ERROR" -> state.error;
            default -> "준비됨 · 검색·OCR은 기기 내 실행";
        };
        status.setText(label); startButton.setText(automatic ? "자동 검사 브라우저 열기" : state.busy() && !BackgroundState.running ? "검사 중지" : "현재 화면 검사 준비");
        renderResults();
        if ("DONE".equals(state.phase) && renderedSnapshot != state) {
            scroll.post(() -> scroll.smoothScrollTo(0, resultArea.getTop()));
        }
        renderedSnapshot = state;
    }
    private void renderResults() {
        if (resultArea == null) return;
        resultArea.removeAllViews();
        ScanState.Snapshot state = ScanState.lastResult();
        if (state == null) state = ScanState.get();
        if (state.screenshot == null) return;
        SearchModel resultModel=state.config==null?SearchModel.YOLO:state.config.model;
        OcrRegion resultRegion=state.config==null?OcrRegion.FULL:state.config.ocrRegion;
        if (!Objects.equals(lastScreenshot, state.screenshot) || "SEARCH".equals(state.phase)) selectedHost = null;
        lastScreenshot = state.screenshot;
        if (previewBitmap != null) { previewBitmap.recycle(); previewBitmap = null; }
        BitmapFactory.Options opts = new BitmapFactory.Options(); opts.inSampleSize = 2;
        previewBitmap = BitmapFactory.decodeFile(state.screenshot, opts);
        if (previewBitmap != null) {
            LinearLayout imageCard = card(resultArea, 18);
            imageCard.addView(text("최근 검사 화면 · 녹색 테두리가 OCR 범위", 13, MUTED));
            OcrRegionPreview image=new OcrRegionPreview(this);image.setBitmap(previewBitmap);image.setRegion(resultRegion);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, dp(210)); ip.topMargin = dp(10); imageCard.addView(image, ip);
        }
        LinearLayout search = card(resultArea, 14);
        search.addView(text("01  "+resultModel.label, 18, INK));
        marginAdd(search, text(state.searchMs > 0 ? String.format(Locale.KOREA, "참조 %d개 · %.2f초 · 검사 기준 %.4f",resultModel.referenceCount,state.searchMs/1000.0,state.config==null?threshold:state.config.threshold) : "검색을 진행하고 있습니다.", 12, MUTED), 5);
        if (!"SEARCH".equals(state.phase) && state.searchError.isEmpty() && state.matches.isEmpty())
            marginAdd(search, text(resultModel==SearchModel.YOLO?"로고를 찾지 못해 브랜드 판단을 보류합니다.":"검색 후보가 없어 브랜드 판단을 보류합니다.", 13, MUTED), 10);
        if (!state.searchError.isEmpty()) marginAdd(search, text(state.searchError, 13, Color.rgb(164, 63, 36)), 10);
        for (int i = 0; i < Math.min(5, state.matches.size()); i++) {
            VisualSearch.Match match = state.matches.get(i);
            LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(0, dp(12), 0, dp(8));
            ImageView thumb = new ImageView(this); thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
            try (InputStream stream = getAssets().open(match.thumbnail)) {
                thumb.setImageDrawable(Drawable.createFromStream(stream, null));
            } catch (Exception ignored) {}
            row.addView(thumb, new LinearLayout.LayoutParams(dp(49), dp(70)));
            LinearLayout desc = new LinearLayout(this); desc.setOrientation(LinearLayout.VERTICAL); desc.setPadding(dp(12),0,0,0);
            TextView name = text((i+1) + "  " + match.brandName, 15, INK); name.setTypeface(null, Typeface.BOLD); desc.addView(name);
            marginAdd(desc, text(match.pageType, 12, MUTED), 3);
            marginAdd(desc, text(String.format(Locale.KOREA, "유사도 %.4f", match.similarity), 13, GREEN), 4);
            row.addView(desc, new LinearLayout.LayoutParams(0,-2,1)); search.addView(row);
        }
        if (state.ocr == null) {
            if (!state.error.isEmpty()) { LinearLayout failure = card(resultArea, 14); failure.addView(text("판단 보류 · " + state.error, 14, INK)); }
            return;
        }
        List<String> hosts = state.ocr.hosts;
        LinearLayout verdict = card(resultArea, 14);
        DomainRules.Assessment assessment = ResultAssessment.assess(state, threshold, selectedHost);
        int riskColor = "SUSPICIOUS".equals(assessment.status) ? Color.rgb(172, 63, 34) : GREEN;
        TextView verdictTitle = text(assessment.title, 20, riskColor); verdictTitle.setTypeface(null, Typeface.BOLD); verdict.addView(verdictTitle);
        marginAdd(verdict, text(assessment.detail, 14, INK), 10);
        marginAdd(verdict, text("화면에서 읽은 주소 후보로 비교한 실험 결과입니다.", 12, MUTED), 10);
        resultArea.removeView(verdict);
        resultArea.addView(verdict, 0);

        LinearLayout ocr = card(resultArea, 14); ocr.addView(text("02  한국어·영어 OCR", 18, INK));
        marginAdd(ocr, text(String.format(Locale.KOREA, "%s · %.2f초\n%s",resultRegion.label(),state.ocrMs/1000.0,resultRegion.description()), 12, MUTED), 5);
        if (!state.ocr.warning.isEmpty()) marginAdd(ocr, text(state.ocr.warning, 12, MUTED), 8);
        marginAdd(ocr, text("비교할 주소", 14, INK), 15);
        if (hosts.isEmpty()) marginAdd(ocr, text("인식한 주소가 없습니다.", 13, MUTED), 8);
        else for (String host : hosts) {
            boolean selected = host.equals(selectedHost) || (selectedHost == null && hosts.size() == 1);
            Button chip = button((selected ? "✓  " : "○  ") + host, selected ? Color.rgb(222, 241, 232) : Color.rgb(241, 244, 241), INK);
            chip.setOnClickListener(v -> { selectedHost = host; renderResults(); }); marginAdd(ocr, chip, 7);
        }
        marginAdd(ocr, text("인식한 글자", 14, INK), 16);
        String primary = state.ocr.koreanText.trim().isEmpty() ? state.ocr.latinText : state.ocr.koreanText;
        TextView recognized = text(primary.trim().isEmpty() ? "인식한 글자가 없습니다." : primary, 13, INK); recognized.setTextIsSelectable(true);
        marginAdd(ocr, recognized, 10);
        if (!state.ocr.latinText.equals(primary) && !state.ocr.latinText.trim().isEmpty()) {
            TextView extra = text("영문 인식 결과도 보기", 13, GREEN); marginAdd(ocr, extra, 15);
            TextView latinText = text(state.ocr.latinText, 13, INK); latinText.setTextIsSelectable(true); latinText.setVisibility(View.GONE); marginAdd(ocr, latinText, 8);
            extra.setOnClickListener(v -> latinText.setVisibility(latinText.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
        }
    }
    private LinearLayout card(LinearLayout parent, int top) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(18),dp(18),dp(18),dp(18));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(Color.WHITE); bg.setCornerRadius(dp(20)); bg.setStroke(dp(1),Color.rgb(225,231,225)); card.setBackground(bg);
        marginAdd(parent, card, top); return card;
    }
    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color); view.setLineSpacing(dp(3),1); return view;
    }
    private Button button(String title, int color, int textColor) {
        Button button = new Button(this); button.setText(title); button.setAllCaps(false); button.setTextSize(14); button.setTextColor(textColor);
        button.setMinHeight(dp(50)); button.setPadding(dp(10),dp(8),dp(10),dp(8));
        GradientDrawable background = new GradientDrawable(); background.setColor(color); background.setCornerRadius(dp(13)); button.setBackground(background); return button;
    }
    private void marginAdd(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2); params.topMargin = dp(top); parent.addView(view,params);
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
