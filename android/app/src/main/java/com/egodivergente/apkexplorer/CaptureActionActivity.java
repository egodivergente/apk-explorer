package com.egodivergente.apkexplorer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Closes the notification shade before asking for a capture. Does nothing once the session is over. */
public final class CaptureActionActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        finishAndRemoveTask();
        if(!CaptureControlsService.CAPTURE.equals(getIntent().getAction()))return;
        new Handler(Looper.getMainLooper()).postDelayed(()->{
            if(!CaptureControlsService.alive)return;
            try{startService(new Intent(getApplicationContext(),CaptureControlsService.class).setAction(CaptureControlsService.CAPTURE));}
            catch(IllegalStateException ignored){} // The session ended meanwhile and the app is in the background.
        },550);
    }
}
