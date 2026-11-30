package kr.screenmatch.lab;

import android.graphics.Bitmap;

final class OcrInput {
    static Bitmap crop(Bitmap screenshot,OcrRegion region) {
        if(region.equals(OcrRegion.FULL))return screenshot;
        int[] box=region.bounds(screenshot.getWidth(),screenshot.getHeight());
        if(box[2]-box[0]<32||box[3]-box[1]<32)throw new IllegalArgumentException("OCR 범위가 너무 작습니다. 범위를 넓혀 다시 검사하세요.");
        return Bitmap.createBitmap(screenshot,box[0],box[1],box[2]-box[0],box[3]-box[1]);
    }
    private OcrInput(){}
}
