package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.resolution.JkResolutionParameters;

import java.lang.reflect.Method;

/**
 * Makes the resolution of Kotlin Multiplatform dependencies prefer their Android modules, then their JVM ones, as
 * <code>androidx.annotation:annotation</code>, whose own jar is empty.
 * <p>
 * <code>JkResolutionParameters#setKotlinPlatforms</code> exists from JeKa {@value MainArtifact#MIN_JEKA_VERSION}:
 * it is called by reflection until the plugin is built with that version.
 */
final class KotlinPlatforms {

    private KotlinPlatforms() {
    }

    /**
     * Returns <code>false</code> if the running JeKa doesn't support it.
     */
    static boolean preferAndroid(JkResolutionParameters parameters) {
        Method method;
        try {
            method = JkResolutionParameters.class.getMethod("setKotlinPlatforms", String[].class);
        } catch (NoSuchMethodException e) {
            return false;
        }
        try {
            method.invoke(parameters, (Object) new String[] {"androidJvm", "jvm"});
            return true;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot set the Kotlin platforms of the resolution", e);
        }
    }

}
