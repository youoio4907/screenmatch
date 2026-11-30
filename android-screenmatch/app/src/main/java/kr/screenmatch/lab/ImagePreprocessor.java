package kr.screenmatch.lab;

import android.graphics.Bitmap;

/** RGB letterbox for YOLO and Pillow-compatible antialiased bicubic for retrieval. */
public final class ImagePreprocessor {
    public static final int SIZE=224, DETECTOR_SIZE=640;
    private static final float[] MEAN={.485f,.456f,.406f}, STD={.229f,.224f,.225f};
    public static float[] tensor(Bitmap image) {
        int w=image.getWidth(),h=image.getHeight();
        int[] src=new int[w*h];image.getPixels(src,0,w,0,0,w,h);
        Weights wx=new Weights(w,SIZE),wy=new Weights(h,SIZE);
        int[] horizontal=new int[h*SIZE*3];
        for(int y=0;y<h;y++)for(int x=0;x<SIZE;x++)for(int c=0;c<3;c++) {
            long sum=1<<21;
            for(int k=0;k<wx.values[x].length;k++)sum+=((src[y*w+wx.starts[x]+k]>>(16-8*c))&255)*(long)wx.values[x][k];
            horizontal[(y*SIZE+x)*3+c]=clamp((int)(sum>>22));
        }
        float[] result=new float[3*SIZE*SIZE];
        for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++)for(int c=0;c<3;c++) {
            long sum=1<<21;
            for(int k=0;k<wy.values[y].length;k++)sum+=horizontal[((wy.starts[y]+k)*SIZE+x)*3+c]*(long)wy.values[y][k];
            result[c*SIZE*SIZE+y*SIZE+x]=(clamp((int)(sum>>22))/255f-MEAN[c])/STD[c];
        }
        return result;
    }
    static float[] detectorTensor(Bitmap image) {
        int w=image.getWidth(),h=image.getHeight(),size=DETECTOR_SIZE;
        double gain=Math.min((double)size/w,(double)size/h);
        int nw=(int)Math.rint(w*gain),nh=(int)Math.rint(h*gain),left=(size-nw)/2,top=(size-nh)/2;
        int[] src=new int[w*h];image.getPixels(src,0,w,0,0,w,h);
        float[] result=new float[3*size*size];java.util.Arrays.fill(result,114f/255f);
        for(int y=0;y<nh;y++) {
            double sy=(y+.5)*h/nh-.5;int iy=(int)Math.floor(sy);double fy=sy-iy;
            int y0=Math.max(0,Math.min(h-1,iy)),y1=Math.max(0,Math.min(h-1,iy+1));
            for(int x=0;x<nw;x++) {
                double sx=(x+.5)*w/nw-.5;int ix=(int)Math.floor(sx);double fx=sx-ix;
                int x0=Math.max(0,Math.min(w-1,ix)),x1=Math.max(0,Math.min(w-1,ix+1));
                for(int c=0;c<3;c++) {
                    int shift=16-8*c;
                    double a=((src[y0*w+x0]>>shift)&255)*(1-fx)+((src[y0*w+x1]>>shift)&255)*fx;
                    double b=((src[y1*w+x0]>>shift)&255)*(1-fx)+((src[y1*w+x1]>>shift)&255)*fx;
                    result[c*size*size+(top+y)*size+left+x]=(float)Math.floor(a*(1-fy)+b*fy+.5)/255f;
                }
            }
        }
        return result;
    }
    private static int clamp(int v){return Math.max(0,Math.min(255,v));}
    private static double cubic(double x) {
        x=Math.abs(x);if(x<1)return ((1.5*x-2.5)*x)*x+1;
        if(x<2)return (((x-5)*x+8)*x-4)*-.5;return 0;
    }
    private static final class Weights {
        final int[] starts;final int[][] values;
        Weights(int length,int target) {
            starts=new int[target];values=new int[target][];
            double scale=(double)length/target,filter=Math.max(1,scale),support=2*filter;
            for(int i=0;i<target;i++) {
                double center=(i+.5)*scale;
                int lo=Math.max(0,(int)(center-support+.5)),hi=Math.min(length,(int)(center+support+.5));
                starts[i]=lo;values[i]=new int[hi-lo];double[] weights=new double[hi-lo];double sum=0;
                for(int k=lo;k<hi;k++){weights[k-lo]=cubic((k-center+.5)/filter);sum+=weights[k-lo];}
                for(int k=0;k<weights.length;k++){double v=weights[k]/sum*(1<<22);values[i][k]=(int)(v+(v<0?-.5:.5));}
            }
        }
    }
    private ImagePreprocessor(){}
}
