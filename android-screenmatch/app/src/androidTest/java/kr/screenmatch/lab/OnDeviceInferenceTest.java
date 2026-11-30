package kr.screenmatch.lab;

import android.content.Context;
import android.graphics.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.InputStream;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class OnDeviceInferenceTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final Context testContext = InstrumentationRegistry.getInstrumentation().getContext();
    private Bitmap fixture(String name) throws Exception {
        try (InputStream in = testContext.getAssets().open("logo/" + name)) {
            BitmapFactory.Options options = new BitmapFactory.Options(); options.inScaled = false;
            return BitmapFactory.decodeStream(in, null, options);
        }
    }
    @Test public void androidPreprocessingMatchesPythonIndex() throws Exception {
        Bitmap crop = fixture("embedding_crop.png"), screen = fixture("naver_login_w390.png");
        try {
            float[] tensor = ImagePreprocessor.tensor(crop);
            JSONArray expected = new JSONObject(VisualSearch.readAsset(testContext,"logo/embedding_fixture.json")).getJSONArray("tensor_samples");
            for (int i=0;i<expected.length();i++) assertEquals("bicubic " + i,expected.getDouble(i),tensor[i*997],1e-6);
            float[] detector = ImagePreprocessor.detectorTensor(screen);
            JSONArray dt = new JSONObject(VisualSearch.readAsset(testContext,"logo/detector_fixture.json")).getJSONArray("tensor_samples");
            for (int i=0;i<dt.length();i++) assertEquals("letterbox " + i,dt.getDouble(i),detector[i*2003],1.0/255+1e-6);
        } finally { crop.recycle();screen.recycle(); }
    }
    @Test public void onnxEmbeddingAndScreenshotRetrievalMatchExport() throws Exception {
        Bitmap crop = fixture("embedding_crop.png");
        JSONArray evaluations = new JSONArray(VisualSearch.readAsset(testContext,"logo/evaluation.json"));
        JSONArray measured = new JSONArray();
        int correct=0, testCount=0;
        try (VisualSearch search = new VisualSearch(context)) {
            JSONArray expected = new JSONObject(VisualSearch.readAsset(testContext,"logo/embedding_fixture.json")).getJSONArray("embedding");
            float[] embedding = search.embed(crop);
            assertEquals(256,embedding.length);
            for(int i=0;i<embedding.length;i++) assertEquals("embedding " + i,expected.getDouble(i),embedding[i],2e-5);
            JSONObject info = new JSONObject(VisualSearch.readAsset(context,"logo_model_info.json"));
            JSONArray brands = info.getJSONArray("brands");
            for(int i=0;i<evaluations.length();i++) {
                JSONObject row=evaluations.getJSONObject(i);String id=row.getString("image_id");
                Bitmap screen=fixture(id+".png");
                try {
                    List<VisualSearch.Match> matches=search.search(screen);
                    boolean noLogo=row.getJSONArray("boxes").length()==0;
                    assertEquals(id+" detection presence",noLogo,matches.isEmpty());
                    String predicted=matches.isEmpty()||matches.get(0).similarity<VisualSearch.DEFAULT_THRESHOLD?"unknown":matches.get(0).brandId;
                    assertEquals(id+" selected brand",row.getString("expected_brand"),predicted);
                    double maxError=0;
                    for(VisualSearch.Match match:matches) {
                        int label=0;while(!brands.getString(label).equals(match.brandId))label++;
                        maxError=Math.max(maxError,Math.abs(match.similarity-row.getJSONArray("scores").getDouble(label)));
                    }
                    assertTrue(id+" cosine drift="+maxError,maxError<.03);
                    if(!row.getString("split").equals("train")) {
                        testCount++;String truth=row.getString("brand_id");
                        if(predicted.equals(truth.equals("other")?"unknown":truth))correct++;
                    }
                    measured.put(new JSONObject().put("image_id",id).put("prediction",predicted).put("max_cosine_error",maxError).put("matches",matches.size()));
                } finally {screen.recycle();}
            }
            assertEquals(28,testCount);assertEquals(23,correct);
            java.nio.file.Files.write(new java.io.File(context.getFilesDir(),"logo-parity.json").toPath(),measured.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } finally {crop.recycle();}
    }
    @Test public void bundledOcrReadsKoreanEnglishAndDomainOffline() throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(1080, 720, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap); canvas.drawColor(Color.WHITE);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); paint.setColor(Color.BLACK); paint.setTextSize(52);
        canvas.drawText("정부24 로그인 화면", 64, 140, paint);
        canvas.drawText("SCREEN MATCH TEST", 64, 250, paint);
        canvas.drawText("https://www.gov.kr", 64, 360, paint);
        try (OcrEngine engine = new OcrEngine()) {
            OcrEngine.Result result = engine.recognize(bitmap);
            assertTrue(result.koreanText, result.koreanText.replaceAll("\\s", "").contains("정부24"));
            assertTrue(result.latinText, result.latinText.contains("SCREEN"));
            assertTrue(result.hosts.toString(), result.hosts.contains("www.gov.kr"));
            assertTrue(result.warning, result.warning.isEmpty());
        } finally { bitmap.recycle(); }
    }
}
