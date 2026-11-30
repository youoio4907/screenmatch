package kr.screenmatch.lab;

import android.content.Context;
import android.content.SharedPreferences;

/** Shared by the activity and background result notifications. */
public final class AppSettings {
    private static SharedPreferences prefs(Context context) {
        // Preserve the threshold saved by version 0.1's Activity.getPreferences().
        return context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
    }
    public static synchronized SearchModel model(Context context) { return SearchModel.fromId(prefs(context).getString("search_model", "yolo")); }
    public static synchronized void model(Context context,SearchModel model) { prefs(context).edit().putString("search_model",model.id).apply(); }
    private static String thresholdKey(SearchModel model){return model==SearchModel.YOLO?"logo_threshold":"vp_student_threshold";}
    public static synchronized float threshold(Context context) { return threshold(context,model(context)); }
    public static synchronized float threshold(Context context,SearchModel model) {
        float value=prefs(context).getFloat(thresholdKey(model),model.defaultThreshold);
        return Float.isFinite(value)&&value>=0&&value<=1?value:model.defaultThreshold;
    }
    public static synchronized void threshold(Context context, float value) { threshold(context,model(context),value); }
    public static synchronized void threshold(Context context,SearchModel model,float value) {
        if(!Float.isFinite(value)||value<0||value>1)throw new IllegalArgumentException("유사도 기준 범위 오류");
        prefs(context).edit().putFloat(thresholdKey(model),value).apply();
    }
    public static synchronized OcrRegion ocrRegion(Context context){return OcrRegion.decode(prefs(context).getString("ocr_region",OcrRegion.FULL.encode()));}
    public static synchronized void ocrRegion(Context context,OcrRegion region){prefs(context).edit().putString("ocr_region",region.encode()).apply();}
    public static synchronized ScanConfig scanConfig(Context context){SearchModel model=model(context);return new ScanConfig(model,threshold(context,model),ocrRegion(context));}
    public static boolean automatic(Context context) { return prefs(context).getBoolean("automatic", false); }
    public static void automatic(Context context, boolean value) { prefs(context).edit().putBoolean("automatic", value).apply(); }
    private AppSettings() {}
}
