package com.example.hello;

import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;

/** An instrumented test, run on a device by 'jeka android: connectedTest'. */
@RunWith(AndroidJUnit4.class)
public class MainActivityInstrumentedTest {

    @Test
    public void appContext_hasTheApplicationId() {
        assertEquals(BuildConfig.APPLICATION_ID,
                InstrumentationRegistry.getInstrumentation().getTargetContext().getPackageName());
    }

    @Test
    public void mainActivity_showsTheGreeting() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                TextView greeting = activity.findViewById(R.id.greeting);
                assertEquals("Hello from an app built by JeKa!", greeting.getText().toString());
            });
        }
    }
}
