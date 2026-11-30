package kr.screenmatch.lab;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.widget.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ScanSettingsTest {
    private final Instrumentation inst=InstrumentationRegistry.getInstrumentation();
    private final Context app=inst.getTargetContext();
    private final UiDevice device=UiDevice.getInstance(inst);
    private Map<String,?> saved;
    @Before public void saveSettings(){saved=new HashMap<>(app.getSharedPreferences("MainActivity",0).getAll());}
    @After public void restoreSettings(){
        SharedPreferences.Editor edit=app.getSharedPreferences("MainActivity",0).edit().clear();
        for(Map.Entry<String,?> e:saved.entrySet()){
            Object v=e.getValue();String k=e.getKey();if(v instanceof String x)edit.putString(k,x);else if(v instanceof Float x)edit.putFloat(k,x);
            else if(v instanceof Boolean x)edit.putBoolean(k,x);else if(v instanceof Integer x)edit.putInt(k,x);else if(v instanceof Long x)edit.putLong(k,x);
        }assertTrue(edit.commit());
    }
    private Bitmap image(String name)throws Exception{
        try(InputStream in=inst.getContext().getAssets().open(name)){BitmapFactory.Options options=new BitmapFactory.Options();options.inScaled=false;return BitmapFactory.decodeStream(in,null,options);}
    }
    private ScanState.Snapshot scan(Bitmap bitmap,Runnable afterSubmit)throws Exception{
        CountDownLatch done=new CountDownLatch(1);AtomicReference<ScanState.Snapshot> value=new AtomicReference<>();
        ScanPipeline.submit(app,bitmap,new ScanPipeline.Observer(){public boolean isCurrent(){return true;}public void progress(String p){}
            public void finished(ScanState.Snapshot s){value.set(s);done.countDown();}});
        afterSubmit.run();assertTrue(done.await(60,TimeUnit.SECONDS));assertNotNull(value.get());assertEquals("",value.get().error);assertEquals("",value.get().searchError);return value.get();
    }
    private Object field(Object o,String name)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);}
    private void openRegion()throws Exception{
        assertTrue(new UiScrollable(new UiSelector().scrollable(true)).scrollIntoView(new UiSelector().resourceId("kr.screenmatch.lab:id/ocr_region_button")));
        device.findObject(By.res("kr.screenmatch.lab:id/ocr_region_button")).click();
    }
    private void same(List<VisualSearch.Match> a,List<VisualSearch.Match> b){assertEquals(a.size(),b.size());for(int i=0;i<a.size();i++){assertEquals(a.get(i).id,b.get(i).id);assertEquals(a.get(i).similarity,b.get(i).similarity,1e-6f);}}

    @Test public void upgradeDefaultsAndModelThresholdsStayIndependent(){
        assertTrue(app.getSharedPreferences("MainActivity",0).edit().remove("search_model").remove("ocr_region").remove("vp_student_threshold").putFloat("logo_threshold",.91f).commit());
        ScanConfig config=AppSettings.scanConfig(app);assertSame(SearchModel.YOLO,config.model);assertEquals(OcrRegion.FULL,config.ocrRegion);assertEquals(.91f,config.threshold,0);
        AppSettings.model(app,SearchModel.VP_STUDENT);assertEquals(VpStudentSearch.DEFAULT_THRESHOLD,AppSettings.threshold(app),0);
        AppSettings.threshold(app,.97f);AppSettings.model(app,SearchModel.YOLO);assertEquals(.91f,AppSettings.threshold(app),0);
        AppSettings.model(app,SearchModel.VP_STUDENT);assertEquals(.97f,AppSettings.threshold(app),0);
        AppSettings.ocrRegion(app,OcrRegion.BOTTOM20);assertEquals(OcrRegion.BOTTOM20,AppSettings.scanConfig(app).ocrRegion);
    }
    @Test public void switchingModelsReusesTheCorrectSessionsAndFailedVpLoadRetries()throws Exception{
        Bitmap bitmap=image("logo/naver_login_w390.png");
        Context bad=new ContextWrapper(app){@Override public Context getApplicationContext(){return this;}@Override public android.content.res.AssetManager getAssets(){throw new IllegalStateException("missing assets");}};
        try(SearchRuntime runtime=new SearchRuntime()){
            try{runtime.search(bad,bitmap,SearchModel.VP_STUDENT);fail();}catch(IllegalStateException expected){}
            assertNull(field(runtime,"vpSearch"));
            List<VisualSearch.Match> yolo=runtime.search(app,bitmap,SearchModel.YOLO);Object y=field(runtime,"visualSearch");Object ys=field(y,"session");
            List<VisualSearch.Match> vp=runtime.search(app,bitmap,SearchModel.VP_STUDENT);Object v=field(runtime,"vpSearch");Object vs=field(v,"session");
            same(yolo,runtime.search(app,bitmap,SearchModel.YOLO));same(vp,runtime.search(app,bitmap,SearchModel.VP_STUDENT));
            assertSame(y,field(runtime,"visualSearch"));assertSame(v,field(runtime,"vpSearch"));assertSame(ys,field(y,"session"));assertSame(vs,field(v,"session"));
            assertTrue(yolo.stream().allMatch(m->m.thumbnail.startsWith("logo_gallery/")));
            assertTrue(vp.stream().allMatch(m->m.thumbnail.startsWith("vp_gallery/")));
        }finally{bitmap.recycle();}
    }
    @Test public void bothModelsAndCropsUseRealPipelineAndRetainSubmittedSettings()throws Exception{
        for(SearchModel model:SearchModel.values()){
            AppSettings.model(app,model);AppSettings.threshold(app,model,model.defaultThreshold);AppSettings.ocrRegion(app,OcrRegion.FULL);
            ScanState.Snapshot full=scan(image("ocr-region/naver.png"),()->{});
            AppSettings.ocrRegion(app,OcrRegion.APP_ADDRESS);
            ScanState.Snapshot crop=scan(image("ocr-region/naver.png"),()->{AppSettings.model(app,model==SearchModel.YOLO?SearchModel.VP_STUDENT:SearchModel.YOLO);AppSettings.ocrRegion(app,OcrRegion.FULL);});
            assertSame(model,crop.config.model);assertEquals(model.defaultThreshold,crop.config.threshold,0);assertEquals(OcrRegion.APP_ADDRESS,crop.config.ocrRegion);
            assertTrue(full.ocr.hosts.toString(),full.ocr.hosts.contains("naver-demo.test"));assertTrue(crop.ocr.hosts.toString(),crop.ocr.hosts.contains("naver-demo.test"));same(full.matches,crop.matches);
            assertFalse(crop.ocr.koreanText.contains("자동 검사"));
        }
        OcrEngine.Result ocr=new OcrEngine.Result();ocr.hosts=List.of("naver.com");
        VisualSearch.Match match=new VisualSearch.Match(new JSONObject().put("brand_id","naver").put("brand_name","네이버"),.9f);
        ScanState.Snapshot old=new ScanState.Snapshot("DONE",null,"","",List.of(match),ocr,1,1,new ScanConfig(SearchModel.VP_STUDENT,.97f,OcrRegion.APP_ADDRESS));
        assertEquals("INCONCLUSIVE",ResultAssessment.assess(old,.1f,null).status);
    }
    @Test public void cropKeepsOriginalPixelsAndRejectsTinySelections()throws Exception{
        Bitmap image=image("ocr-region/naver.png");Bitmap crop=OcrInput.crop(image,OcrRegion.APP_ADDRESS);
        try{assertEquals(865,crop.getWidth());assertEquals(120,crop.getHeight());assertEquals(image.getPixel(21,264),crop.getPixel(0,0));
            assertSame(image,OcrInput.crop(image,OcrRegion.FULL));
            try{OcrInput.crop(image,new OcrRegion(0,0,1,1));fail();}catch(IllegalArgumentException expected){}
            assertFalse(image.isRecycled());
        }finally{crop.recycle();image.recycle();}
    }
    @Test public void settingsUiSavesCancelsAndSurvivesActivityRecreation()throws Exception{
        AppSettings.model(app,SearchModel.YOLO);AppSettings.ocrRegion(app,OcrRegion.FULL);AppSettings.automatic(app,false);
        scan(image("ocr-region/naver.png"),()->{});
        device.executeShellCommand("pm grant kr.screenmatch.lab android.permission.POST_NOTIFICATIONS");
        MainActivity activity=(MainActivity)inst.startActivitySync(new Intent(app,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            UiScrollable scroller=new UiScrollable(new UiSelector().scrollable(true));assertTrue(scroller.scrollIntoView(new UiSelector().resourceId("kr.screenmatch.lab:id/search_model_button")));
            device.findObject(By.res("kr.screenmatch.lab:id/search_model_button")).click();
            assertTrue(device.wait(Until.hasObject(By.text("검색 방식 선택")),3000));device.findObject(By.text("VisualPhishNet 학생")).click();inst.waitForIdleSync();
            assertSame(SearchModel.VP_STUDENT,AppSettings.model(app));
            openRegion();
            assertTrue(device.wait(Until.hasObject(By.res("kr.screenmatch.lab:id/ocr_preset")),3000));device.findObject(By.res("kr.screenmatch.lab:id/ocr_preset")).click();
            assertTrue(device.wait(Until.hasObject(By.text("앱 주소창 예시")),3000));device.findObject(By.text("앱 주소창 예시")).click();
            File folder=new File(app.getFilesDir(),"v08-ui");assertTrue(folder.isDirectory()||folder.mkdirs());
            device.takeScreenshot(new File(folder,"ocr-region-dialog.png"));
            device.findObject(By.res("android:id/button1")).click();inst.waitForIdleSync();assertEquals(OcrRegion.APP_ADDRESS,AppSettings.ocrRegion(app));
            // Editing then cancelling must not save a partial region.
            openRegion();
            assertTrue(device.wait(Until.hasObject(By.res("kr.screenmatch.lab:id/ocr_left")),3000));
            UiObject2 slider=device.findObject(By.res("kr.screenmatch.lab:id/ocr_left"));android.graphics.Rect bounds=slider.getVisibleBounds();device.click(bounds.centerX(),bounds.centerY());
            device.findObject(By.res("android:id/button2")).click();assertEquals(OcrRegion.APP_ADDRESS,AppSettings.ocrRegion(app));
            // A custom crop is persisted after a real seekbar gesture and Save.
            openRegion();
            assertTrue(device.wait(Until.hasObject(By.res("kr.screenmatch.lab:id/ocr_left")),3000));
            bounds=device.findObject(By.res("kr.screenmatch.lab:id/ocr_left")).getVisibleBounds();device.click(bounds.centerX(),bounds.centerY());
            device.findObject(By.res("android:id/button1")).click();OcrRegion custom=AppSettings.ocrRegion(app);assertNotEquals(OcrRegion.APP_ADDRESS,custom);assertTrue(custom.left<custom.right);
            Instrumentation.ActivityMonitor monitor=inst.addMonitor(MainActivity.class.getName(),null,false);MainActivity old=activity;inst.runOnMainSync(old::recreate);
            MainActivity recreated=(MainActivity)inst.waitForMonitorWithTimeout(monitor,5000);inst.removeMonitor(monitor);assertNotNull(recreated);activity=recreated;
            assertSame(SearchModel.VP_STUDENT,AppSettings.model(app));assertEquals(custom,AppSettings.ocrRegion(app));
            assertTrue(((Button)activity.findViewById(R.id.search_model_button)).getText().toString().contains("VisualPhishNet"));
            assertTrue(((Button)activity.findViewById(R.id.ocr_region_button)).getText().toString().contains("사용자 지정"));
            assertTrue(scroller.scrollIntoView(new UiSelector().resourceId("kr.screenmatch.lab:id/search_model_button")));device.takeScreenshot(new File(folder,"settings.png"));
        }finally{
            File folder=new File(app.getFilesDir(),"v08-ui");folder.mkdirs();device.takeScreenshot(new File(folder,"last-ui-state.png"));device.dumpWindowHierarchy(new File(folder,"last-ui-state.xml"));
            MainActivity current=activity;inst.runOnMainSync(current::finish);
        }
    }
}
