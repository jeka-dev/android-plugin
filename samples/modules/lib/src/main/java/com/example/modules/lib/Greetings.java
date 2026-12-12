package com.example.modules.lib;

import android.content.Context;

/** Code and resources of the library module, used by the app module. */
public final class Greetings {

    /**
     * A record: below API 34, D8 desugars it with a class shared by all the dex files of the app, created when the
     * dex files of the dependencies are merged.
     */
    public record Greeting(String text) {
    }

    private Greetings() {
    }

    public static Greeting greeting(Context context) {
        return new Greeting(context.getString(R.string.lib_greeting));
    }
}
