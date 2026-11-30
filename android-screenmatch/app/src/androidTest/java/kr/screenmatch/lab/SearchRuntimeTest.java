package kr.screenmatch.lab;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SearchRuntimeTest {
    private static Object field(Object object, String name) throws Exception {
        Field f = object.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(object);
    }
    @Test public void failedLoadRetriesAndDifferentImagesReuseSessionAndGallery() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SearchRuntime runtime = new SearchRuntime();
        Context unavailableAssets = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public AssetManager getAssets() { throw new IllegalStateException("test: unavailable assets"); }
        };
        try {
            runtime.search(unavailableAssets, null);
            fail("Initialization should fail when assets cannot be read");
        } catch (IllegalStateException expected) {
            assertEquals("test: unavailable assets", expected.getMessage());
        }
        assertNull("Failed initialization must not be cached", field(runtime, "visualSearch"));
        VisualSearch retained = null;
        try (VisualSearch reference = new VisualSearch(app)) {
            Object session = null, detector = null, references = null, vectors = null;
            String firstTop = null, secondTop = null;
            for (String asset : new String[]{"logo/naver_login_w390.png", "logo/cj_service_guide_w390.png", "logo/naver_login_w390.png"}) {
                Bitmap bitmap;
                try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(asset)) { bitmap = BitmapFactory.decodeStream(in); }
                try {
                    List<VisualSearch.Match> expected = reference.search(bitmap);
                    List<VisualSearch.Match> actual = runtime.search(app, bitmap);
                    assertEquals(5, actual.size());
                    for (int i = 0; i < actual.size(); i++) {
                        assertEquals(expected.get(i).id, actual.get(i).id);
                        assertEquals(expected.get(i).similarity, actual.get(i).similarity, 1e-6f);
                    }
                    if (retained == null) {
                        retained = (VisualSearch) field(runtime, "visualSearch");
                        session = field(retained, "session");
                        detector = field(retained, "detectorSession");
                        references = field(retained, "references");
                        vectors = field(retained, "vectors");
                        firstTop = actual.get(0).id;
                    } else {
                        assertSame(retained, field(runtime, "visualSearch"));
                        assertSame(session, field(retained, "session"));
                        assertSame(detector, field(retained, "detectorSession"));
                        assertSame(references, field(retained, "references"));
                        assertSame(vectors, field(retained, "vectors"));
                        if (asset.contains("cj_service")) secondTop = actual.get(0).id;
                        else assertEquals(firstTop, actual.get(0).id);
                    }
                } finally { bitmap.recycle(); }
            }
            assertNotEquals("Different frames must produce fresh results", firstTop, secondTop);
        } finally {
            // This test owns a separate runtime; never close ScanPipeline's process-wide instance.
            if (retained != null) retained.close();
        }
    }
}
