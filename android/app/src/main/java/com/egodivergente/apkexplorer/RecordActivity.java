package com.egodivergente.apkexplorer;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

/** Shows Android's own question before a video, where the person chooses the app, and hands the answer to the session. */
public final class RecordActivity extends Activity {
    private boolean answered;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // Recreated with the question already on screen: its answer still arrives here.
        if (state != null) return;
        if (!CaptureControlsService.alive || !CaptureControlsService.ASK_VIDEO.equals(getIntent().getAction())) { answered = true; finishAndRemoveTask(); return; }
        tell(CaptureControlsService.ASKING, 0, null);
        try { startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice()), 1); }
        catch (RuntimeException e) { answer(RESULT_CANCELED, null); }
    }
    @Override protected void onActivityResult(int request, int code, Intent data) { answer(code, data); }
    private void answer(int code, Intent data) {
        if (answered) return;
        answered = true;
        tell(CaptureControlsService.ANSWER, code, data);
        finishAndRemoveTask();
    }
    private void tell(String action, int code, Intent data) {
        if (!CaptureControlsService.alive) return;
        try { startService(new Intent(this, CaptureControlsService.class).setAction(action).putExtra("code", code).putExtra("data", data)); }
        catch (IllegalStateException ignored) {} // The session ended meanwhile.
    }
    @Override protected void onDestroy() {
        if (isFinishing()) answer(RESULT_CANCELED, null);
        super.onDestroy();
    }
}
