package kr.screenmatch.lab;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Fits the original screenshot without stretching and marks its selected OCR bounds. */
public final class OcrRegionPreview extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private Bitmap bitmap;
    private OcrRegion region=OcrRegion.FULL;
    public OcrRegionPreview(Context context){super(context);}
    public void setBitmap(Bitmap value){bitmap=value;invalidate();}
    public void setRegion(OcrRegion value){region=value;setContentDescription("OCR 범위 미리보기 · "+value.description());invalidate();}
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float sourceW=bitmap==null?1080:bitmap.getWidth(),sourceH=bitmap==null?2400:bitmap.getHeight();
        float inset=4*getResources().getDisplayMetrics().density;
        float scale=Math.min((getWidth()-2*inset)/sourceW,(getHeight()-2*inset)/sourceH);
        if(scale<=0)return;
        float width=sourceW*scale,height=sourceH*scale,x=(getWidth()-width)/2,y=(getHeight()-height)/2;
        RectF frame=new RectF(x,y,x+width,y+height);paint.setStyle(Paint.Style.FILL);paint.setColor(Color.rgb(227,233,230));
        canvas.drawRect(frame,paint);
        if(bitmap!=null&&!bitmap.isRecycled())canvas.drawBitmap(bitmap,null,frame,paint);
        RectF chosen=new RectF(x+width*region.left/100f,y+height*region.top/100f,x+width*region.right/100f,y+height*region.bottom/100f);
        paint.setColor(0x88000000);
        canvas.drawRect(frame.left,frame.top,frame.right,chosen.top,paint);
        canvas.drawRect(frame.left,chosen.bottom,frame.right,frame.bottom,paint);
        canvas.drawRect(frame.left,chosen.top,chosen.left,chosen.bottom,paint);
        canvas.drawRect(chosen.right,chosen.top,frame.right,chosen.bottom,paint);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2*getResources().getDisplayMetrics().density);paint.setColor(Color.rgb(8,127,114));
        canvas.drawRect(chosen,paint);paint.setStyle(Paint.Style.FILL);
    }
}
