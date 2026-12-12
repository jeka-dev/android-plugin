package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkRepo;
import dev.jeka.core.api.depmanagement.artifact.JkArtifactId;
import dev.jeka.core.api.depmanagement.publication.JkMavenPublication;
import dev.jeka.core.api.system.JkInfo;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.project.JkProjectPackaging;
import dev.jeka.core.api.utils.JkUtilsString;
import dev.jeka.core.tool.JkDoc;
import dev.jeka.core.tool.JkInject;
import dev.jeka.core.tool.JkPostInit;
import dev.jeka.core.tool.KBean;
import dev.jeka.core.tool.builtins.project.ProjectKBean;
import dev.jeka.core.tool.builtins.tooling.maven.MavenKBean;

import java.nio.file.Files;
import java.nio.file.Path;

@JkDoc("""
        Builds Android libraries (AAR) with the project KBean, without Android Studio nor a local Android SDK.

        The Android SDK platform and aapt2 are downloaded on first use and cached.
        'jeka project: pack' creates the AAR in jeka-output.
        Sources follow the Android layout: src/main/java, src/main/res, src/main/assets, src/main/AndroidManifest.xml.""")
public class AndroidKBean extends KBean {

    /**
     * Kind of Android module.
     */
    public enum Type {

        @JkDoc("An Android library, packaged as an AAR.")
        LIBRARY,

        @JkDoc("An Android application, packaged as an APK. Not supported yet.")
        APP
    }

    /**
     * URL of Google's Maven repository, holding the AndroidX libraries and the Android build tools.
     */
    public static final String GOOGLE_MAVEN_URL = "https://dl.google.com/android/maven2/";

    @JkDoc("Kind of Android module. Only LIBRARY is supported for now.")
    public Type type = Type.LIBRARY;

    @JkDoc("Package of the generated R class, and of the manifest. Required, e.g. 'com.example.mylib'.")
    public String namespace;

    @JkDoc("Version of the Android SDK platform to compile against, e.g. '36' or '36.1'.")
    public String compileSdk = "36";

    @JkDoc("Minimum Android API level, written in the manifest.")
    public int minSdk = 24;

    @JkDoc("Set to true to accept the Android SDK license (https://developer.android.com/studio/terms), " +
            "needed to download the SDK platform.")
    public boolean acceptLicense;

    @JkDoc("Path of a local Android SDK to use instead of downloading the SDK platform. Optional.")
    public String sdkHome;

    @JkDoc("Version of aapt2, from Google's Maven repository (com.android.tools.build:aapt2).")
    public String aapt2Version = Aapt2.DEFAULT_VERSION;

    @JkInject
    private ProjectKBean projectKBean;

    private Aapt2 aapt2;

    private boolean aarIsMainArtifact;

    @JkDoc("""
            Configures the project to build an Android library:

              - adds Google's Maven repository, and resolves AAR dependencies
              - compiles against the android.jar of compileSdk, and the generated R classes
              - creates the AAR instead of the jar""")
    @JkPostInit(required = true)
    private void postInit(ProjectKBean projectKBean) {
        JkProject project = projectKBean.project;
        project.dependencyResolver.addRepos(JkRepo.of(GOOGLE_MAVEN_URL));

        // Classpaths use the jars of AAR dependencies
        project.dependencyResolver.parameters.addResolveResultCustomizer(AarDependencies::withAarsExtracted);

        // Compiles against android.jar
        project.compilation.dependencies.modify(deps -> deps.andFiles(androidJar()));

        AndroidLibraryBuild build = libraryBuild(project);
        project.compilation.addSourceGenerator(AndroidLibraryBuild.R_SOURCES_DIR_NAME, (Path dir) -> {
            checkSupported();
            build.generateRClasses(dir);
        });
        // The AAR is the main artifact
        aarIsMainArtifact = MainArtifact.setExtension(project.pack, "aar");
        if (aarIsMainArtifact) {
            project.pack.setJarMaker(target -> {
                checkSupported();
                build.createAar(target);
            });
        } else {
            project.pack.actions.replaceOrAppend(JkProjectPackaging.CREATE_JAR_ACTION, () -> {
                checkSupported();
                build.createAar(build.aarPath());
            });
        }
    }

