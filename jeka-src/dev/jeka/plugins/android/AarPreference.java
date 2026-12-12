package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.resolution.JkResolutionParameters;

import java.lang.reflect.Method;

/**
 * Makes the resolution take the aar of a library publishing both a jar and an aar, as Gradle does, as
 * <code>com.github.bumptech.glide:glide</code>: its jar has no resources, nor the R class used at runtime.
 * <p>
 * <code>JkResolutionParameters#setPreferredPackagings</code> exists from JeKa 0.11.80: it is called by reflection
 * until the plugin is built with that version. With an older JeKa, the jar is taken.
 */
final class AarPreference {

    private AarPreference() {
    }

    /**
     * Returns <code>false</code> if the running JeKa doesn't support it.
     */
    static boolean apply(JkResolutionParameters parameters) {
        Method method;
        try {
            method = JkResolutionParameters.class.getMethod("setPreferredPackagings", String[].class);
        } catch (NoSuchMethodException e) {
            return false;
        }
        try {
            method.invoke(parameters, (Object) new String[] {"aar"});
            return true;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot set the preferred packagings of the resolution", e);
        }
    }

}
