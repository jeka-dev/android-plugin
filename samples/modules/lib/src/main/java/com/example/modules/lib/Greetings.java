package com.example.modules.lib;

import android.content.Context;

/** Code and resources of the library module, used by the app module. */
public final class Greetings {

    private Greetings() {
    }

    public static String greeting(Context context) {
        return context.getString(R.string.lib_greeting);
    }
}