    @JkDoc("Publishes the AAR as the main artifact, with the 'aar' packaging in the POM.")
    @JkPostInit
    private void postInit(MavenKBean mavenKBean) {
        JkMavenPublication publication = mavenKBean.getPublication();
        if (!aarIsMainArtifact) {
            publication.preActions.append("check-android-publication", () -> {
                throw new IllegalStateException("Publishing an AAR requires JeKa " + MainArtifact.MIN_JEKA_VERSION
                        + " or greater, able to publish a main artifact other than a jar. Running JeKa: "
                        + JkInfo.getJekaVersion());
            });
            return;
        }
        // The publication may have been created before the main artifact became the AAR
        JkArtifactId aarId = projectKBean.project.artifactLocator.getMainArtifactId();
        publication.removeArtifact(JkArtifactId.MAIN_JAR_ARTIFACT_ID).putArtifact(aarId);
    }

    @JkDoc("Prints the resolved Android configuration: SDK, tools and output paths.")
    public void info() {
        JkProject project = projectKBean.project;
        AndroidLibraryBuild build = libraryBuild(project);
        JkAndroidSdk sdk = sdk();
        String platformStatus = sdk.hasPlatform(compileSdk) ? "" : sdk.isLocal() ? " (missing)"
                : " (downloaded on first build)";
        Path aapt2Exe = aapt2().cachedExecutable();
        System.out.println("Type               : " + type.name().toLowerCase());
        System.out.println("Namespace          : " + (JkUtilsString.isBlank(namespace) ? "<not set>" : namespace));
        System.out.println("Compile SDK        : " + compileSdk);
        System.out.println("Min SDK            : " + minSdk);
        System.out.println("SDK                : " + (sdk.isLocal() ? "local " : "downloaded ") + sdk.getRootDir());
        System.out.println("License accepted   : " + (sdk.isLocal() || acceptLicense));
        System.out.println("android.jar        : " + sdk.getPlatformDir(compileSdk).resolve("android.jar")
                + platformStatus);
        System.out.println("aapt2              : " + Aapt2.MODULE + ":" + aapt2Version + " "
                + aapt2Exe + (Files.isRegularFile(aapt2Exe) ? "" : " (downloaded on first build)"));
        System.out.println("Manifest           : " + build.sourceManifest() + existence(build.sourceManifest()));
        System.out.println("Resources          : " + build.resDir() + existence(build.resDir()));
        System.out.println("Assets             : " + build.assetsDir() + existence(build.assetsDir()));
        System.out.println("Consumer rules     : " + build.consumerRules() + existence(build.consumerRules()));
        System.out.println("Output AAR         : " + (aarIsMainArtifact
                ? project.artifactLocator.getMainArtifactPath() : build.aarPath()));
    }

    private static String existence(Path path) {
        return Files.exists(path) ? "" : " (none)";
    }

    private AndroidLibraryBuild libraryBuild(JkProject project) {
        return new AndroidLibraryBuild(project, new AndroidLibraryBuild.AndroidSettings() {
            @Override
            public String namespace() {
                return requiredNamespace();
            }

            @Override
            public int minSdk() {
                return minSdk;
            }

            @Override
            public Path androidJar() {
                return AndroidKBean.this.androidJar();
            }

            @Override
            public Aapt2 aapt2() {
                return AndroidKBean.this.aapt2();
            }
        });
    }

    private void checkSupported() {
        if (type != Type.LIBRARY) {
            throw new IllegalStateException("@android.type=" + type + " is not supported yet: only LIBRARY is. "
                    + "See https://github.com/jeka-dev/android-plugin/issues/3");
        }
    }

    private String requiredNamespace() {
        if (JkUtilsString.isBlank(namespace)) {
            throw new IllegalStateException("No namespace set. Add '@android.namespace=<package>' to "
                    + "jeka.properties, e.g. '@android.namespace=com.example.mylib'.");
        }
        return namespace.trim();
    }

    private JkAndroidSdk sdk() {
        if (!JkUtilsString.isBlank(sdkHome)) {
            return JkAndroidSdk.ofLocal(getBaseDir().resolve(sdkHome.trim()));
        }
        return JkAndroidSdk.ofDownloaded(acceptLicense);
    }

    private Path androidJar() {
        return sdk().getAndroidJar(compileSdk);
    }

    private synchronized Aapt2 aapt2() {
        if (aapt2 == null) {
            aapt2 = Aapt2.of(projectKBean.project.dependencyResolver.getRepos(), aapt2Version);
        }
        return aapt2;
    }

}
