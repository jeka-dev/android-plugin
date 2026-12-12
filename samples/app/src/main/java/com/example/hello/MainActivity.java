package com.example.hello;

import android.os.Bundle;
import android.util.Log;

import androidx.appcompat.app.AppCompatActivity;

import com.example.hello.databinding.ActivityMainBinding;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "HelloJeKa";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ActivityMainBinding binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.asset.setText(readAsset("message.txt"));
        binding.build.setText(getString(R.string.build_label) + " (" + BuildConfig.BUILD_TYPE + ", "
                + BuildConfig.VERSION_NAME + ")");
        Log.i(TAG, "MainActivity created, debug=" + BuildConfig.DEBUG + ", settings from "
                + BuildConfig.GREETING_SOURCE + ", on " + LocalDate.now());
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int count = in.read(buffer); count > 0; count = in.read(buffer)) {
                out.write(buffer, 0, count);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            Log.e(TAG, "Cannot read asset " + name, e);
            return "";
        }
    }
}
