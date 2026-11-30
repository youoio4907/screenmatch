package kr.screenmatch.lab;

import android.content.Context;
import kr.screenmatch.lab.VisualSearch.Match;
import android.graphics.Bitmap;
import org.json.JSONArray;
import org.json.JSONObject;
import ai.onnxruntime.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Frozen teacher-comparison VP student: upper square -> embedding -> 30 prototypes. */
public final class VpStudentSearch implements AutoCloseable {
    public static final float DEFAULT_THRESHOLD=.9691382513771057f;
    private final OrtEnvironment environment=OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final JSONArray references;
    private final float[][] vectors;
    public VpStudentSearch(Context context)throws Exception {
        JSONObject info=new JSONObject(readAsset(context,"vp_model_info.json"));
        references=new JSONArray(readAsset(context,"vp_gallery.json"));
        byte[] bytes;try(InputStream in=context.getAssets().open("vp_vectors.bin")){bytes=readBytes(in);}
        if(references.length()!=30||bytes.length!=references.length()*256*4)throw new IOException("VP 학생 검색 DB 크기 오류");
        FloatBuffer buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        vectors=new float[references.length()][256];for(float[] v:vectors)buffer.get(v);
        try(OrtSession.SessionOptions options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);options.setInterOpNumThreads(1);
            session=environment.createSession(modelFile(context,"vp_student",info.getString("onnx_sha256")).getAbsolutePath(),options);
        }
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
    public float[] embed(Bitmap image)throws Exception {
        int side=Math.min(image.getWidth(),image.getHeight());
        Bitmap crop=Bitmap.createBitmap(image,0,0,side,side);
        float[] data;
        try {data=ImagePreprocessor.tensor(crop);}finally{if(crop!=image)crop.recycle();}
        try(OnnxTensor input=OnnxTensor.createTensor(environment,FloatBuffer.wrap(data),new long[]{1,3,224,224});
            OrtSession.Result result=session.run(Collections.singletonMap("image",input))) {
            float[] v=((float[][])result.get(0).getValue())[0].clone();double norm=0;
            if(v.length!=256)throw new IOException("VP 학생 특징 차원 오류");
            for(float x:v){if(!Float.isFinite(x))throw new IOException("유효하지 않은 특징");norm+=x*x;}
            if(norm<=1e-20)throw new IOException("특징 추출 실패");
            norm=Math.sqrt(norm);for(int i=0;i<v.length;i++)v[i]/=norm;return v;
        }
    }
    public List<Match> search(Bitmap image)throws Exception {
        float[] query=embed(image);
        Map<String,Match> bestByBrand=new HashMap<>();
        for(int i=0;i<vectors.length;i++) {
            double score=0;for(int j=0;j<query.length;j++)score+=query[j]*vectors[i][j];
            Match match=new Match(references.getJSONObject(i),(float)Math.max(-1,Math.min(1,score))),old=bestByBrand.get(match.brandId);
            if(old==null||match.similarity>old.similarity||(match.similarity==old.similarity&&match.id.compareTo(old.id)<0))bestByBrand.put(match.brandId,match);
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
    @Override public void close()throws OrtException {session.close();}
}
