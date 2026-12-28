package com.egodivergente.apkexplorer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Closes the notification shade before asking for a capture or for the button to come back. Does nothing once the session is over. */
public final class CaptureActionActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        finishAndRemoveTask();
        String action=getIntent().getAction();
        if(!CaptureControlsService.CAPTURE.equals(action)&&!CaptureControlsService.SHOW.equals(action))return;
        new Handler(Looper.getMainLooper()).postDelayed(()->{
            if(!CaptureControlsService.alive)return;
            try{startService(new Intent(getApplicationContext(),CaptureControlsService.class).setAction(action));}
            catch(IllegalStateException ignored){} // The session ended meanwhile and the app is in the background.
        },550);
    }
}
