package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkDepSuggest;
import dev.jeka.core.api.depmanagement.JkDependency;
import dev.jeka.core.api.depmanagement.JkRepo;
import dev.jeka.core.api.depmanagement.JkVersion;
import dev.jeka.core.api.depmanagement.artifact.JkArtifactId;
import dev.jeka.core.api.depmanagement.publication.JkMavenPublication;
import dev.jeka.core.api.java.JkJavaVersion;
import dev.jeka.core.api.kotlin.JkKotlinCompiler;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.project.JkProjectPackaging;
import dev.jeka.core.api.system.JkInfo;
import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.tool.JkDoc;
import dev.jeka.core.tool.JkInject;
import dev.jeka.core.tool.JkMultiValue;
import dev.jeka.core.tool.JkPostInit;
import dev.jeka.core.tool.JkRunbase;
import dev.jeka.core.tool.JkSuggest;
import dev.jeka.core.tool.KBean;
import dev.jeka.core.tool.builtins.project.ProjectKBean;
import dev.jeka.core.tool.builtins.tooling.maven.MavenKBean;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

@JkDoc("""
        Builds Android libraries (AAR) and apps (APK, AAB) without Android Studio, and drives devices.
        Start with 'jeka android: guide': one page to create, build, run and test an app.

        Configures the project KBean; no local Android SDK is needed.
        The Android SDK platform and the build tools are downloaded on first use and cached.
        'jeka project: pack' creates the AAR or the APK in jeka-output.
        Sources follow the Android layout: src/main/java, src/main/res, src/main/assets, src/main/AndroidManifest.xml.""")
public class AndroidKBean extends KBean {

    /**
     * Kind of Android module.
     */
    public enum Type {

        @JkDoc("An Android library, packaged as an AAR.")
        LIBRARY,

        @JkDoc("An Android application, packaged as an APK, and as an AAB with 'android: bundle'.")
        APP,

        @JkDoc("A dynamic feature module of an app (see baseModule), packaged in the bundle of the app.")
        FEATURE
    }

    /**
     * Build type of an Android module.
     */
    public enum BuildType {

        @JkDoc("Debuggable, signed with the debug key.")
        DEBUG,

        @JkDoc("Not debuggable, optionally minified, signed with the release key if set.")
        RELEASE
    }

    /**
     * Options of the native code (<code>src/main/cpp</code>, <code>src/main/jni</code>).
     */
    public static class NativeCodeOptions {

        @JkDoc("ABIs of the native code (src/main/cpp with CMake, src/main/jni with ndk-build), comma-separated.")
        @JkDepSuggest(versionOnly = true, hint = "arm64-v8a,armeabi-v7a,x86_64,x86")
        public String abis = String.join(",", NativeBuild.ALL_ABIS);

        @JkDoc("Version of the NDK building the native code, downloaded on first use.")
        public String ndkVersion = NativeBuild.DEFAULT_NDK_VERSION;

        @JkDoc("Version of CMake building the native code, downloaded on first use.")
        public String cmakeVersion = NativeBuild.DEFAULT_CMAKE_VERSION;

        @JkDoc("Extra arguments given to CMake, separated by spaces, as '-DANDROID_STL=c++_shared'.")
        public String cmakeArguments;

        private NativeCodeOptions() {
        }
    }

    /**
     * Options of KSP, the annotation processing of Kotlin.
     */
    public static class KspOptions {

        @JkDoc("KSP processors, as Maven coordinates separated by spaces, as 'androidx.room:room-compiler:2.7.2'. " +
                "They run on the Kotlin and Java sources before compilation.")
        @JkDepSuggest
        public String processors;

        @JkDoc("Options of the KSP processors, separated by spaces, as 'room.generateKotlin=true'.")
        public String options;

        @JkDoc("Version of KSP (com.google.devtools.ksp:symbol-processing-aa-embeddable).")
        @JkDepSuggest(versionOnly = true, hint = "com.google.devtools.ksp:symbol-processing-aa-embeddable:")
        public String version = Ksp.DEFAULT_VERSION;

        private KspOptions() {
        }
    }

    /**
     * Options of <code>android: input</code>.
     */
    public static class InputOptions {

        @JkDoc("For 'android: input': point to tap, as 'x,y'. 'android: uiDump' prints the point of each view.")
        public String tap;

        @JkDoc("For 'android: input': swipe, as 'x1,y1,x2,y2' or 'x1,y1,x2,y2,durationMs'.")
        public String swipe;

        @JkDoc("For 'android: input': text to type in the focused field.")
        public String text;

        @JkDoc("For 'android: input': key to press, as 'BACK', 'HOME', 'ENTER' or a key code.")
        @JkSuggest({"BACK", "HOME", "ENTER", "MENU", "APP_SWITCH", "TAB", "DEL", "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT",
                "DPAD_RIGHT", "DPAD_CENTER", "VOLUME_UP", "VOLUME_DOWN", "POWER"})
        public String key;

        private InputOptions() {
        }
    }

    /**
     * Options of <code>android: emulator</code>.
     */
    public static class EmulatorOptions {

        @JkDoc("API level of the system image run by 'android: emulator'.")
        @JkSuggest({"36", "35", "34", "33"})
        public int api = 36;

        @JkDoc("Kind of system image run by 'android: emulator': 'default' (AOSP), 'google_apis' or " +
                "'google_apis_playstore'.")
        @JkSuggest({"default", "google_apis", "google_apis_playstore"})
        public String image = "default";

        @JkDoc("Seconds to wait for the emulator to boot.")
        public int bootTimeout = 600;

        private EmulatorOptions() {
        }
    }

    /**
     * Options of the instrumented tests (<code>src/androidTest</code>).
     */
    public static class AndroidTestOptions {

        @JkDoc("Dependencies of the instrumented tests (src/androidTest), as Maven coordinates separated by " +
                "spaces.")
        @JkDepSuggest
        public String dependencies = InstrumentedTests.DEFAULT_DEPENDENCIES;

        @JkDoc("For 'android: connectedTest': runs only this test class, or 'class#method'.")
        public String className;

        @JkDoc("For 'android: connectedTest': disables the window and transition animations during the tests " +
                "(am instrument --no-window-animation), as animationsDisabled in Gradle: Espresso needs them off.")
        public boolean animationsDisabled;

        private AndroidTestOptions() {
        }
    }

    /**
     * Options of <code>android: lint</code>.
     */
    public static class LintOptions {

        @JkDoc("For 'android: lint': fails the build when Lint reports errors.")
        public boolean failOnError = true;

        @JkDoc("For 'android: lint': treats the warnings as errors.")
        public boolean warningsAsErrors;

        @JkDoc("For 'android: lint': ids of the checks to disable, comma-separated, as 'CheckResult,InflateParams'.")
        @JkDepSuggest(versionOnly = true, hint = "CheckResult,InflateParams,MissingTranslation,UnusedResources," +
                "ObsoleteSdkInt,GradleDependency,IconMissingDensityFolder,ContentDescription")
        public String disable;

        @JkDoc("For 'android: lint': a lint.xml configuration file, relative to the base dir, as 'lint.xml'.")
        @JkSuggest({"lint.xml"})
        public String config;

        @JkDoc("Version of Android Lint, from Google's Maven repository (com.android.tools.lint:lint).")
        @JkDepSuggest(versionOnly = true, hint = "com.android.tools.lint:lint:")
        public String version = AndroidAppBuild.MANIFEST_MERGER_DEFAULT_VERSION;

        private LintOptions() {
        }
    }

    /**
     * Options of the Compose previews.
     */
    public static class PreviewOptions {

        @JkDoc("For 'android: preview': renders only the previews whose function name contains this text.")
        public String filter;

        @JkDoc("Directory of the reference images of 'android: previewCheck', relative to the base directory.")
        public String referenceDir = "src/test/previews";

        @JkDoc("For 'android: previewCheck': maximum difference of a color channel (0-255) for pixels to be the same.")
        public int tolerance = 8;

        @JkDoc("For 'android: preview': milliseconds to wait for a preview to render before capturing it.")
        public int delay = 1500;

        private PreviewOptions() {
        }
    }

    /**
     * Versions of the Android build tools, from Google's Maven repository.
     */
    public static class ToolVersions {

        @JkDoc("Version of aapt2, from Google's Maven repository (com.android.tools.build:aapt2).")
        @JkDepSuggest(versionOnly = true, hint = "com.android.tools.build:aapt2:")
        public String aapt2 = Aapt2.DEFAULT_VERSION;

        @JkDoc("Version of D8, from Google's Maven repository (com.android.tools:r8).")
        @JkDepSuggest(versionOnly = true, hint = "com.android.tools:r8:")
        public String r8 = Dexer.DEFAULT_VERSION;

        @JkDoc("Version of the manifest merger, from Google's Maven repository " +
                "(com.android.tools.build:manifest-merger).")
        @JkDepSuggest(versionOnly = true, hint = "com.android.tools.build:manifest-merger:")
        public String manifestMerger = AndroidAppBuild.MANIFEST_MERGER_DEFAULT_VERSION;

