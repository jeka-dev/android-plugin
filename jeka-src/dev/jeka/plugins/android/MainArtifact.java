package dev.jeka.plugins.android;

import dev.jeka.core.api.project.JkProjectPackaging;

import java.lang.reflect.Method;

/**
 * Sets the extension of the main artifact of a project, so that the AAR is the published artifact, with
 * <code>&lt;packaging&gt;aar&lt;/packaging&gt;</code> in the POM.
 * <p>
 * <code>JkProjectPackaging#setMainArtifactExt</code> exists from JeKa {@value #MIN_JEKA_VERSION}, while this plugin
 * is still built with an older JeKa: it is called by reflection until the plugin is built with that version.
 */
final class MainArtifact {

    static final String MIN_JEKA_VERSION = "0.11.80";

    private MainArtifact() {
    }

    /**
     * Returns <code>true</code> if the extension has been set, <code>false</code> if the running JeKa doesn't
     * support it.
     */
    static boolean setExtension(JkProjectPackaging pack, String extension) {
        Method method;
        try {
            method = JkProjectPackaging.class.getMethod("setMainArtifactExt", String.class);
        } catch (NoSuchMethodException e) {
            return false;
        }
        try {
            method.invoke(pack, extension);
            return true;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot set the main artifact extension to " + extension, e);
        }
    }

}
