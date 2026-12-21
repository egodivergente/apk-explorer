package com.egodivergente.apkexplorer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Closes the notification shade before asking the engine for a user-requested frame. */
public final class CaptureActionActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        final String action=getIntent().getAction();
        finish();
        new Handler(Looper.getMainLooper()).postDelayed(()->{
            Intent intent=new Intent(getApplicationContext(),CaptureControlsService.class).setAction(action);
            startService(intent);
        },550);
    }
}