        @JkDoc("Version of apksig, signing the APKs, from Google's Maven repository (com.android.tools.build:apksig).")
        @JkDepSuggest(versionOnly = true, hint = "com.android.tools.build:apksig:")
        public String apksig = Signing.APKSIG_DEFAULT_VERSION;

        @JkDoc("Version of bundletool, from Google's Maven repository (com.android.tools.build:bundletool).")
        @JkDepSuggest(versionOnly = true, hint = "com.android.tools.build:bundletool:")
        public String bundletool = AndroidAppBuild.BUNDLETOOL_DEFAULT_VERSION;

        private ToolVersions() {
        }
    }

    /**
     * URL of Google's Maven repository, holding the AndroidX libraries and the Android build tools.
     */
    public static final String GOOGLE_MAVEN_URL = "https://dl.google.com/android/maven2/";

    @JkDoc("Kind of Android module: LIBRARY, APP or FEATURE.")
    public Type type = Type.LIBRARY;

    @JkDoc("Package of the generated R class, and of the classes named relatively in the manifest. " +
            "Required, e.g. 'com.example.myapp'.")
    public String namespace;

    @JkDoc("Application id of an app, identifying it on devices and on Google Play. Default: the namespace.")
    public String applicationId;

    @JkDoc("Build type: DEBUG or RELEASE. Each one has its options, as '@android.release.minify=true'.")
    public BuildType buildType = BuildType.DEBUG;

    @JkDoc("For a FEATURE module: the directory of its base app module, relative to this one, as '../app'.")
    public String baseModule;

    @JkDoc("For an APP module: the directories of its dynamic feature modules, relative to this one, " +
            "comma-separated, as '../feature'. They go in the bundle of the app ('android: bundle').")
    public String dynamicFeatures;

    @JkDoc("Product flavors, as '@android.flavors.free.applicationIdSuffix=.free'. Each flavor has a source set, " +
            "src/<flavor>, and its options.")
    public final JkMultiValue<JkFlavorOptions> flavors = JkMultiValue.of(JkFlavorOptions.class);

    @JkDoc("Flavor dimensions, comma-separated, the first one having the highest priority. Optional with a single " +
            "dimension.")
    public String flavorDimensions;

    @JkDoc("Selected flavors, comma-separated, one per dimension. Default: the first flavor of each dimension.")
    public String flavor;

    @JkDoc("Output directory of this build, relative to the base directory, instead of jeka-output: to keep the builds of " +
            "several variants apart, as 'android: buildVariants' does.")
    public String outputDir;

    @JkDoc("Options of the DEBUG build type.")
    public final JkBuildTypeOptions debug = JkBuildTypeOptions.ofDebug();

    @JkDoc("Options of the RELEASE build type.")
    public final JkBuildTypeOptions release = JkBuildTypeOptions.ofRelease();

    @JkDoc("Generates the BuildConfig class in the namespace: DEBUG, BUILD_TYPE, and APPLICATION_ID, VERSION_CODE " +
            "and VERSION_NAME for an app. Also generated when buildConfigFields are set.")
    public boolean buildConfig;

    @JkDoc("Custom fields of the BuildConfig class, as 'String API_URL=\"https://example.com\"; int RETRIES=3'.")
    public String buildConfigFields;

    @JkDoc("Checks with aapt2 that the references of a library to the resources of its dependencies resolve. " +
            "Default: in RELEASE builds and before publishing the AAR to a remote repository, not in DEBUG builds, " +
            "where the link of the app fails on an unresolved reference anyway.")
    public Boolean verifyResources;

    @JkDoc("Generated resources, as 'string app_label=Hello; bool feature_enabled=true'. In an app, the " +
            "resources of src/main/res override them; a library packs them in its AAR.")
    public String resValues;

    @JkDoc("Generates a View Binding class for each layout, as ActivityMainBinding for activity_main.xml, in " +
            "the 'databinding' sub-package of the namespace. Adds androidx.databinding:viewbinding.")
    public boolean viewBinding;

    @JkDoc("Makes the R class of a library declare the resources of its dependencies too, as with " +
            "'android.nonTransitiveRClass=false' in Gradle. By default, it declares its own resources only.")
    public boolean transitiveRClass;

    @JkDoc("Version of androidx.databinding:viewbinding, used with viewBinding.")
    @JkDepSuggest(versionOnly = true, hint = "androidx.databinding:viewbinding:")
    public String viewBindingVersion = ViewBindings.DEFAULT_VERSION;

    @JkDoc("Core library desugaring: lets an app use Java APIs missing from older Android versions, as " +
            "java.time, with com.android.tools:desugar_jdk_libs.")
    public boolean coreLibraryDesugaring;

    @JkDoc("Version of com.android.tools:desugar_jdk_libs, used with coreLibraryDesugaring.")
    @JkDepSuggest(versionOnly = true, hint = "com.android.tools:desugar_jdk_libs:")
    public String desugarJdkLibsVersion = Desugaring.DEFAULT_VERSION;

    @JkDoc("Options of the native code, as '@android.nativeCode.abis=arm64-v8a'.")
    public final NativeCodeOptions nativeCode = new NativeCodeOptions();

    @JkDoc("Also creates an APK per ABI of the native libraries, as <module>-arm64-v8a.apk, next to the universal " +
            "one. Give them distinct version codes before publishing them.")
    public boolean abiSplits;

    @JkDoc("Also creates an APK per screen density, as <module>-xxhdpi.apk, keeping the drawables of the closest " +
            "density, next to the universal one.")
    public boolean densitySplits;

    @JkDoc("Options of KSP, as '@android.ksp.processors=androidx.room:room-compiler:2.7.2'.")
    public final KspOptions ksp = new KspOptions();

    @JkDoc("Version of the Android SDK platform to compile against, e.g. '36' or '36.1'.")
    @JkSuggest({"36", "36.1", "35", "34"})
    public String compileSdk = "36";

    @JkDoc("Minimum Android API level, written in the manifest.")
    @JkSuggest({"21", "23", "24", "26", "29"})
    public int minSdk = 24;

    @JkDoc("API level an app targets, written in the manifest. Default: the API level of compileSdk.")
    @JkSuggest({"36", "35", "34"})
    public Integer targetSdk;

    @JkDoc("Resource configurations an app keeps, comma-separated, as 'en,fr,pt-rBR': the resources of the other " +
            "languages, including those of the dependencies, are left out of the APK, as resourceConfigurations " +
            "(or localeFilters) in Gradle. Default: all.")
    @JkDepSuggest(versionOnly = true, hint = "en,fr,de,es,it,pt,pt-rBR,ja,ko,zh-rCN,zh-rTW,ru,ar")
    public String resourceConfigurations;

    @JkDoc("Files left out of an app's APK and bundle, as globs on their path in the APK, comma-separated, as " +
            "'META-INF/README.md,**/*.txt': '*' matches within a directory, '**' across directories. They are " +
            "left out besides the default excludes of the Android Gradle plugin, as packaging.resources.excludes " +
            "in Gradle. Applies to the Java resources: the files of the jars and of the project that aren't classes.")
    public String packagingExcludes;

    @JkDoc("Version code of an app: a positive integer, greater for each new version published.")
    public int versionCode = 1;

    @JkDoc("Version name of an app, shown to users. Default: the version of the project, or 1.0 if unspecified.")
    public String versionName;

    @JkDoc("Set to true to accept the Android SDK license (https://developer.android.com/studio/terms), " +
            "needed to download the SDK platform and the platform tools (adb).")
    public boolean acceptLicense;

    @JkDoc("Path of a local Android SDK to use instead of downloading the SDK platform and the platform tools. " +
            "Optional.")
    public String sdkHome;

    @JkDoc("Serial of the device or emulator used by the device commands, as listed by 'android: devices'. " +
            "Optional when only one is connected.")
    public String device;

    @JkDoc("What 'android: input' sends, as 'jeka android: input input.tap=540,1200'.")
    public final InputOptions input = new InputOptions();

    @JkDoc("Options of 'android: emulator', as '@android.emulator.api=35'.")
    public final EmulatorOptions emulator = new EmulatorOptions();

    @JkDoc("Options of the instrumented tests, run by 'android: connectedTest'.")
    public final AndroidTestOptions androidTest = new AndroidTestOptions();

    @JkDoc("Options of 'android: lint', as '@android.lint.disable=UnusedResources'.")
    public final LintOptions lint = new LintOptions();

    @JkDoc("Options of 'android: preview', 'previewRecord' and 'previewCheck'.")
    public final PreviewOptions preview = new PreviewOptions();

    @JkDoc("Options of 'android: distribute', as '@android.distribution.testers=me@example.com'.")
    public final JkDistributionOptions distribution = new JkDistributionOptions();

    @JkDoc("Number of log lines printed by 'android: logcat'.")
    public int logcatLines = 200;

