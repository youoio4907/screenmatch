package kr.screenmatch.lab;

import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.function.Consumer;

final class OcrRegionDialog {
    static void show(Activity activity,OcrRegion initial,Consumer<OcrRegion> save) {
        Editor editor=new Editor(activity,initial);
        ScrollView scroll=new ScrollView(activity);scroll.addView(editor);
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("OCR 범위 조절").setView(scroll)
            .setNegativeButton("취소",null).setPositiveButton("저장",(d,w)->save.accept(editor.region)).create();
        dialog.setOnDismissListener(d->editor.release());dialog.show();
    }
    private static final class Editor extends LinearLayout {
        final OcrRegion[] presets={OcrRegion.FULL,OcrRegion.TOP20,OcrRegion.BOTTOM20,OcrRegion.APP_ADDRESS};
        final String[] names={"전체 화면","상단 20%","하단 20%","앱 주소창 예시","사용자 지정"};
        final String[] edges={"왼쪽","위쪽","오른쪽","아래쪽"};
        final SeekBar[] sliders=new SeekBar[4];final TextView[] labels=new TextView[4];
        final Spinner preset;final OcrRegionPreview preview;final TextView summary;
        Bitmap bitmap;OcrRegion region;boolean updating;
        Editor(Activity activity,OcrRegion initial) {
            super(activity);setOrientation(VERTICAL);setPadding(dp(20),dp(8),dp(20),dp(12));region=initial;
            TextView help=new TextView(activity);help.setText("주소창 위치에 맞춰 조절하세요. 검색 모델은 전체 캡처를 사용하고, OCR만 선택한 범위를 읽습니다.");addView(help);
            preset=new Spinner(activity);preset.setId(R.id.ocr_preset);
            ArrayAdapter<String> adapter=new ArrayAdapter<>(activity,android.R.layout.simple_spinner_item,names);adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);preset.setAdapter(adapter);addView(preset,new LayoutParams(-1,dp(48)));
            ScanState.Snapshot last=ScanState.lastResult();
            if(last!=null&&last.screenshot!=null){BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=4;bitmap=BitmapFactory.decodeFile(last.screenshot,opts);}
            preview=new OcrRegionPreview(activity);preview.setId(R.id.ocr_region_preview);preview.setBitmap(bitmap);addView(preview,new LayoutParams(-1,dp(210)));
            TextView hint=new TextView(activity);hint.setText(bitmap==null?"검사를 한 번 실행하면 마지막 화면 위에 범위를 표시합니다.":"마지막 검사 화면 기준 미리보기");hint.setTextSize(12);addView(hint);
            summary=new TextView(activity);summary.setId(R.id.ocr_region_summary);summary.setTextSize(13);addView(summary);
            int[] ids={R.id.ocr_left,R.id.ocr_top,R.id.ocr_right,R.id.ocr_bottom};
            for(int i=0;i<4;i++) {
                final int edge=i;labels[i]=new TextView(activity);addView(labels[i]);
                SeekBar seek=new SeekBar(activity);sliders[i]=seek;seek.setId(ids[i]);seek.setMax(100);seek.setContentDescription("OCR "+edges[i]+" 경계");addView(seek,new LayoutParams(-1,dp(42)));
                seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                    @Override public void onProgressChanged(SeekBar b,int value,boolean user){
                        if(updating||!user)return;
                        int l=region.left,t=region.top,r=region.right,z=region.bottom;
                        switch(edge){case 0->l=Math.min(value,r-1);case 1->t=Math.min(value,z-1);case 2->r=Math.max(value,l+1);case 3->z=Math.max(value,t+1);}
                        update(new OcrRegion(l,t,r,z));
                    }
                    @Override public void onStartTrackingTouch(SeekBar b){}
                    @Override public void onStopTrackingTouch(SeekBar b){}
                });
            }
            TextView note=new TextView(activity);note.setText("‘앱 주소창 예시’는 테스트 브라우저의 펼친 도구줄 기준입니다. 주소창이 아래에 있거나 숨겨지면 범위를 다시 맞춰 주세요. 너무 좁으면 주소 일부를 놓칠 수 있습니다.");note.setTextSize(12);addView(note);
            update(initial);
            preset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                @Override public void onItemSelected(AdapterView<?> p,View v,int index,long id){if(!updating&&index<presets.length&&!region.equals(presets[index]))update(presets[index]);}
                @Override public void onNothingSelected(AdapterView<?> p){}
            });
        }
        void update(OcrRegion value) {
            region=value;updating=true;int[] values={value.left,value.top,value.right,value.bottom};
            for(int i=0;i<4;i++){sliders[i].setProgress(values[i]);labels[i].setText(edges[i]+"  "+values[i]+"%");}
            int index=4;for(int i=0;i<presets.length;i++)if(value.equals(presets[i]))index=i;
            preset.setSelection(index);preview.setRegion(value);
            summary.setText(value.description()+String.format(Locale.KOREA,"\n선택 면적 %.1f%%",(value.right-value.left)*(value.bottom-value.top)/100.0));
            updating=false;
        }
        int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
        void release(){preview.setBitmap(null);if(bitmap!=null){bitmap.recycle();bitmap=null;}}
    }
    private OcrRegionDialog(){}
}
