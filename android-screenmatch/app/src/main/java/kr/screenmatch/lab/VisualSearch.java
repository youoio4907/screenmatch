package kr.screenmatch.lab;

import android.content.Context;
import android.graphics.Bitmap;
import org.json.JSONArray;
import org.json.JSONObject;
import ai.onnxruntime.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** YOLO11n logo detection -> distilled embedding -> training-only reference gallery. */
public final class VisualSearch implements AutoCloseable {
    public static final float DEFAULT_THRESHOLD=.8574068413505554f;
    public static final class Match {
        public final String id,brandId,brandName,pageType,url,thumbnail;
        public final float similarity;
        Match(JSONObject row,float similarity) {
            id=row.optString("id");brandId=row.optString("brand_id");brandName=row.optString("brand_name");
            pageType=row.optString("page_type");url=row.optString("url");thumbnail=row.optString("thumbnail");this.similarity=similarity;
        }
    }
    static final class Detection {
        final float x1,y1,x2,y2,confidence;
        Detection(float x1,float y1,float x2,float y2,float confidence){this.x1=x1;this.y1=y1;this.x2=x2;this.y2=y2;this.confidence=confidence;}
    }
    private final OrtEnvironment environment=OrtEnvironment.getEnvironment();
    private final OrtSession detectorSession,session;
    private final String detectorInput;
    private final JSONArray references;
    private final float[][] vectors;
    private final float confidence,iou,padding;
    private final int maxDetections;
    public VisualSearch(Context context)throws Exception {
        JSONObject info=new JSONObject(readAsset(context,"logo_model_info.json"));
        references=new JSONArray(readAsset(context,"logo_gallery.json"));
        confidence=(float)info.getDouble("detector_confidence");iou=(float)info.getDouble("nms_iou");
        padding=(float)info.getDouble("crop_padding");maxDetections=info.getInt("max_detections");
        byte[] bytes;try(InputStream in=context.getAssets().open("logo_vectors.bin")){bytes=readBytes(in);}
        if(references.length()!=24||bytes.length!=references.length()*256*4)throw new IOException("로고 검색 DB 크기 오류");
        FloatBuffer buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        vectors=new float[references.length()][256];for(float[] v:vectors)buffer.get(v);
        OrtSession detector=null,student=null;
        try(OrtSession.SessionOptions options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);options.setInterOpNumThreads(1);
            detector=environment.createSession(modelFile(context,"logo_detector",info.getString("detector_onnx_sha256")).getAbsolutePath(),options);
            student=environment.createSession(modelFile(context,"logo_student",info.getString("student_onnx_sha256")).getAbsolutePath(),options);
        }catch(Exception error){if(student!=null)student.close();if(detector!=null)detector.close();throw error;}
        detectorSession=detector;session=student;detectorInput=detectorSession.getInputNames().iterator().next();
    }
    private static File modelFile(Context context,String asset,String hash)throws IOException {
        File model=new File(context.getFilesDir(),asset+"-"+hash+".onnx");
        if(!model.isFile()) {
            File tmp=File.createTempFile(asset,".tmp",context.getFilesDir());
            try {
                try(InputStream in=context.getAssets().open(asset+".onnx");OutputStream out=new FileOutputStream(tmp)) {
                    byte[] block=new byte[65536];int n;while((n=in.read(block))!=-1)out.write(block,0,n);
                }
                if(!tmp.renameTo(model))throw new IOException("모델 준비 실패");
            }finally{if(tmp.exists())tmp.delete();}
        }
        return model;
    }
    /** A detected crop, not a complete screenshot, is the retrieval input. */
    public float[] embed(Bitmap crop)throws Exception {
        float[] data=ImagePreprocessor.tensor(crop);
        try(OnnxTensor input=OnnxTensor.createTensor(environment,FloatBuffer.wrap(data),new long[]{1,3,224,224});
            OrtSession.Result result=session.run(Collections.singletonMap("image",input))) {
            float[] v=((float[][])result.get(0).getValue())[0].clone();double norm=0;
            if(v.length!=256)throw new IOException("로고 특징 차원 오류");
            for(float x:v){if(!Float.isFinite(x))throw new IOException("유효하지 않은 특징");norm+=x*x;}
            if(norm<=1e-20)throw new IOException("로고 특징 추출 실패");
            norm=Math.sqrt(norm);for(int i=0;i<v.length;i++)v[i]/=norm;return v;
        }
    }
    List<Detection> detect(Bitmap image)throws Exception {
        float[] data=ImagePreprocessor.detectorTensor(image);List<Detection> candidates=new ArrayList<>();
        try(OnnxTensor input=OnnxTensor.createTensor(environment,FloatBuffer.wrap(data),new long[]{1,3,640,640});
            OrtSession.Result result=detectorSession.run(Collections.singletonMap(detectorInput,input))) {
            float[][] raw=((float[][][])result.get(0).getValue())[0];
            if(raw.length!=5)throw new IOException("로고 검출 출력 형식 오류");
            for(int i=0;i<raw[0].length;i++) {
                float score=raw[4][i],cx=raw[0][i],cy=raw[1][i],w=raw[2][i],h=raw[3][i];
                if(!Float.isFinite(score)||!Float.isFinite(cx)||!Float.isFinite(cy)||!Float.isFinite(w)||!Float.isFinite(h))continue;
                if(score>confidence&&w>0&&h>0)candidates.add(new Detection(cx-w/2,cy-h/2,cx+w/2,cy+h/2,score));
            }
        }
        candidates.sort(Comparator.comparingDouble((Detection d)->-d.confidence));
        List<Detection> kept=new ArrayList<>();
        for(Detection candidate:candidates) {
            boolean suppressed=false;for(Detection prior:kept)if(overlap(candidate,prior)>iou){suppressed=true;break;}
            if(!suppressed)kept.add(candidate);if(kept.size()==maxDetections)break;
        }
        double gain=Math.min(640.0/image.getWidth(),640.0/image.getHeight());
        int padX=(int)Math.rint((640-image.getWidth()*gain)/2-.1),padY=(int)Math.rint((640-image.getHeight()*gain)/2-.1);
        List<Detection> scaled=new ArrayList<>();
        for(Detection d:kept) {
            float x1=bound((float)((d.x1-padX)/gain),image.getWidth()),x2=bound((float)((d.x2-padX)/gain),image.getWidth());
            float y1=bound((float)((d.y1-padY)/gain),image.getHeight()),y2=bound((float)((d.y2-padY)/gain),image.getHeight());
            if(x2>x1&&y2>y1)scaled.add(new Detection(x1,y1,x2,y2,d.confidence));
        }
        return scaled;
    }
    private static float bound(float x,int upper){return Math.max(0,Math.min(upper,x));}
    static float overlap(Detection a,Detection b) {
        float intersection=Math.max(0,Math.min(a.x2,b.x2)-Math.max(a.x1,b.x1))*Math.max(0,Math.min(a.y2,b.y2)-Math.max(a.y1,b.y1));
        return intersection/((a.x2-a.x1)*(a.y2-a.y1)+(b.x2-b.x1)*(b.y2-b.y1)-intersection+1e-7f);
    }
    public List<Match> search(Bitmap image)throws Exception {
        Map<String,Match> bestByBrand=new HashMap<>();
        for(Detection box:detect(image)) {
            float dx=(box.x2-box.x1)*padding,dy=(box.y2-box.y1)*padding;
            int left=Math.max(0,(int)Math.floor(box.x1-dx)),top=Math.max(0,(int)Math.floor(box.y1-dy));
            int right=Math.min(image.getWidth(),(int)Math.ceil(box.x2+dx)),bottom=Math.min(image.getHeight(),(int)Math.ceil(box.y2+dy));
            if(right<=left||bottom<=top)continue;
            Bitmap crop=Bitmap.createBitmap(image,left,top,right-left,bottom-top);float[] query;
            try{query=embed(crop);}finally{if(crop!=image)crop.recycle();}
            for(int i=0;i<vectors.length;i++) {
                double score=0;for(int j=0;j<query.length;j++)score+=query[j]*vectors[i][j];
                Match match=new Match(references.getJSONObject(i),(float)Math.max(-1,Math.min(1,score))),old=bestByBrand.get(match.brandId);
                if(old==null||match.similarity>old.similarity||(match.similarity==old.similarity&&match.id.compareTo(old.id)<0))bestByBrand.put(match.brandId,match);
            }
        }
        List<Match> result=new ArrayList<>(bestByBrand.values());
        result.sort(Comparator.comparingDouble((Match m)->-m.similarity).thenComparing(m->m.id));
        return result;
    }
    public static String readAsset(Context context,String name)throws IOException {
        try(InputStream in=context.getAssets().open(name)){return new String(readBytes(in),StandardCharsets.UTF_8);}
    }
    private static byte[] readBytes(InputStream in)throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[65536];int n;
        while((n=in.read(buffer))!=-1)out.write(buffer,0,n);return out.toByteArray();
    }
    @Override public void close()throws OrtException {try{session.close();}finally{detectorSession.close();}}
}
