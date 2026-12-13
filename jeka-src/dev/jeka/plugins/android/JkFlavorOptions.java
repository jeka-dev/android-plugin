package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkDepSuggest;
import dev.jeka.core.tool.JkDoc;

/**
 * Options of a product flavor of an Android app, as <code>@android.flavors.free.applicationIdSuffix=.free</code>.
 */
public class JkFlavorOptions {

    @JkDoc("Dimension of the flavor, one of @android.flavorDimensions. Optional with a single dimension.")
    public String dimension;

    @JkDoc("Application id of the flavor, replacing @android.applicationId.")
    public String applicationId;

    @JkDoc("Suffix appended to the application id, before the one of the build type.")
    public String applicationIdSuffix;

    @JkDoc("Version code of the flavor, replacing @android.versionCode.")
    public Integer versionCode;

    @JkDoc("Version name of the flavor, replacing @android.versionName.")
    public String versionName;

    @JkDoc("Suffix appended to the version name, before the one of the build type.")
    public String versionNameSuffix;

    @JkDoc("Minimum API level of the flavor, replacing @android.minSdk.")
    public Integer minSdk;

    @JkDoc("BuildConfig fields of the flavor, added to @android.buildConfigFields.")
    public String buildConfigFields;

    @JkDoc("Generated resources of the flavor, added to @android.resValues.")
    public String resValues;

    @JkDoc("Dependencies of the flavor, as Maven coordinates or paths of modules ('../lib'), separated by spaces, " +
            "added to the compile ones.")
    @JkDepSuggest
    public String dependencies;

}