    @JkDoc("Versions of the Android build tools, as '@android.toolVersions.r8=9.5.36'.")
    public final ToolVersions toolVersions = new ToolVersions();

    @JkInject
    private ProjectKBean projectKBean;

    private Aapt2 aapt2;

    private boolean mainArtifactSet;

    // The build of a library, whose AAR is prepared before a publication
    private AndroidLibraryBuild publishedLibraryBuild;

    @JkDoc("""
            Configures the project to build an Android library or application:

              - adds Google's Maven repository, and resolves AAR dependencies
              - compiles against the android.jar of compileSdk, and the generated R classes
              - creates the AAR, or the signed APK, instead of the jar""")
    @JkPostInit(required = true)
    private void postInit(ProjectKBean projectKBean) {
        JkProject project = projectKBean.project;
        if (!(outputDir == null || outputDir.isBlank())) {
            project.setOutputDir(outputDir.trim());
        }
        project.dependencyResolver.addRepos(JkRepo.of(GOOGLE_MAVEN_URL));

        // Classpaths use the jars of AAR dependencies
        project.dependencyResolver.parameters.addResolveResultCustomizer(AarDependencies::withAarsExtracted);
        project.dependencyResolver.parameters.addResolveResultCustomizer(KotlinStdlibAlignment::align);
        KotlinPlatforms.preferAndroid(project.dependencyResolver.parameters);
        AarPreference.apply(project.dependencyResolver.parameters);
        ResolutionCache.allow(project.dependencyResolver.parameters);

        // Compiles against android.jar, provided by the device at runtime
        project.compilation.dependencies.modify(deps -> deps.andFiles(androidJar()));
        project.pack.runtimeDependencies.modify(deps -> deps.minus(androidJar()));

        // Sources and dependencies of the variant: flavors and build type
        for (String sourceSet : variant().sourceSets()) {
            if (!sourceSet.equals("main")) {
                project.compilation.layout.addSources("src/" + sourceSet + "/java");
                project.compilation.layout.addSources("src/" + sourceSet + "/kotlin");
            }
        }
        project.compilation.dependencies.modify(deps -> {
            for (String dependency : variantDependencies()) {
                deps = JkDependency.isCoordinate(dependency) ? deps.and(dependency)
                        : deps.and(moduleDependency(dependency));
            }
            return deps;
        });

        project.compilation.addSourceGenerator("android-buildconfig", this::generateBuildConfig);
        project.compilation.addSourceGenerator("android-viewbinding", this::generateViewBindings);
        project.compilation.dependencies.modify(deps -> viewBinding
                ? deps.and(ViewBindings.VIEWBINDING_MODULE + ":" + viewBindingVersion) : deps);

        if (type == Type.FEATURE) {
            FeatureBuild build = new FeatureBuild(project, new Settings());
            project.compilation.dependencies.modify(deps -> deps.andFiles(baseClasspath()));
            project.compilation.addSourceGenerator(AndroidLibraryBuild.R_SOURCES_DIR_NAME,
                    (Path dir) -> build.generateResources(dir, base()));
            mainArtifactSet = MainArtifact.setExtension(project.pack, "zip");
            Consumer<Path> moduleMaker = target -> build.createModule(target, new Settings().dexer(),
                    buildTypeOptions().debuggable);
            if (mainArtifactSet) {
                project.pack.setJarMaker(moduleMaker);
            } else {
                project.pack.actions.replaceOrAppend(JkProjectPackaging.CREATE_JAR_ACTION,
                        () -> moduleMaker.accept(build.moduleZip()));
            }
            return;
        }
        if (type == Type.APP) {
            AndroidAppBuild build = appBuild(project);
            project.compilation.addSourceGenerator(AndroidLibraryBuild.R_SOURCES_DIR_NAME, build::generateResources);
            useRClasses(project, build.rClassJar());
            // Android test stubs on the classpath of the local unit tests, and the resources for Robolectric. Written before the
            // compilation: JeKa skips it when they are the same, while it can't know what a post-compile action does.
            project.test.compilation.dependencies.modify(deps -> deps.andFiles(androidJar()));
            project.test.compilation.preCompileActions.append("android-test-config",
                    () -> build.writeTestConfig(project.test.compilation.layout.resolveClassDir()));
            addKspGenerator(project);
            mainArtifactSet = MainArtifact.setExtension(project.pack, "apk");
            if (mainArtifactSet) {
                project.pack.setJarMaker(build::createApk);
            } else {
                project.pack.actions.replaceOrAppend(JkProjectPackaging.CREATE_JAR_ACTION,
                        () -> build.createApk(build.apkPath()));
            }
            return;
        }
        AndroidLibraryBuild build = libraryBuild(project);
        publishedLibraryBuild = build;
        project.compilation.addSourceGenerator(AndroidLibraryBuild.R_SOURCES_DIR_NAME, build::generateRClasses);
        useRClasses(project, build.rClassJar());
        // Android test stubs on the classpath of the local unit tests, and the resources for Robolectric (see above)
        project.test.compilation.dependencies.modify(deps -> deps.andFiles(androidJar()));
        project.test.compilation.preCompileActions.append("android-test-config",
                () -> build.writeTestConfig(project.test.compilation.layout.resolveClassDir()));
        addKspGenerator(project);
        mainArtifactSet = MainArtifact.setExtension(project.pack, "aar");
        if (mainArtifactSet) {
            project.pack.setJarMaker(build::createAar);
        } else {
            project.pack.actions.replaceOrAppend(JkProjectPackaging.CREATE_JAR_ACTION,
                    () -> build.createAar(build.aarPath()));
        }
    }

