package kr.screenmatch.lab;

import android.content.Context;
import android.graphics.Bitmap;
import java.util.List;

/** Lazily retains each selected search model and its own gallery for this process. */
final class SearchRuntime implements AutoCloseable {
    private VisualSearch visualSearch;
    private VpStudentSearch vpSearch;

    // Called on the inference worker, never the UI thread. Synchronization also prevents
    // concurrent initialization/use. Assignment only after success allows initialization retry.
    synchronized List<VisualSearch.Match> search(Context context, Bitmap screenshot) throws Exception {
        return search(context,screenshot,SearchModel.YOLO);
    }
    synchronized List<VisualSearch.Match> search(Context context, Bitmap screenshot,SearchModel model) throws Exception {
        if(model==SearchModel.VP_STUDENT) {
            if(vpSearch==null)vpSearch=new VpStudentSearch(context.getApplicationContext());
            return vpSearch.search(screenshot);
        }
        if (visualSearch == null) visualSearch = new VisualSearch(context.getApplicationContext());
        return visualSearch.search(screenshot);
    }
    @Override public synchronized void close() throws Exception {
        try{if(visualSearch!=null)visualSearch.close();}finally{visualSearch=null;try{if(vpSearch!=null)vpSearch.close();}finally{vpSearch=null;}}
    }
    // No Context/Bitmap/result is retained. Per-run tensors/results are still closed by VisualSearch.
}
