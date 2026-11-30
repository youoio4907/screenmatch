package kr.screenmatch.lab;
import org.junit.Test;
import static org.junit.Assert.*;

public class OcrRegionTest {
    @Test public void savedAddressPresetMatchesMeasuredCrop() {
        assertArrayEquals(new int[]{21,264,886,384},OcrRegion.APP_ADDRESS.bounds(1080,2400));
        assertEquals(OcrRegion.APP_ADDRESS,OcrRegion.decode(OcrRegion.APP_ADDRESS.encode()));
    }
    @Test public void bottomAndLandscapeBoundsStayInsideImage() {
        assertArrayEquals(new int[]{0,864,2400,1080},OcrRegion.BOTTOM20.bounds(2400,1080));
        assertArrayEquals(new int[]{0,0,391,845},OcrRegion.FULL.bounds(391,845));
        int[] box=new OcrRegion(99,99,100,100).bounds(391,845);
        assertArrayEquals(new int[]{387,836,391,845},box);
    }
    @Test public void invalidSavedRegionFallsBackWithoutBreakingCapture() {
        for(String s:new String[]{null,"","0,0,0,0","0,80,100,20","0,0,101,100","bad","0,0,100,100,5"})assertEquals(OcrRegion.FULL,OcrRegion.decode(s));
    }
    @Test public void invertedAndEmptySelectionsAreRejected() {
        for(int[] r:new int[][]{{-1,0,100,100},{0,0,0,100},{30,0,20,100},{0,80,100,20}}) {
            try {new OcrRegion(r[0],r[1],r[2],r[3]);fail();}catch(IllegalArgumentException expected){}
        }
    }
}
