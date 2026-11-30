package kr.screenmatch.lab;

public enum SearchModel {
    YOLO("yolo", "YOLO + 로고 검색", "로고를 검출한 뒤 참조 로고 24개와 비교합니다.", 24, VisualSearch.DEFAULT_THRESHOLD),
    VP_STUDENT("vp_student", "VisualPhishNet 학생", "화면 상단 정사각형을 참조 화면 30개와 비교합니다.", 30, VpStudentSearch.DEFAULT_THRESHOLD);
    public final String id, label, description;
    public final int referenceCount;
    public final float defaultThreshold;
    SearchModel(String id,String label,String description,int count,float threshold) {
        this.id=id;this.label=label;this.description=description;referenceCount=count;defaultThreshold=threshold;
    }
    public static SearchModel fromId(String id) {
        for(SearchModel value:values())if(value.id.equals(id))return value;
        return YOLO;
    }
}
