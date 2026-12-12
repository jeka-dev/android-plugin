package com.example.hello;

import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;

/** A local test of the activity with Robolectric, run on the JVM: no device needed. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class MainActivityTest {

    @Test
    public void showsTheGreetingAndTheAsset() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        TextView greeting = activity.findViewById(R.id.greeting);
        TextView asset = activity.findViewById(R.id.asset);
        assertEquals("Hello from an app built by JeKa!", greeting.getText().toString());
        assertEquals("Read from the assets of the APK.", asset.getText().toString());
    }
}
