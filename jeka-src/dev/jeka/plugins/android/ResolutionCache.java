package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.resolution.JkResolutionParameters;

import java.lang.reflect.Method;

/**
 * Lets JeKa cache the classpaths on the file system, although the plugin customizes the resolution results: its
 * customizers give the same files for the same resolution (extracted AARs, named after their content), and the
 * extraction of an outdated AAR of the build is deleted (see {@link AarArchive#deleteOutdatedExtractions}). Without
 * it, the dependencies of each module are resolved again at each build.
 * <p>
 * <code>JkResolutionParameters#setCustomizedFilesCacheable</code> exists from JeKa 0.11.80: it is called by
 * reflection until the plugin is built with that version. With an older JeKa, the classpaths are not cached.
 */
final class ResolutionCache {

    private ResolutionCache() {
    }

    /**
     * Returns <code>false</code> if the running JeKa doesn't support it.
     */
    static boolean allow(JkResolutionParameters parameters) {
        Method method;
        try {
            method = JkResolutionParameters.class.getMethod("setCustomizedFilesCacheable", boolean.class);
        } catch (NoSuchMethodException e) {
            return false;
        }
        try {
            method.invoke(parameters, true);
            return true;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot let the resolution cache the customized files", e);
        }
    }

}
