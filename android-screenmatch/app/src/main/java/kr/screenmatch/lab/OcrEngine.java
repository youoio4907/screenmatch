package kr.screenmatch.lab;

import android.graphics.Bitmap;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class OcrEngine implements AutoCloseable {
    private final TextRecognizer korean = TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build());
    private final TextRecognizer latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    public static final class Result {
        public String koreanText = "", latinText = "", warning = "";
        public List<String> hosts = List.of();
    }
    public Result recognize(Bitmap bitmap) throws Exception {
        Result result = new Result();
        InputImage input = InputImage.fromBitmap(bitmap, 0);
        Exception koreanError = null, latinError = null;
        try { result.koreanText = Tasks.await(korean.process(input), 30, TimeUnit.SECONDS).getText(); }
        catch (Exception error) { koreanError = error; }
        try { result.latinText = Tasks.await(latin.process(input), 30, TimeUnit.SECONDS).getText(); }
        catch (Exception error) { latinError = error; }
        if (koreanError != null && latinError != null) throw new Exception("한국어·영어 OCR에 실패했습니다.", koreanError);
        if (koreanError != null) result.warning = "한국어 OCR에 실패해 영어 인식 결과만 표시합니다.";
        if (latinError != null) result.warning = "영어 OCR에 실패해 한국어 인식 결과만 표시합니다.";
        result.hosts = DomainRules.extractHosts(result.koreanText + "\n" + result.latinText);
        return result;
    }
    @Override public void close() { korean.close(); latin.close(); }
}
