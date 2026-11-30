package kr.screenmatch.lab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.InputStream;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class VpStudentParityTest {
    @Test public void frozenStudentMatchesPythonAndT4() throws Exception {
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context test=InstrumentationRegistry.getInstrumentation().getContext();
        JSONArray expected=new JSONArray(VisualSearch.readAsset(test,"vp_evaluation.json"));
        JSONArray brands=new JSONObject(VisualSearch.readAsset(app,"vp_model_info.json")).getJSONArray("brands");
        JSONArray outputs=new JSONArray();int correct=0,count=0;double maxEmbeddingError=0,maxScoreError=0;
        try(VpStudentSearch search=new VpStudentSearch(app)) {
            for(int k=0;k<expected.length();k++) {
                JSONObject row=expected.getJSONObject(k);String id=row.getString("image_id");
                Bitmap image;
                try(InputStream in=test.getAssets().open(row.getString("asset"))) {
                    BitmapFactory.Options options=new BitmapFactory.Options();options.inScaled=false;
                    image=BitmapFactory.decodeStream(in,null,options);
                }
                assertNotNull(image);
                try {
                    int side=Math.min(image.getWidth(),image.getHeight());
                    Bitmap crop=Bitmap.createBitmap(image,0,0,side,side);
                    float[] tensor;
                    try{tensor=ImagePreprocessor.tensor(crop);}finally{if(crop!=image)crop.recycle();}
                    JSONArray ts=row.getJSONArray("tensor_samples");
                    for(int i=0;i<ts.length();i++)assertEquals(id+" preprocessing "+i,ts.getDouble(i),tensor[i*997],1e-6);
                    float[] z=search.embed(image);JSONArray embedding=row.getJSONArray("embedding");
                    for(int i=0;i<z.length;i++) {
                        double delta=Math.abs(z[i]-embedding.getDouble(i));maxEmbeddingError=Math.max(maxEmbeddingError,delta);
                        assertEquals(id+" embedding "+i,embedding.getDouble(i),z[i],2e-5);
                    }
                    List<VisualSearch.Match> matches=search.search(image);assertEquals(5,matches.size());
                    for(VisualSearch.Match match:matches) {
                        int label=0;while(!brands.getString(label).equals(match.brandId))label++;
                        double delta=Math.abs(match.similarity-row.getJSONArray("scores").getDouble(label));maxScoreError=Math.max(maxScoreError,delta);
                        assertTrue(id+" score drift "+delta,delta<2e-5);
                    }
                    String prediction=matches.get(0).similarity>=VpStudentSearch.DEFAULT_THRESHOLD?matches.get(0).brandId:"unknown";
                    assertEquals(id+" prediction",row.getString("prediction"),prediction);
                    if(row.getString("split").equals("test")||row.getString("split").equals("test_new")) {
                        count++;String truth=row.getString("truth");if(prediction.equals(truth.equals("other")?"unknown":truth))correct++;
                    }
                    outputs.put(new JSONObject().put("image_id",id).put("prediction",prediction).put("score",matches.get(0).similarity));
                }finally{image.recycle();}
            }
        }
        assertEquals(28,count);assertEquals(16,correct);
        JSONObject report=new JSONObject().put("test_samples",count).put("test_correct",correct).put("fixture_count",expected.length())
            .put("max_embedding_error",maxEmbeddingError).put("max_score_error",maxScoreError).put("predictions",outputs);
        java.nio.file.Files.write(new java.io.File(app.getFilesDir(),"vp-student-parity.json").toPath(),report.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
