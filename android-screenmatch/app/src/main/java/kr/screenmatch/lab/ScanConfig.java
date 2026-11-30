package kr.screenmatch.lab;

/** The exact choices captured at submission, retained with every result. */
public final class ScanConfig {
    public final SearchModel model;
    public final float threshold;
    public final OcrRegion ocrRegion;
    public ScanConfig(SearchModel model,float threshold,OcrRegion region) {
        if(model==null||region==null||!Float.isFinite(threshold)||threshold<0||threshold>1)throw new IllegalArgumentException("잘못된 검사 설정");
        this.model=model;this.threshold=threshold;ocrRegion=region;
    }
}