    @JkDoc("Publishes the AAR of a library as the main artifact, with the 'aar' packaging in the POM.")
    @JkPostInit
    private void postInit(MavenKBean mavenKBean) {
        JkMavenPublication publication = mavenKBean.getPublication();
        if (type == Type.APP) {
            publication.preActions.append("check-android-publication", () -> {
                throw new IllegalStateException("An Android application is not published to a Maven repository: "
                        + "publish its bundle (android: bundle) to Google Play instead.");
            });
            return;
        }
        if (!mainArtifactSet) {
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
        // The library build is set by the post-init of the project KBean, which may run after this one
        publication.preActions.append("prepare-aar-publication", () -> {
            if (publishedLibraryBuild != null) {
                publishedLibraryBuild.prepareForPublication();
            }
        });
    }

    // ----------------------------------- Commands ---------------------------------------------

    @JkDoc("Prints a one-page guide to create, build, run and test an app, for people and AI agents. It matches this " +
            "version of the plugin, and works in an empty directory.")
    public void guide() {
        System.out.println(Guide.text());
    }

    @JkDoc("Prints the resolved Android configuration: SDK, tools and output paths.")
    public void info() {
        JkProject project = projectKBean.project;
        JkAndroidSdk sdk = sdk();
        String platformStatus = sdk.hasPlatform(compileSdk) ? "" : sdk.isLocal() ? " (missing)"
                : " (downloaded on first build)";
        Path aapt2Exe = aapt2().cachedExecutable();
        print("Type", type.name().toLowerCase());
        print("Namespace", (namespace == null || namespace.isBlank()) ? "<not set>" : namespace);
        if (type == Type.APP) {
            print("Application id", (namespace == null || namespace.isBlank()) && (applicationId == null || applicationId.isBlank())
                    ? "<not set>" : resolvedApplicationId());
            print("Version", resolvedVersionName() + " (code " + resolvedVersionCode() + ")");
        }
        print("Variant", variant().name() + " (source sets: " + String.join(", ", variant().sourceSets()) + ")");
        print("Build type", buildTypeName() + describe(buildTypeOptions()));
        print("Compile SDK", compileSdk);
        print("Min SDK", Integer.toString(resolvedMinSdk()));
        if (type == Type.APP) {
            print("Target SDK", Integer.toString(resolvedTargetSdk()));
        }
        print("SDK", (sdk.isLocal() ? "local " : "downloaded ") + sdk.getRootDir());
        print("License accepted", Boolean.toString(sdk.isLocal() || acceptLicense));
        print("android.jar", sdk.getPlatformDir(compileSdk).resolve("android.jar") + platformStatus);
        print("aapt2", Aapt2.MODULE + ":" + toolVersions.aapt2 + " "
                + aapt2Exe + (Files.isRegularFile(aapt2Exe) ? "" : " (downloaded on first build)"));
        if (type == Type.APP) {
            AndroidAppBuild build = appBuild(project);
            Path adb = sdk.getPlatformToolsDir().resolve("adb");
            print("d8", Tools.R8 + ":" + toolVersions.r8);
            print("Manifest merger", Tools.MANIFEST_MERGER + ":" + toolVersions.manifestMerger);
            print("apksig", Tools.APKSIG + ":" + toolVersions.apksig);
            print("bundletool", Tools.BUNDLETOOL + ":" + toolVersions.bundletool);
            print("adb", adb + (Files.exists(adb) || Files.exists(adb.resolveSibling("adb.exe")) ? ""
                    : sdk.isLocal() ? " (missing)" : " (downloaded on first device command)"));
            print("Manifest", build.sourceManifest() + existence(build.sourceManifest()));
            print("Resources", build.resDir() + existence(build.resDir()));
            print("Assets", build.assetsDir() + existence(build.assetsDir()));
            Signing.SigningConfig signingConfig = signingConfig();
            print("Signing", signingConfig == null ? "<none: unsigned>" : signingConfig.toString());
            print("Output APK", build.apkPath().toString());
            print("Output bundle", build.bundlePath().toString());
            print("Device", (device == null || device.isBlank()) ? "<the only connected one>" : device);
            return;
        }
        AndroidLibraryBuild build = libraryBuild(project);
        print("Manifest", build.sourceManifest() + existence(build.sourceManifest()));
        print("Resources", build.resDir() + existence(build.resDir()));
        print("Assets", build.assetsDir() + existence(build.assetsDir()));
        print("Consumer rules", build.consumerRules() + existence(build.consumerRules()));
        print("Output AAR", (mainArtifactSet
                ? project.artifactLocator.getMainArtifactPath() : build.aarPath()).toString());
    }

    @JkDoc("Lists the variants of the app (flavors and build types), marking the selected one.")
    public void variants() {
        String selected = variant().name();
        for (String name : Variants.all(flavorMap(), flavorDimensions, List.of("debug", "release"))) {
            System.out.println((name.equals(selected) ? "* " : "  ") + name);
        }
    }

    @JkDoc("Tests and packs every flavor, for the build type (see buildType), in one command: runs 'project: test pack' for " +
            "each, two or more at the same time, with an output directory of its own, jeka-output/variants/<variant>, and " +
            "prints the paths of the APKs. -D@android.flavor=... restricts it to the variants having this flavor.")
    public void buildVariants() {
        if (type == Type.FEATURE) {
            System.out.println("The feature " + getBaseDir().getFileName() + " is built with its base app, "
                    + baseModule + ".");
            return;
        }
        variant();  // fails if the flavors or their selection are wrong
        List<VariantBuilds.Build> builds = new ArrayList<>();
        Map<String, Path> outputs = new LinkedHashMap<>();
        String fileName = projectKBean.project.artifactLocator.getArtifactPath("", type == Type.APP ? "apk" : "aar")
                .getFileName().toString();
        // The flavor of the property files is the default one of the other commands: it restricts nothing here
        boolean fromFile = System.getProperty("@android.flavor") == null
                && Objects.equals(flavor, getRunbase().getProperties().get("@android.flavor"));
        for (List<String> combination : Variants.combinations(flavorMap(), flavorDimensions, fromFile ? null : flavor)) {
            String name = new Variants.Variant(combination, List.of(), buildTypeName()).name();
            String dir = JkLocator.OUTPUT_PATH + "/variants/" + name;
            List<String> args = new ArrayList<>(List.of("project:", "test", "pack"));
            args.addAll(VariantBuilds.userOptions(System.getProperties()));
            args.add("-D@android.buildType=" + buildType);
            args.add("-D@android.acceptLicense=" + acceptLicense);
            args.add("-D@android.outputDir=" + dir);
            if (!combination.isEmpty()) {
                args.add("-D@android.flavor=" + String.join(",", combination));
            }
            if (JkLog.isVerbose()) {
                args.add("--verbose");
            }
            builds.add(new VariantBuilds.Build(name, dir, args));
            outputs.put(name, getBaseDir().resolve(dir).resolve(fileName));
        }
        // The modules it depends on have a single output directory
        boolean alone = getRunbase().getInjectedRunbases().isEmpty();
        int parallel = alone ? Math.max(2, Runtime.getRuntime().availableProcessors() / 2) : 1;
        VariantBuilds.run(getBaseDir().toAbsolutePath().normalize(), builds, parallel);
        System.out.println("--- Built");
        outputs.forEach(AndroidKBean::print);
    }

    @JkDoc("Builds the Android App Bundle (AAB) of the app, signed with the key of the build type, and prints its path.")
    public void bundle() {
        if (type == Type.FEATURE) {
            System.out.println("The feature " + getBaseDir().getFileName() + " goes in the bundle of its base app, "
                    + baseModule + ".");
            return;
        }
        AndroidAppBuild build = requireApp("bundle");
        projectKBean.project.compilation.runIfNeeded();
        build.createBundle(build.bundlePath());
        System.out.println("Bundle: " + build.bundlePath());
    }

    @JkDoc("Installs the bundle built by 'android: bundle' on the device, as Google Play would: bundletool builds " +
            "the APKs for the device (base, dynamic features installed at install time, splits) and installs them.")
    public void installBundle() {
        AndroidAppBuild build = requireApp("installBundle");
        Path bundle = build.bundlePath();
        if (!Files.isRegularFile(bundle)) {
            throw new IllegalStateException("No bundle found at " + bundle + ". Build it first: "
                    + "'jeka android: bundle installBundle'.");
        }
        Signing.SigningConfig signingConfig = signingConfig();
        if (signingConfig == null) {
            signingConfig = Signing.SigningConfig.debug();
        }
        Adb adb = adb();
        String serial = adb.selectDevice(device);
        Path apks = projectKBean.project.getOutputDir().resolve("android/" + bundle.getFileName() + ".apks");
        Path passwordFile = projectKBean.project.getOutputDir().resolve("android/bundletool-password.txt");
        try {
            Files.writeString(passwordFile, signingConfig.storePassword());
            Path keyPasswordFile = passwordFile.resolveSibling("bundletool-key-password.txt");
            Files.writeString(keyPasswordFile, signingConfig.keyPassword());
            Tools tools = tools();
            String bundletool = Tools.BUNDLETOOL + ":" + toolVersions.bundletool;
            tools.runJava(bundletool, "com.android.tools.build.bundletool.BundleToolMain", List.of("build-apks",
                    "--bundle=" + bundle, "--output=" + apks, "--overwrite",
                    "--aapt2=" + aapt2().executable(),
                    "--ks=" + signingConfig.keystore(), "--ks-key-alias=" + signingConfig.keyAlias(),
                    "--ks-pass=file:" + passwordFile, "--key-pass=file:" + keyPasswordFile));
            tools.runJava(bundletool, "com.android.tools.build.bundletool.BundleToolMain", List.of("install-apks",
                    "--apks=" + apks, "--adb=" + sdk().getAdb(), "--device-id=" + serial));
            AndroidFiles.deleteIfExists(keyPasswordFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            AndroidFiles.deleteIfExists(passwordFile);
        }
        System.out.println("Installed " + bundle.getFileName() + " on " + serial);
    }

    @JkDoc("Sends the APK built by 'project: pack' to testers with Firebase App Distribution, and prints the link " +
            "to install it on a phone. It is the APK of the selected variant. See @android.distribution.")
    public void distribute() {
        AndroidAppBuild build = requireApp("distribute");
        Path apk = build.apkPath();
        if (!Files.isRegularFile(apk)) {
            throw new IllegalStateException("No APK found at " + apk + ". Build it first: "
                    + "'jeka project: pack android: distribute'.");
        }
        if (distribution.appId == null || distribution.appId.isBlank()) {
            throw new IllegalStateException("Set '@android.distribution.appId' to the id of the app in Firebase, "
                    + "shown in the settings of the Firebase project. The app is registered there with the "
                    + "application id " + resolvedApplicationId() + ".");
        }
        if (signingConfig() == null) {
            throw new IllegalStateException("The APK of the " + buildTypeName() + " build type is not signed: it "
                    + "can't be installed. Set @android." + buildTypeName() + ".keystore.");
        }
        List<String> testers = commaSeparated(distribution.testers);
        List<String> groups = commaSeparated(distribution.groups);
        System.out.println("Uploading " + apk.getFileName() + " (" + resolvedApplicationId() + ", "
                + variant().name() + ", " + megabytes(apk) + " MB) to Firebase App Distribution...");
        AppDistribution.Release release = AppDistribution.of(distributionCredentials())
                .distribute(distribution.appId.trim(), apk, distribution.releaseNotes, testers, groups);
        System.out.println("Release " + release.displayVersion() + " (" + release.buildVersion() + ")"
                + (release.unmodified() ? ": this APK was already uploaded" : " uploaded"));
        if (testers.isEmpty() && groups.isEmpty()) {
            System.out.println("Given to nobody: set @android.distribution.testers or @android.distribution.groups.");
        } else {
            List<String> all = new ArrayList<>(testers);
            groups.forEach(group -> all.add("group " + group));
            System.out.println("Given to " + String.join(", ", all));
        }
        System.out.println("Install: " + release.testingUri());
        System.out.println("Console: " + release.consoleUri());
    }

    @JkDoc("Lists the connected devices and emulators: serial, state and model.")
    public void devices() {
        List<Adb.Device> devices = adb().devices();
        if (devices.isEmpty()) {
            System.out.println("No device connected.");
        }
        devices.forEach(d -> System.out.println(d.serial() + "\t" + d.state() + "\t" + d.model()));
    }

    @JkDoc("Installs the APK built by 'project: pack' on the device, replacing the installed version.")
    public void install() {
        AndroidAppBuild build = requireApp("install");
        String serial = installApk(build);
        System.out.println("Installed " + resolvedApplicationId() + " on " + serial);
    }

    @JkDoc("Installs the APK built by 'project: pack' on the device, and starts its launcher activity.")
    public void run() {
        AndroidAppBuild build = requireApp("run");
        String activity = build.launcherActivity();
        String serial = installApk(build);
        adb().start(serial, resolvedApplicationId(), activity);
        System.out.println("Started " + resolvedApplicationId() + "/" + activity + " on " + serial);
    }

    @JkDoc("Stops the app on the device.")
    public void stop() {
        requireApp("stop");
        String serial = adb().selectDevice(device);
        adb().stop(serial, resolvedApplicationId());
        System.out.println("Stopped " + resolvedApplicationId() + " on " + serial);
    }

    @JkDoc("Uninstalls the app from the device.")
    public void uninstall() {
        requireApp("uninstall");
        String serial = adb().selectDevice(device);
        boolean removed = adb().uninstall(serial, resolvedApplicationId());
        System.out.println((removed ? "Uninstalled " : "Not installed: ") + resolvedApplicationId() + " on " + serial);
    }

    @JkDoc("Prints the last lines of the device log (see logcatLines): those of the app if it is running, " +
            "all of them otherwise.")
    public void logcat() {
        requireApp("logcat");
        Adb adb = adb();
        String serial = adb.selectDevice(device);
        String pid = adb.pid(serial, resolvedApplicationId());
        if (pid == null) {
            System.out.println("# " + resolvedApplicationId() + " is not running: showing all logs.");
        }
        System.out.println(adb.logcat(serial, pid, logcatLines));
    }

    @JkDoc("Takes a screenshot of the device, saves it as a PNG in jeka-output/android/screenshots, " +
            "and prints its path.")
    public void screenshot() {
        Adb adb = adb();
        String serial = adb.selectDevice(device);
        byte[] png = adb.screenshot(serial);
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path target = projectKBean.project.getOutputDir().resolve("android/screenshots/screenshot-" + timestamp
                + ".png");
        AndroidFiles.createDirectories(target.getParent());
        try {
            Files.write(target, png);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("Screenshot: " + target);
    }

    @JkDoc("Starts a headless emulator, downloading the emulator and the system image on first use (see " +
            "emulator.api and emulator.image), waits until it has booted and has a network, and prints its serial. If it already " +
            "runs, only prints its serial. It keeps running " +
            "after JeKa exits: stop it with 'android: emulatorStop'.")
    public void emulator() {
        JkAndroidSdk sdk = sdk();
        String serial = new Emulators(sdk, adb()).start(emulator.api, emulator.image.trim(), JkAndroidSdk.hostAbi(),
                emulator.bootTimeout);
        System.out.println("Emulator ready: " + serial);
    }

    @JkDoc("Stops the emulator: the one of @android.device, or the only one running.")
    public void emulatorStop() {
        Adb adb = adb();
        String serial = (device == null || device.isBlank()) ? adb.devices().stream()
                .map(Adb.Device::serial)
                .filter(candidate -> candidate.startsWith("emulator-"))
                .reduce((first, second) -> {
                    throw new IllegalStateException("Several emulators are running: choose one with "
                            + "'-D@android.device=<serial>'.");
                })
                .orElse(null) : device.trim();
        if (serial == null) {  // already stopped, maybe for another module of the build
            System.out.println("No emulator running.");
            return;
        }
        adb.killEmulator(serial);
        System.out.println("Emulator stopped: " + serial);
    }

    @JkDoc("Renders the Compose previews (top-level @Preview functions of src/main/kotlin) on the device: installs " +
            "the APK built by 'project: pack', shows each preview with the PreviewActivity of " +
            "androidx.compose.ui:ui-tooling, saves a PNG per preview and an index.html in jeka-output/android/previews, " +
            "and prints their paths.")
    public void preview() {
        renderPreviews();
    }

    @JkDoc("Renders the previews as 'android: preview' does, and saves them as the reference images of " +
            "'android: previewCheck', in preview.referenceDir.")
    public void previewRecord() {
        Path referenceDir = getBaseDir().resolve(preview.referenceDir);
        AndroidFiles.createDirectories(referenceDir);
        for (Path png : renderPreviews().values()) {
            try {
                Files.copy(png, referenceDir.resolve(png.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        System.out.println("Reference previews: " + referenceDir);
    }

    @JkDoc("Renders the previews as 'android: preview' does, compares them with the reference images of " +
            "preview.referenceDir, prints one line per preview (SAME, DIFFERENT with the share of pixels and a diff " +
            "image, or NEW), and fails if one differs or has no reference.")
    public void previewCheck() {
        Path referenceDir = getBaseDir().resolve(preview.referenceDir);
        Path diffDir = projectKBean.project.getOutputDir().resolve("android/previews/diffs");
        if (Files.exists(diffDir)) {
            AndroidFiles.deleteQuietly(diffDir, false);
        }
        int failures = 0;
        for (Map.Entry<Previews.Preview, Path> entry : renderPreviews().entrySet()) {
            Path png = entry.getValue();
            Path reference = referenceDir.resolve(png.getFileName());
            String name = entry.getKey().composable();
            if (!Files.isRegularFile(reference)) {
                failures++;
                System.out.println("NEW       " + name + ": no reference image " + reference);
                continue;
            }
            Path diffFile = diffDir.resolve(png.getFileName());
            ImageDiffs.Diff diff = ImageDiffs.compare(reference, png, preview.tolerance, diffFile);
            if (!diff.sameSize()) {
                failures++;
                System.out.println("DIFFERENT " + name + ": the size differs from the reference");
            } else if (diff.differentPixels() > 0) {
                failures++;
                System.out.printf(java.util.Locale.ROOT, "DIFFERENT %s: %.3f%% of the pixels differ, see %s%n", name,
                        diff.percent(),
                        diffFile);
            } else {
                System.out.println("SAME      " + name);
            }
        }
        if (failures > 0) {
            throw new IllegalStateException(failures + " preview(s) differ from the references of "
                    + referenceDir + ". If the changes are expected, record them: 'jeka android: previewRecord'.");
        }
    }

    // Renders the previews in demo mode, returns the PNG of each one
    private Map<Previews.Preview, Path> renderPreviews() {
        AndroidAppBuild build = requireApp("preview");
        Path merged = build.mergedManifest();
        try {
            if (!Files.isRegularFile(merged) || !Files.readString(merged).contains(Previews.PREVIEW_ACTIVITY)) {
                throw new IllegalStateException("No " + Previews.PREVIEW_ACTIVITY + " in the app: add "
                        + "androidx.compose.ui:ui-tooling to the dependencies of debug builds "
                        + "(@android.debug.dependencies), then run 'jeka project: pack android: preview'.");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Previews.Preview> previews = Previews.find(getBaseDir().resolve("src/main/kotlin")).stream()
                .filter(p -> (preview.filter == null || preview.filter.isBlank()) || p.function().contains(preview.filter.trim()))
                .toList();
        if (previews.isEmpty()) {
            throw new IllegalStateException("No top-level @Preview function found in src/main/kotlin"
                    + ((preview.filter == null || preview.filter.isBlank()) ? "." : " matching '" + preview.filter.trim() + "'."));
        }
        String serial = installApk(build);
        Adb adb = adb();
        Path dir = projectKBean.project.getOutputDir().resolve("android/previews");
        AndroidFiles.createDirectories(dir);
        Map<Previews.Preview, Path> result = new LinkedHashMap<>();
        adb.demoMode(serial, true);
        try {
            for (Previews.Preview preview : previews) {
                adb.start(serial, resolvedApplicationId(), Previews.PREVIEW_ACTIVITY, "composable",
                        preview.composable());
                try {
                    Thread.sleep(this.preview.delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                Path png = dir.resolve(Previews.fileName(preview));
                try {
                    Files.write(png, adb.screenshot(serial));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                result.put(preview, png);
                System.out.println("Preview " + preview.composable() + ": " + png);
            }
        } finally {
            adb.demoMode(serial, false);
        }
        System.out.println("Previews: " + Previews.writeIndex(dir, previews));
        return result;
    }

    @JkDoc("Runs the instrumented tests of src/androidTest/kotlin and src/androidTest/java on the device: builds the test APK, installs it " +
            "with the APK built by 'project: pack', runs the tests with AndroidJUnitRunner, prints one line per test " +
            "and a summary, writes them in jeka-output/android/test-results/connected.txt, and fails if a test " +
            "fails.")
    public void connectedTest() {
        AndroidAppBuild build = requireApp("connectedTest");
        InstrumentedTests tests = new InstrumentedTests(projectKBean.project, new Settings(),
                this::kotlinCompiler);
        projectKBean.project.compilation.runIfNeeded();
        Path testApk = tests.buildTestApk(List.of(androidTest.dependencies.trim().split("[\\s,]+")));
        Adb adb = adb();
        String serial = installApk(build);
        adb.install(serial, testApk);
        String output = adb.instrument(serial, tests.testApplicationId(), InstrumentedTests.RUNNER,
                (androidTest.className == null || androidTest.className.isBlank()) ? null
                        : androidTest.className.trim(), androidTest.animationsDisabled);
        InstrumentedTests.Results results = InstrumentedTests.parse(output);
        String report = InstrumentedTests.format(results);
        Path reportFile = projectKBean.project.getOutputDir().resolve("android/test-results/connected.txt");
        AndroidFiles.createDirectories(reportFile.getParent());
        try {
            Files.writeString(reportFile, report);
            Files.writeString(reportFile.resolveSibling("connected-raw.txt"), output);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.print(report);
        System.out.println("Report: " + reportFile);
        if (!results.success()) {
            throw new IllegalStateException("Instrumented tests failed: see " + reportFile);
        }
    }

    @JkDoc("Runs Android Lint on the sources, resources and manifest of the module (with those of the variant), " +
            "prints its text report, writes it with an HTML one in jeka-output/android/lint, and fails if Lint " +
            "reports errors (see lint.failOnError and lint.warningsAsErrors).")
    public void lint() {
        JkProject project = projectKBean.project;
        project.compilation.runIfNeeded();
        List<Path> sourceSetDirs;
        Path mergedManifest;
        if (type == Type.APP) {
            sourceSetDirs = new Settings().sourceSetDirs();
            mergedManifest = appBuild(project).mergedManifest();
        } else {
            sourceSetDirs = new Settings().sourceSetDirs();
            mergedManifest = libraryBuild(project).processedManifest();
        }
        Path androidJar = androidJar();
        Lint lint = new Lint(project, tools(), this.lint.version);
        List<Path> classpath = new ArrayList<>(project.compilation.resolveDependenciesAsFiles().stream()
                .filter(path -> !path.equals(androidJar))
                .toList());
        classpath.addAll(lint.namedAarJars(classpath));
        if (type == Type.APP && Files.isRegularFile(mergedManifest)) {
            mergedManifest = lint.manifestWithNamespace(mergedManifest, requiredNamespace());
        }
        JkAndroidSdk sdk = sdk();
        JkJavaVersion javaVersion = project.getJvmTargetVersion();
        String descriptor = Lint.descriptor(sdk.getRootDir(), getBaseDir(), project.getBaseDir().getFileName()
                        .toString(), requiredNamespace(), type == Type.LIBRARY, Integer.toString(AarArchive.compileSdkLevel(compileSdk)),
                type == Type.APP ? appBuild(project).processedMainManifest() : null,
                javaVersion == null ? null : javaVersion.toString(), sourceSetDirs, mergedManifest,
                project.compilation.layout.resolveClassDir(), lintSources(project), classpath,
                coreLibraryDesugaring);
        List<String> disabled = (this.lint.disable == null || this.lint.disable.isBlank()) ? List.of()
                : Arrays.stream(this.lint.disable.split("[,\\s]+")).filter(id -> !id.isEmpty()).toList();
        Path config = (this.lint.config == null || this.lint.config.isBlank()) ? null : getBaseDir().resolve(this.lint.config.trim());
        Lint.Report report = lint.run(descriptor, sdk.getRootDir(),
                this.lint.warningsAsErrors, disabled, config);
        try {
            System.out.println(Files.readString(report.textReport()).trim());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("Lint report: " + report.textReport());
        if (report.exitCode() != 0 && this.lint.failOnError) {
            throw new IllegalStateException("Lint found errors: " + report.summary() + " See " + report.textReport());
        }
    }

    // Copies of the generated sources using resources (BuildConfig, View Binding): Lint ignores the files under a
    // 'generated' directory when looking for the resources in use
    private List<Path> lintSources(JkProject project) {
        Path target = project.getOutputDir().resolve("android/lint/sources");
        if (Files.exists(target)) {
            AndroidFiles.deleteQuietly(target, false);
        }
        List<Path> result = new ArrayList<>();
        for (Path dir : project.compilation.getGeneratedSourceDirs()) {
            String name = dir.getFileName().toString();
            if (Files.isDirectory(dir) && !name.equals(AndroidLibraryBuild.R_SOURCES_DIR_NAME)) {
                Path copy = target.resolve(name);
                dev.jeka.core.api.file.JkPathTree.of(dir).copyTo(copy);
                result.add(copy);
            }
        }
        return result;
    }

    @JkDoc("Saves the hierarchy of the views on the screen as XML in jeka-output/android/ui-dumps, prints its " +
            "path, then one line per view with a text, a description, an id or clickable, with the point to tap.")
    public void uiDump() {
        Adb adb = adb();
        String serial = adb.selectDevice(device);
        String xml = adb.uiDump(serial);
        Path target = projectKBean.project.getOutputDir().resolve("android/ui-dumps/ui-" + timestamp() + ".xml");
        AndroidFiles.createDirectories(target.getParent());
        try {
            Files.writeString(target, xml);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("UI dump: " + target);
        UiDumps.summary(xml).forEach(System.out::println);
    }

    @JkDoc("Sends input to the device, in this order: tap, swipe, text, key (options of 'input'), as " +
            "'jeka android: input input.tap=540,1200 input.text=hello input.key=ENTER'.")
    public void input() {
        if ((input.tap == null || input.tap.isBlank()) && (input.swipe == null || input.swipe.isBlank()) && (input.text == null || input.text.isBlank())
                && (input.key == null || input.key.isBlank())) {
            throw new IllegalStateException("Nothing to send: set input.tap, input.swipe, input.text or input.key, as "
                    + "'jeka android: input input.tap=540,1200'.");
        }
        Adb adb = adb();
        String serial = adb.selectDevice(device);
        if (!(input.tap == null || input.tap.isBlank())) {
            int[] point = ints("tap", input.tap, 2, 2);
            adb.tap(serial, point[0], point[1]);
            System.out.println("Tapped " + point[0] + "," + point[1]);
        }
        if (!(input.swipe == null || input.swipe.isBlank())) {
            int[] points = ints("swipe", input.swipe, 4, 5);
            adb.swipe(serial, points[0], points[1], points[2], points[3], points.length == 5 ? points[4] : 300);
            System.out.println("Swiped " + input.swipe.trim());
        }
        if (!(input.text == null || input.text.isBlank())) {
            adb.text(serial, input.text);
            System.out.println("Typed " + input.text.length() + " characters");
        }
        if (!(input.key == null || input.key.isBlank())) {
            adb.key(serial, input.key);
            System.out.println("Pressed " + input.key.trim());
        }
    }

    static int[] ints(String name, String value, int min, int max) {
        String[] parts = value.trim().split("\\s*,\\s*");
        if (parts.length < min || parts.length > max) {
            throw new IllegalArgumentException("Invalid " + name + " '" + value + "': expected " + min
                    + (min == max ? "" : " or " + max) + " comma-separated integers.");
        }
        int[] result = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                result[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid " + name + " '" + value + "': '" + parts[i]
                        + "' is not an integer.");
            }
        }
        return result;
    }

    private static String timestamp() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
    }

    // ----------------------------------- Internals --------------------------------------------

    // The one of the Kotlin plugin, with its compiler plugins, as Compose. This plugin doesn't depend on it.
    private JkKotlinCompiler kotlinCompiler() {
        for (KBean bean : getRunbase().getBeans()) {
            if (bean.getClass().getName().equals("dev.jeka.plugins.kotlin.KotlinKBean")) {
                try {
                    Object kotlinJvm = bean.getClass().getMethod("getKotlinJvm").invoke(bean);
                    return (JkKotlinCompiler) kotlinJvm.getClass().getMethod("getKotlinCompiler").invoke(kotlinJvm);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Cannot get the Kotlin compiler of the Kotlin plugin", e);
                }
            }
        }
        throw new IllegalStateException("The instrumented tests are in Kotlin: add 'dev.jeka:kotlin-plugin' to "
                + "'jeka.classpath', and set '@kotlin=on'.");
    }

    private String installApk(AndroidAppBuild build) {
        Path apk = build.apkPath();
        if (!Files.isRegularFile(apk)) {
            throw new IllegalStateException("No APK found at " + apk + ". Build it first: "
                    + "'jeka project: pack android: " + "install'.");
        }
        Adb adb = adb();
        String serial = adb.selectDevice(device);
        adb.install(serial, apk);
        return serial;
    }

    private Path distributionCredentials() {
        String file = distribution.credentialsFile;
        if (file == null || file.isBlank()) {
            file = System.getenv("GOOGLE_APPLICATION_CREDENTIALS");
        }
        if (file == null || file.isBlank()) {
            throw new IllegalStateException("No service account: set '@android.distribution.credentialsFile', or the "
                    + "GOOGLE_APPLICATION_CREDENTIALS environment variable, to its JSON key file.");
        }
        Path path = getBaseDir().resolve(file.trim());
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException("No service account key found at " + path + ".");
        }
        return path;
    }

    private static List<String> commaSeparated(String text) {
        return text == null ? List.of()
                : Arrays.stream(text.split(",")).map(String::trim).filter(item -> !item.isEmpty()).toList();
    }

    private static String megabytes(Path file) {
        try {
            return String.format(Locale.ROOT, "%.1f", Files.size(file) / 1e6);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private AndroidAppBuild requireApp(String command) {
        if (type != Type.APP) {
            throw new IllegalStateException("'android: " + command + "' needs an application: set "
                    + "'@android.type=APP'.");
        }
        return appBuild(projectKBean.project);
    }

    private static void print(String label, Path path) {
        print(label, path.toString());
    }

    private static void print(String label, String value) {
        System.out.println(String.format("%-19s: %s", label, value));
    }

    private static String existence(Path path) {
        return Files.exists(path) ? "" : " (none)";
    }

    private AndroidLibraryBuild libraryBuild(JkProject project) {
        return new AndroidLibraryBuild(project, new Settings());
    }

    private AndroidAppBuild appBuild(JkProject project) {
        return new AndroidAppBuild(project, new Settings());
    }

    private class Settings implements AndroidAppBuild.AppSettings {

        @Override
        public List<String> resourceConfigurations() {
            return (resourceConfigurations == null || resourceConfigurations.isBlank()) ? List.of()
                    : Arrays.stream(resourceConfigurations.split(",")).map(String::trim)
                    .filter(config -> !config.isEmpty()).toList();
        }

        @Override
        public List<String> packagingExcludes() {
            return (packagingExcludes == null || packagingExcludes.isBlank()) ? List.of()
                    : Arrays.stream(packagingExcludes.split(",")).map(String::trim)
                    .filter(pattern -> !pattern.isEmpty()).toList();
        }

        @Override
        public boolean transitiveRClass() {
            return transitiveRClass;
        }

        @Override
        public String namespace() {
            return requiredNamespace();
        }

        @Override
        public int minSdk() {
            return resolvedMinSdk();
        }

        @Override
        public String compileSdk() {
            return compileSdk;
        }

        @Override
        public Map<String, Path> featureModules() {
            Map<String, Path> result = new LinkedHashMap<>();
            if ((dynamicFeatures == null || dynamicFeatures.isBlank())) {
                return result;
            }
            for (String dir : dynamicFeatures.split(",")) {
                if (dir.isBlank()) {
                    continue;
                }
                JkRunbase featureRunbase = getRunbase().findRunbase(dir.trim()).orElse(null);
                if (featureRunbase == null) {
                    throw new IllegalStateException("Dynamic feature module '" + dir.trim() + "' not found: run "
                            + "the build from the parent directory, whose _jeka.child-bases lists the app and its "
                            + "features.");
                }
                JkProject featureProject = featureRunbase.load(ProjectKBean.class).project;
                featureProject.pack.run();
                result.put(featureProject.getBaseDir().getFileName().toString(),
                        featureProject.artifactLocator.getArtifactPath("", "zip"));
            }
            return result;
        }

        @Override
        public boolean abiSplits() {
            return abiSplits;
        }

        @Override
        public boolean densitySplits() {
            return densitySplits;
        }

        @Override
        public NativeBuild.Options nativeOptions() {
            return new NativeBuild.Options(sdk(), nativeCode.ndkVersion.trim(), nativeCode.cmakeVersion.trim(), abiList(), resolvedMinSdk(),
                    buildTypeOptions().debuggable,
                    (nativeCode.cmakeArguments == null || nativeCode.cmakeArguments.isBlank()) ? List.of() : List.of(nativeCode.cmakeArguments.trim().split("\\s+")));
        }

        @Override
        public Path androidJar() {
            return AndroidKBean.this.androidJar();
        }

        @Override
        public Aapt2 aapt2() {
            return AndroidKBean.this.aapt2();
        }

        @Override
        public String applicationId() {
            return resolvedApplicationId();
        }

        @Override
        public int targetSdk() {
            return resolvedTargetSdk();
        }

        @Override
        public int versionCode() {
            return resolvedVersionCode();
        }

        @Override
        public String versionName() {
            return resolvedVersionName();
        }

        @Override
        public String manifestMergerVersion() {
            return toolVersions.manifestMerger;
        }

        @Override
        public String bundletoolVersion() {
            return toolVersions.bundletool;
        }

        @Override
        public Tools tools() {
            return AndroidKBean.this.tools();
        }

        @Override
        public Dexer dexer() {
            return new Dexer(tools(), toolVersions.r8, androidJar(), resolvedMinSdk(),
                    coreLibraryDesugaring ? new Desugaring(tools(), desugarJdkLibsVersion) : null);
        }

        @Override
        public Signing signing() {
            return new Signing(tools(), toolVersions.apksig);
        }

        @Override
        public String buildTypeName() {
            return AndroidKBean.this.buildTypeName();
        }

        @Override
        public boolean verifyResources() {
            return verifyResources != null ? verifyResources : buildType == BuildType.RELEASE;
        }

        @Override
        public boolean fastCompression() {
            return buildType == BuildType.DEBUG;
        }

        @Override
        public JkBuildTypeOptions buildType() {
            return buildTypeOptions();
        }

        @Override
        public Signing.SigningConfig signingConfig() {
            return AndroidKBean.this.signingConfig();
        }

        @Override
        public String desugaring() {
            return coreLibraryDesugaring ? desugarJdkLibsVersion : null;
        }

        @Override
        public List<BuildConfigs.Field> resValues() {
            List<String> specs = new ArrayList<>();
            specs.add(resValues);
            specs.addAll(variant().flavorValues(options -> options.resValues));
            specs.add(buildTypeOptions().resValues);
            return BuildConfigs.parseResValues(specs.toArray(new String[0]));
        }

        @Override
        public List<Path> sourceSetDirs() {
            List<String> sourceSets = new ArrayList<>(variant().sourceSets());
            Collections.reverse(sourceSets);
            return sourceSets.stream().map(name -> getBaseDir().resolve("src").resolve(name)).toList();
        }

        @Override
        public String variantName() {
            return variant().name();
        }
    }

    private String buildTypeName() {
        return buildType.name().toLowerCase();
    }

    private JkBuildTypeOptions buildTypeOptions() {
        return buildType == BuildType.RELEASE ? release : debug;
    }

    private static String describe(JkBuildTypeOptions options) {
        StringBuilder sb = new StringBuilder();
        if (options.debuggable) {
            sb.append(", debuggable");
        }
        if (options.minify) {
            sb.append(", minified");
        }
        if (options.shrinkResources) {
            sb.append(", resources shrunk");
        }
        return sb.isEmpty() ? "" : " (" + sb.substring(2) + ")";
    }

    // The key of the build type, the debug key for the debug build type, or none
    private Signing.SigningConfig signingConfig() {
        JkBuildTypeOptions options = buildTypeOptions();
        String prefix = "@android." + buildTypeName() + ".";
        if ((options.keystore == null || options.keystore.isBlank())) {
            return buildType == BuildType.DEBUG ? Signing.SigningConfig.debug() : null;
        }
        if (options.keyAlias == null || options.keyAlias.isBlank()) {
            throw new IllegalStateException(prefix + "keystore is set: set also " + prefix + "keyAlias.");
        }
        if (options.storePassword == null || options.storePassword.isBlank()) {
            throw new IllegalStateException("No password for the keystore " + options.keystore.trim() + ": "
                    + prefix + "storePassword is " + (options.storePassword == null ? "not set" : "empty")
                    + ". If it refers to an environment variable, as '" + prefix + "storePassword=${android.store.password:}' "
                    + "for ANDROID_STORE_PASSWORD, set this variable.");
        }
        String keyPassword = (options.keyPassword == null || options.keyPassword.isBlank()) ? options.storePassword : options.keyPassword;
        return new Signing.SigningConfig(getBaseDir().resolve(options.keystore.trim()), options.storePassword,
                options.keyAlias.trim(), keyPassword);
    }

    private void generateViewBindings(Path dir) {
        if (!viewBinding) {
            return;
        }
        // The layouts of the source sets with a higher priority replace those of lower priority
        List<String> sourceSets = new ArrayList<>(variant().sourceSets());
        Collections.reverse(sourceSets);
        int count = 0;
        for (String sourceSet : sourceSets) {
            count += ViewBindings.generate(getBaseDir().resolve("src").resolve(sourceSet).resolve("res"),
                    requiredNamespace(), dir);
        }
        JkLog.verbose("%s View Binding classes generated.", count);
    }

    private void generateBuildConfig(Path dir) {
        JkBuildTypeOptions options = buildTypeOptions();
        List<String> specs = new ArrayList<>();
        specs.add(buildConfigFields);
        specs.addAll(variant().flavorValues(flavorOptions -> flavorOptions.buildConfigFields));
        specs.add(options.buildConfigFields);
        List<BuildConfigs.Field> custom = BuildConfigs.parseFields(specs.toArray(new String[0]));
        if (!buildConfig && custom.isEmpty()) {
            return;
        }
        List<BuildConfigs.Field> fields = new java.util.ArrayList<>();
        // Not a constant, as the Android Gradle plugin: javac doesn't remove the code depending on it
        fields.add(new BuildConfigs.Field("boolean", "DEBUG",
                "Boolean.parseBoolean(\"" + options.debuggable + "\")"));
        if (type == Type.APP) {
            fields.add(new BuildConfigs.Field("String", "APPLICATION_ID",
                    BuildConfigs.javaString(resolvedApplicationId())));
        } else {
            fields.add(new BuildConfigs.Field("String", "LIBRARY_PACKAGE_NAME",
                    BuildConfigs.javaString(requiredNamespace())));
        }
        fields.add(new BuildConfigs.Field("String", "BUILD_TYPE", BuildConfigs.javaString(buildTypeName())));
        if (!variant().flavors().isEmpty()) {
            fields.add(new BuildConfigs.Field("String", "FLAVOR",
                    BuildConfigs.javaString(String.join("", variant().flavors().stream()
                            .map(name -> name == variant().flavors().get(0) ? name : Variants.capitalize(name))
                            .toList()))));
        }
        if (type == Type.APP) {
            fields.add(new BuildConfigs.Field("int", "VERSION_CODE", Integer.toString(resolvedVersionCode())));
            fields.add(new BuildConfigs.Field("String", "VERSION_NAME",
                    BuildConfigs.javaString(resolvedVersionName())));
        }
        fields.addAll(custom);
        BuildConfigs.writeBuildConfig(dir, requiredNamespace(), fields);
    }

    private String requiredNamespace() {
        if ((namespace == null || namespace.isBlank())) {
            throw new IllegalStateException("No namespace set. Add '@android.namespace=<package>' to "
                    + "jeka.properties, e.g. '@android.namespace=com.example.myapp'. " + Guide.POINTER);
        }
        return namespace.trim();
    }

    private String resolvedApplicationId() {
        String flavorId = variant().flavorValue(options -> options.applicationId);
        String base = flavorId != null ? flavorId.trim()
                : (applicationId == null || applicationId.isBlank()) ? requiredNamespace() : applicationId.trim();
        String suffix = buildTypeOptions().applicationIdSuffix;
        return base + variant().flavorSuffix(options -> options.applicationIdSuffix)
                + ((suffix == null || suffix.isBlank()) ? "" : suffix.trim());
    }

    // The base app of a FEATURE module, compiled, as loaded in the multi-module build
    private FeatureBuild.Base base() {
        JkRunbase baseRunbase = baseRunbase();
        AndroidKBean baseAndroid = baseRunbase.load(AndroidKBean.class);
        JkProject baseProject = baseRunbase.load(ProjectKBean.class).project;
        baseProject.compilation.runIfNeeded();
        return new FeatureBuild.Base(baseAndroid.resolvedApplicationId(), baseAndroid.resolvedVersionCode(),
                baseAndroid.resolvedVersionName(), baseAndroid.appBuild(baseProject).binaryResources(),
                baseProject.compilation.layout.resolveClassDir());
    }

    // The classes and the dependencies of the base app, to compile a FEATURE module against
    private List<Path> baseClasspath() {
        JkProject baseProject = baseRunbase().load(ProjectKBean.class).project;
        List<Path> result = new ArrayList<>();
        result.add(baseProject.compilation.layout.resolveClassDir());
        result.addAll(baseProject.compilation.resolveDependenciesAsFiles());
        return result;
    }

    private JkRunbase baseRunbase() {
        if ((baseModule == null || baseModule.isBlank())) {
            throw new IllegalStateException("A FEATURE module needs its base app: set '@android.baseModule=../app'.");
        }
        JkRunbase result = getRunbase().findRunbase(baseModule.trim()).orElse(null);
        if (result == null) {
            throw new IllegalStateException("Base module '" + baseModule.trim() + "' not found: run the build "
                    + "from the parent directory, whose _jeka.child-bases lists the app and its features.");
        }
        return result;
    }

    // The R classes are generated as class files, in a jar compiled against, as by the Android Gradle plugin. Not a
    // runtime dependency: the app dexes them with its classes, and a library leaves them out of its AAR.
    private static void useRClasses(JkProject project, Path jar) {
        Path rClassJar = jar.toAbsolutePath().normalize();
        project.compilation.dependencies.modify(deps -> deps.andFiles(rClassJar));
        project.pack.runtimeDependencies.modify(deps -> deps.minus(rClassJar));
    }

    // Runs after the other generators: the processed sources may use the R classes
    private void addKspGenerator(JkProject project) {
        if ((ksp.processors == null || ksp.processors.isBlank())) {
            return;
        }
        project.compilation.addSourceGenerator(Ksp.GENERATOR_NAME, (Path dir) -> new Ksp(project, tools(),
                ksp.version.trim()).run(List.of(ksp.processors.trim().split("\\s+")),
                (ksp.options == null || ksp.options.isBlank()) ? List.of() : List.of(ksp.options.trim().split("\\s+")), dir));
    }

    private List<String> abiList() {
        return java.util.Arrays.stream(nativeCode.abis.split(",")).map(String::trim).filter(abi -> !abi.isEmpty()).toList();
    }

    private int resolvedMinSdk() {
        Integer flavorMinSdk = variant().flavorValue(options -> options.minSdk);
        return flavorMinSdk != null ? flavorMinSdk : minSdk;
    }

    private int resolvedVersionCode() {
        Integer flavorVersionCode = variant().flavorValue(options -> options.versionCode);
        return flavorVersionCode != null ? flavorVersionCode : versionCode;
    }

    private Map<String, JkFlavorOptions> flavorMap() {
        Map<String, JkFlavorOptions> result = new LinkedHashMap<>();
        flavors.getEntries().forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    // The variant selected by @android.flavor and @android.buildType
    Variants.Variant variant() {
        return Variants.select(flavorMap(), flavorDimensions, flavor, buildTypeName());
    }

    // A module of the build, as '../lib', declared as a dependency of a flavor or of a build type
    private JkDependency moduleDependency(String path) {
        JkRunbase runbase = getRunbase().findRunbase(path).orElse(null);
        if (runbase == null) {
            throw new IllegalStateException("'" + path + "' is not a module of the build, nor Maven coordinates: "
                    + "the dependencies of a flavor or of a build type are Maven coordinates or the paths of modules, "
                    + "as 'androidx.annotation:annotation:1.9.1' or '../lib'.");
        }
        return runbase.load(ProjectKBean.class).project.toDependency();
    }

    // The dependencies of the selected flavors and build type
    private List<String> variantDependencies() {
        List<String> specs = new ArrayList<>(variant().flavorValues(options -> options.dependencies));
        specs.add(buildTypeOptions().dependencies);
        List<String> result = new ArrayList<>();
        for (String spec : specs) {
            if (spec != null) {
                for (String coordinate : spec.split("[\\s,]+")) {
                    if (!coordinate.isBlank()) {
                        result.add(coordinate.trim());
                    }
                }
            }
        }
        return result;
    }

    private int resolvedTargetSdk() {
        if (targetSdk != null) {
            return targetSdk;
        }
        String major = compileSdk.trim().split("[.-]")[0];
        try {
            return Integer.parseInt(major);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Cannot compute the target SDK from @android.compileSdk=" + compileSdk
                    + ": set '@android.targetSdk'.");
        }
    }

    private String resolvedVersionName() {
        String flavorName = variant().flavorValue(options -> options.versionName);
        String base;
        if (flavorName != null) {
            base = flavorName.trim();
        } else if (!(versionName == null || versionName.isBlank())) {
            base = versionName.trim();
        } else {
            JkVersion version = projectKBean.project.getVersion();
            base = version.isUnspecified() ? "1.0" : version.getValue();
        }
        String suffix = buildTypeOptions().versionNameSuffix;
        return base + variant().flavorSuffix(options -> options.versionNameSuffix)
                + ((suffix == null || suffix.isBlank()) ? "" : suffix.trim());
    }

    private JkAndroidSdk sdk() {
        if (!(sdkHome == null || sdkHome.isBlank())) {
            return JkAndroidSdk.ofLocal(getBaseDir().resolve(sdkHome.trim()));
        }
        return JkAndroidSdk.ofDownloaded(acceptLicense);
    }

    private Path androidJar() {
        return sdk().getAndroidJar(compileSdk);
    }

    private Adb adb() {
        return new Adb(sdk().getAdb());
    }

    private Tools tools() {
        return new Tools(projectKBean.project.dependencyResolver.getRepos());
    }

    private synchronized Aapt2 aapt2() {
        if (aapt2 == null) {
            aapt2 = Aapt2.of(projectKBean.project.dependencyResolver.getRepos(), toolVersions.aapt2);
        }
        return aapt2;
    }

}
