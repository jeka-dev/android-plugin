package com.example.greeting;

import android.content.Context;
import android.view.ContextThemeWrapper;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A local test of the library with Robolectric, run on the JVM: the resources and assets of the library, and those
 * of its AAR dependencies, are available as in an app.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class GreeterTest {

    private final Context context = RuntimeEnvironment.getApplication();

    @Test
    public void greet_usesTheStringResourceOfTheLibrary() {
        assertEquals("Hello, Ada!", new Greeter(context).greet("ada"));
    }

    @Test
    public void greetingView_inflatesTheLayoutOfTheLibrary_withTheThemeOfAnAar() {
        // The layout uses ?attr/colorPrimary: an AppCompat theme, from the resources of the AppCompat AAR
        Context themed = new ContextThemeWrapper(context, androidx.appcompat.R.style.Theme_AppCompat_Light);
        TextView view = new Greeter(themed).greetingView("ada");
        assertEquals("Hello, Ada!", view.getText().toString());
        assertEquals(0xFF336699, view.getCurrentTextColor());
    }

    @Test
    public void assetsOfTheLibrary_areReadable() throws Exception {
        String name = context.getAssets().list("")[0];
        try (InputStream in = context.getAssets().open(name)) {
            assertTrue(new String(in.readAllBytes(), StandardCharsets.UTF_8).length() > 0);
        }
    }

}
