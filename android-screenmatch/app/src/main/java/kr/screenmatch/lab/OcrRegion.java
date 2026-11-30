package kr.screenmatch.lab;

import java.util.Locale;

/** Immutable coordinates relative to the complete captured bitmap, in percent. */
public final class OcrRegion {
    public static final OcrRegion FULL=new OcrRegion(0,0,100,100);
    public static final OcrRegion TOP20=new OcrRegion(0,0,100,20);
    public static final OcrRegion BOTTOM20=new OcrRegion(0,80,100,100);
    public static final OcrRegion APP_ADDRESS=new OcrRegion(2,11,82,16);
    public final int left,top,right,bottom;
    public OcrRegion(int left,int top,int right,int bottom) {
        if(left<0||top<0||right>100||bottom>100||left>=right||top>=bottom)throw new IllegalArgumentException("OCR 범위의 시작은 끝보다 작아야 합니다.");
        this.left=left;this.top=top;this.right=right;this.bottom=bottom;
    }
    public int[] bounds(int width,int height) {
        if(width<1||height<1)throw new IllegalArgumentException("빈 화면입니다.");
        return new int[]{(int)((long)width*left/100),(int)((long)height*top/100),
            (int)(((long)width*right+99)/100),(int)(((long)height*bottom+99)/100)};
    }
    public String encode(){return left+","+top+","+right+","+bottom;}
    public static OcrRegion decode(String value) {
        try {String[] p=value.split(",");if(p.length!=4)return FULL;return new OcrRegion(Integer.parseInt(p[0]),Integer.parseInt(p[1]),Integer.parseInt(p[2]),Integer.parseInt(p[3]));}
        catch(RuntimeException error){return FULL;}
    }
    public String label() {
        if(equals(FULL))return "전체 화면";
        if(equals(TOP20))return "상단 20%";
        if(equals(BOTTOM20))return "하단 20%";
        if(equals(APP_ADDRESS))return "앱 주소창 예시";
        return "사용자 지정";
    }
    public String description(){return String.format(Locale.KOREA,"가로 %d–%d%% · 세로 %d–%d%%",left,right,top,bottom);}
    @Override public boolean equals(Object other){return other instanceof OcrRegion r&&left==r.left&&top==r.top&&right==r.right&&bottom==r.bottom;}
    @Override public int hashCode(){return java.util.Objects.hash(left,top,right,bottom);}
}
