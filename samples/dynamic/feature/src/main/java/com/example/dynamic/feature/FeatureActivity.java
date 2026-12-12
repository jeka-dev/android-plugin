package com.example.dynamic.feature;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/** An activity of the dynamic feature module, using its resources and those of the base app. */
public class FeatureActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_feature);
        Log.i("Dynamic", getString(com.example.dynamic.R.string.shared) + " / " + getString(R.string.feature_text));
    }
}
