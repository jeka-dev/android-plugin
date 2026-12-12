package com.example.dynamic;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;

public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Button open = new Button(this);
        open.setText("Open the feature");
        // The activity of the feature module, installed with the app (install-time delivery)
        open.setOnClickListener(view -> startActivity(new Intent()
                .setClassName(getPackageName(), "com.example.dynamic.feature.FeatureActivity")));
        setContentView(open);
    }
}
