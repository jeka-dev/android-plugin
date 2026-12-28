package dev.jeka.plugins.android;

import dev.jeka.core.tool.JkDoc;

/**
 * Options of <code>android: distribute</code>, as <code>@android.distribution.testers=me@example.com</code>.
 */
public class JkDistributionOptions {

    @JkDoc("Id of the app in Firebase, as '1:1234567890:android:0a1b2c3d4e5f67890', shown in the settings of the " +
            "Firebase project. The app is registered there with the application id of the variant.")
    public String appId;

    @JkDoc("JSON key file of a service account with the role 'Firebase App Distribution Admin', relative to the " +
            "base directory. Keep it out of Git. Default: the file of the GOOGLE_APPLICATION_CREDENTIALS " +
            "environment variable.")
    public String credentialsFile;

    @JkDoc("Emails of the testers who get the release, comma-separated.")
    public String testers;

    @JkDoc("Aliases of the groups of testers who get the release, comma-separated. They must exist in Firebase.")
    public String groups;

    @JkDoc("Release notes shown to the testers.")
    public String releaseNotes;

}
