package com.example.flavors;

import android.os.Bundle;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        TextView details = findViewById(R.id.details);
        details.setText(BuildConfig.FLAVOR + " " + BuildConfig.BUILD_TYPE + ", up to " + BuildConfig.MAX_ITEMS
                + " items, " + Edition.FEATURES);
    }
}
