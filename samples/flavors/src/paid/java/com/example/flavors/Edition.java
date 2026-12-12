package com.example.flavors;

import androidx.annotation.NonNull;

/** The paid edition: compiled in the paid flavor only, with a dependency of its own. */
final class Edition {

    @NonNull
    static final String FEATURES = "without ads";

    private Edition() {
    }
}
