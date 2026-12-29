package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkDepSuggest;
import dev.jeka.core.tool.JkDoc;
import dev.jeka.core.tool.JkSuggest;

/**
 * Options of a build type of an Android app, as <code>@android.release.minify=true</code>.
 */
public class JkBuildTypeOptions {

    @JkDoc("Makes the app debuggable.")
    public boolean debuggable;

    @JkDoc("Shrinks, optimizes and obfuscates the code with R8, applying the ProGuard rules of the app and of " +
            "its AARs. Writes the mapping file in jeka-output/android/.")
    public boolean minify;

    @JkDoc("Removes the unused resources, with R8. Needs minify.")
    public boolean shrinkResources;

    @JkDoc("ProGuard rule files of the app, relative to the base directory, separated by spaces. " +
            "Missing files are ignored.")
    @JkSuggest({"proguard-rules.pro"})
    public String proguardFiles = "proguard-rules.pro";

    @JkDoc("Suffix appended to the application id, as '.debug', to install both build types side by side.")
    public String applicationIdSuffix;

    @JkDoc("Suffix appended to the version name, as '-debug'.")
    public String versionNameSuffix;

    @JkDoc("BuildConfig fields of this build type, added to @android.buildConfigFields.")
    public String buildConfigFields;

    @JkDoc("Generated resources of this build type, added to @android.resValues.")
    public String resValues;

    @JkDoc("Dependencies of this build type, as Maven coordinates or paths of modules ('../lib'), separated by " +
            "spaces, added to the compile ones, as androidx.compose.ui:ui-tooling for debug builds.")
    @JkDepSuggest
    public String dependencies;

    @JkDoc("Keystore signing the APK and the bundle, relative to the base directory. The debug keystore for the " +
            "debug build type; none for release, which then gives an unsigned APK.")
    public String keystore;

    @JkDoc("Password of the keystore. Read it from an environment variable, as " +
            "'${android.store.password:}' for ANDROID_STORE_PASSWORD, rather than writing it in jeka.properties. " +
            "The ':' lets the other builds run without this variable (JeKa 0.12.5 and later).")
    public String storePassword;

    @JkDoc("Alias of the signing key in the keystore.")
    public String keyAlias;

    @JkDoc("Password of the signing key. Default: the password of the keystore.")
    public String keyPassword;

    static JkBuildTypeOptions ofDebug() {
        JkBuildTypeOptions result = new JkBuildTypeOptions();
        result.debuggable = true;
        return result;
    }

    static JkBuildTypeOptions ofRelease() {
        return new JkBuildTypeOptions();
    }

}
