package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.net.http.SslError;
import android.os.*;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.*;
import android.widget.*;

/** Navigation-driven capture: scrolling never schedules a scan. */
public final class BrowserActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NavigationGate navigation = new NavigationGate();
    private WebView web;
    private EditText address;
    private Switch mode;
    private Button capture, compactCapture;
    private LinearLayout toolbar, compactControls;
    private TextView status;
    private ProgressBar progress;
    private volatile boolean visible, destroyed, automatic;
    private volatile long generation, activeJob = -1;
    private long nextJob;
    private boolean loading, loadFailed, preparing, processing, editing, toolbarCollapsed, changingToolbar;
    private long toolbarRevision;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        automatic = AppSettings.automatic(this);
        toolbarCollapsed = saved != null && saved.getBoolean("toolbar_collapsed", false);
        buildUi();
        String initial = saved == null ? getIntent().getStringExtra("start_url") : saved.getString("url");
        if (initial != null && !initial.equals("about:blank")) navigate(initial);
    }
    private void buildUi() {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(244,246,244));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        toolbar = new LinearLayout(this); toolbar.setOrientation(LinearLayout.VERTICAL); toolbar.setId(R.id.browser_toolbar);
        root.addView(toolbar, new LinearLayout.LayoutParams(-1,-2));
        LinearLayout controls = new LinearLayout(this); controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(dp(8),0,dp(8),0); toolbar.addView(controls);
        Button back = smallButton("‹", "이전 페이지");
        back.setOnClickListener(v -> { if (web.canGoBack()) web.goBack(); else finish(); }); controls.addView(back, new LinearLayout.LayoutParams(dp(44),dp(48)));
        Button reload = smallButton("↻", "페이지 새로고침");
        reload.setOnClickListener(v -> { if (isWebUrl(web.getUrl())) web.reload(); }); controls.addView(reload, new LinearLayout.LayoutParams(dp(44),dp(48)));
        mode = new Switch(this); mode.setId(R.id.browser_mode); mode.setText("자동 검사"); mode.setChecked(automatic);
        controls.addView(mode, new LinearLayout.LayoutParams(0,dp(48),1));
        Button results = smallButton("결과", "최근 검사 결과");
        results.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("show_result", true)));
        controls.addView(results, new LinearLayout.LayoutParams(dp(64),dp(48)));
        Button collapse = smallButton("접기", "상단 도구 접기"); collapse.setId(R.id.browser_collapse);
        collapse.setOnClickListener(v -> setToolbarCollapsed(true)); controls.addView(collapse, new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout urlRow = new LinearLayout(this); urlRow.setPadding(dp(10),0,dp(10),0); urlRow.setGravity(Gravity.CENTER_VERTICAL); toolbar.addView(urlRow);
        address = new EditText(this); address.setId(R.id.browser_address); address.setSingleLine(true);
        address.setHint("https:// 주소 입력"); address.setTextSize(15); address.setSelectAllOnFocus(true);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO); urlRow.addView(address, new LinearLayout.LayoutParams(0,dp(48),1));
        Button go = smallButton("이동", "입력한 주소로 이동"); go.setOnClickListener(v -> navigate(address.getText().toString()));
        urlRow.addView(go, new LinearLayout.LayoutParams(dp(60),dp(48)));
        address.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_GO) { navigate(address.getText().toString()); return true; }
            return false;
        });
        address.setOnFocusChangeListener((v, focus) -> {
            editing = focus; if (compactCapture != null) updateControls(); if (!focus) scheduleAutomatic();
        });
        LinearLayout info = new LinearLayout(this); info.setPadding(dp(12),0,dp(8),0); info.setGravity(Gravity.CENTER_VERTICAL); toolbar.addView(info);
        status = new TextView(this); status.setTextSize(12); status.setTextColor(Color.rgb(30,70,60));
        status.setText("주소를 입력하세요 · 결과 알림은 무음입니다.");
        info.addView(status, new LinearLayout.LayoutParams(0,dp(50),1));
        capture = smallButton("이 화면 검사", "브라우저 화면 수동 검사"); capture.setId(R.id.browser_capture);
        capture.setOnClickListener(v -> capturePage(false)); info.addView(capture, new LinearLayout.LayoutParams(dp(110),dp(48)));
        TextView demoHint = new TextView(this); demoHint.setText("모의 피싱 테스트 · 로컬 화면 · 입력/전송 없음");
        demoHint.setTextSize(11); demoHint.setTextColor(Color.rgb(135,65,30)); demoHint.setPadding(dp(12),0,dp(12),0);
        toolbar.addView(demoHint);
        LinearLayout demos = new LinearLayout(this); demos.setId(R.id.browser_mock_sites); demos.setPadding(dp(8),0,dp(8),0);
        toolbar.addView(demos, new LinearLayout.LayoutParams(-1,dp(48)));
        for (MockSites.Site site : MockSites.ALL) {
            Button button = smallButton(site.label, site.label + " 모의 피싱 페이지 열기"); button.setTag(site.brandId);
            button.setOnClickListener(v -> navigate(site.url()));
            demos.addView(button, new LinearLayout.LayoutParams(0,dp(48),1));
        }
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); progress.setMax(100);
        progress.setVisibility(View.GONE); toolbar.addView(progress, new LinearLayout.LayoutParams(-1,dp(3)));
        FrameLayout page = new FrameLayout(this); root.addView(page, new LinearLayout.LayoutParams(-1,0,1));
        web = new WebView(this); web.setId(R.id.browser_view); web.setFocusableInTouchMode(true);
        page.addView(web, new FrameLayout.LayoutParams(-1,-1));
        compactControls = new LinearLayout(this); compactControls.setId(R.id.browser_compact_controls);
        FrameLayout.LayoutParams compactPosition = new FrameLayout.LayoutParams(-2,dp(48),Gravity.TOP | Gravity.END);
        compactPosition.setMargins(dp(6),dp(6),dp(6),0); page.addView(compactControls, compactPosition);
        compactCapture = smallButton("검사", "접힌 화면 검사"); compactCapture.setId(R.id.browser_compact_capture);
        compactCapture.setOnClickListener(v -> capturePage(false)); compactControls.addView(compactCapture, new LinearLayout.LayoutParams(dp(56),-1));
        Button expand = smallButton("펼치기", "상단 도구 펼치기"); expand.setId(R.id.browser_expand);
        expand.setOnClickListener(v -> setToolbarCollapsed(false)); compactControls.addView(expand, new LinearLayout.LayoutParams(dp(68),-1));
        toolbar.setVisibility(toolbarCollapsed ? View.GONE : View.VISIBLE);
        compactControls.setVisibility(toolbarCollapsed ? View.VISIBLE : View.GONE);
        web.getSettings().setJavaScriptEnabled(true); web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false); web.getSettings().setAllowContentAccess(false);
        web.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.getSettings().setSupportMultipleWindows(false);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int value) { progress.setProgress(value); }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return MockSites.intercept(getAssets(), request.getUrl(), request.getMethod());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (isWebUrl(request.getUrl().toString())) return false;
                Toast.makeText(BrowserActivity.this, "테스트 브라우저는 http·https 주소만 지원합니다.", Toast.LENGTH_SHORT).show();
                return true;
            }
            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                cancelPreparation();
                generation = navigation.started(url); loading = true; loadFailed = false;
                address.setText(url); address.setSelection(0);
                progress.setVisibility(View.VISIBLE); status.setText("새 페이지 로딩 중…"); updateControls();
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (loadFailed || !navigation.finished(url, view.getUrl())) return;
                loading = false; progress.setVisibility(View.GONE);
                if (!editing) { address.setText(view.getUrl()); address.setSelection(0); }
                status.setText(automatic ? "로딩 완료 · 자동 검사 대기" : "로딩 완료 · 수동 검사 모드");
                updateControls(); scheduleAutomatic();
            }
            @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                // Same-document route changes have no onPageFinished callback. Fragment-only
                // jumps are excluded, so moving to an anchor is not treated as a new page.
                if (!loading && isWebUrl(url) && !NavigationGate.documentUrl(url).equals(navigation.url())) {
                    cancelPreparation(); generation = navigation.started(url);
                    navigation.finished(url, view.getUrl());
                    if (!editing) { address.setText(url); address.setSelection(0); }
                    scheduleAutomatic();
                }
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) loadingFailed("페이지 로딩 실패: " + error.getDescription());
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (request.isForMainFrame()) loadingFailed("페이지 오류: HTTP " + response.getStatusCode());
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel(); loadingFailed("인증서 오류로 페이지를 열지 않았습니다.");
            }
        });
        mode.setOnCheckedChangeListener((v, checked) -> {
            automatic = checked; AppSettings.automatic(this, checked); cancelPreparation();
            status.setText(checked ? "자동 모드 · 페이지 로딩 완료 후 검사" : "수동 모드 · 버튼을 눌러 검사");
            updateControls(); scheduleAutomatic();
        });
        web.requestFocus(); updateControls();
    }
    private void setToolbarCollapsed(boolean collapsed) {
        if (toolbarCollapsed == collapsed) return;
        // Resizing is not navigation. Only resume an uninspected page's pending auto scan.
        // If capture preparation is in flight, wait for the new layout before capturing.
        changingToolbar = true;
        long revision = ++toolbarRevision;
        cancelPreparation();
        toolbarCollapsed = collapsed;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(), 0);
        web.requestFocus();
        toolbar.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        compactControls.setVisibility(collapsed ? View.VISIBLE : View.GONE);
        updateControls();
        web.postOnAnimation(() -> web.postOnAnimation(() -> {
            if (destroyed || toolbarRevision != revision) return;
            changingToolbar = false; updateControls(); scheduleAutomatic();
        }));
    }
    private void navigate(String value) {
        String url = value.trim(); if (url.isEmpty()) return;
        if (!url.contains("://")) url = "https://" + url;
        if (!isWebUrl(url)) { address.setError("http·https 주소를 입력해 주세요."); return; }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(), 0);
        web.requestFocus(); web.loadUrl(url);
    }
    private static boolean isWebUrl(String value) {
        if (value == null) return false;
        Uri uri = Uri.parse(value);
        return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
            && uri.getHost() != null && uri.getUserInfo() == null;
    }
    private void loadingFailed(String message) {
        generation = navigation.started(web.getUrl());
        loadFailed = true; loading = false; cancelPreparation();
        progress.setVisibility(View.GONE); status.setText(message); updateControls();
    }
    private void scheduleAutomatic() {
        if (visible && automatic && !editing && !loading && !loadFailed && !processing && navigation.ready() >= 0) capturePage(true);
    }
    private void capturePage(boolean wasAutomatic) {
        if (!visible || changingToolbar || processing || loading || loadFailed || editing || !isWebUrl(web.getUrl()) || !navigation.isCurrent(generation)) return;
        final long token = generation, job = ++nextJob;
        activeJob = job; preparing = true; processing = true; updateControls();
        status.setText("검사할 화면 준비 중…");
        Runnable timeout = () -> {
            if (activeJob == job && preparing) {
                preparing = false; processing = false; activeJob = -1;
                navigation.inspected(token); status.setText("화면 준비에 실패했습니다. 수동 검사 또는 새로고침으로 다시 시도하세요."); updateControls();
            }
        };
        main.postDelayed(timeout, 8000);
        web.postVisualStateCallback(job, new WebView.VisualStateCallback() {
            @Override public void onComplete(long requestId) {
                web.postOnAnimation(() -> web.postOnAnimation(() -> {
                    if (!valid(job, token, wasAutomatic)) { abandonPreparation(job); return; }
                    View decor = getWindow().getDecorView();
                    if (decor.getWidth() <= 0 || decor.getHeight() <= 0) { abandonPreparation(job); return; }
                    Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
                    try {
                        PixelCopy.request(getWindow(), bitmap, code -> {
                            main.removeCallbacks(timeout);
                            if (code != PixelCopy.SUCCESS || !valid(job, token, wasAutomatic)) {
                                bitmap.recycle();
                                if (code != PixelCopy.SUCCESS && generation == token) navigation.inspected(token);
                                abandonPreparation(job); return;
                            }
                            preparing = false;
                            ScanPipeline.submit(BrowserActivity.this, bitmap, new ScanPipeline.Observer() {
                                @Override public boolean isCurrent() { return valid(job, token, wasAutomatic); }
                                @Override public void progress(String phase) { status.setText("SEARCH".equals(phase) ? "이미지 검색 중…" : "한국어·영어 OCR 중…"); }
                                @Override public void finished(ScanState.Snapshot result) {
                                    if (activeJob != job) return;
                                    activeJob = -1; processing = false;
                                    if (result != null) {
                                        navigation.inspected(token);
                                        status.setText(ResultAssessment.notificationTitle(ResultAssessment.assess(result, AppSettings.threshold(BrowserActivity.this), null)) + " · 결과에서 상세 확인");
                                    }
                                    if (!destroyed) { updateControls(); scheduleAutomatic(); }
                                }
                            });
                        }, main);
                    } catch (Exception error) {
                        bitmap.recycle(); main.removeCallbacks(timeout); navigation.inspected(token);
                        status.setText("화면 캡처 실패: " + error.getMessage()); abandonPreparation(job);
                    }
                }));
            }
        });
    }
    private boolean valid(long job, long token, boolean wasAutomatic) {
        return !destroyed && visible && activeJob == job && generation == token && (!wasAutomatic || automatic);
    }
    private void cancelPreparation() {
        if (preparing) { activeJob = -1; preparing = false; processing = false; }
    }
    private void abandonPreparation(long job) {
        if (activeJob == job && preparing) {
            cancelPreparation(); updateControls(); scheduleAutomatic();
        }
    }
    private void updateControls() {
        capture.setVisibility(automatic ? View.GONE : View.VISIBLE);
        boolean enabled = !changingToolbar && !processing && !loading && !loadFailed && !editing && web != null && isWebUrl(web.getUrl());
        capture.setEnabled(enabled); compactCapture.setEnabled(enabled);
    }
    @Override protected void onResume() {
        super.onResume(); visible = true;
        automatic = AppSettings.automatic(this); mode.setChecked(automatic); web.onResume(); scheduleAutomatic();
    }
    @Override protected void onPause() {
        visible = false; cancelPreparation(); web.onPause();
        if (processing) ScanState.phase("IDLE");
        super.onPause();
    }
    @Override protected void onDestroy() {
        destroyed = true; visible = false; main.removeCallbacksAndMessages(null);
        ((android.view.ViewGroup)web.getParent()).removeView(web); web.destroy(); super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out); out.putString("url", web.getUrl()); out.putBoolean("toolbar_collapsed", toolbarCollapsed);
    }
    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else super.onBackPressed(); }
    private Button smallButton(String text, String description) {
        Button b = new Button(this); b.setText(text); b.setTextSize(12); b.setAllCaps(false);
        b.setPadding(dp(2),0,dp(2),0); b.setContentDescription(description); return b;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
