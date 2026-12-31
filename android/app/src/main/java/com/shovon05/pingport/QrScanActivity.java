package com.shovon05.pingport;

import android.app.Activity;
import android.os.Bundle;
import com.journeyapps.barcodescanner.CaptureActivity;

/**
 * Portrait in-app QR scanner activity kept inside PingPort so pairing never leaves the app.
 * Guards against OEM camera initialisation errors so it never crashes PingPort.
 */
public class QrScanActivity extends CaptureActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            super.onCreate(savedInstanceState);
        } catch (RuntimeException exception) {
            setResult(Activity.RESULT_CANCELED);
            finish();
        }
    }
}
