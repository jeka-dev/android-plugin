<img src="https://raw.githubusercontent.com/jeka-dev/jeka/master/docs/images/plugins/android.png" alt="Android + JeKa" width="360">

![Build Status](https://github.com/jeka-dev/android-plugin/actions/workflows/main.yml/badge.svg)

# Android Plugin for JeKa

Builds Android libraries (AAR) and applications (APK, AAB) with [JeKa](https://jeka.dev), and drives devices and
emulators, without Android Studio and without installing the Android SDK.

Use it from the command line, or from your IDE: IntelliJ IDEA (with the
[JeKa plugin](https://plugins.jetbrains.com/plugin/24505-jeka) or `jeka intellij: sync`), VS Code (with the Java
extension, after `jeka eclipse: sync`) or Eclipse. See [In the IDE](#in-the-ide).

The plugin is designed for terminals, scripts and AI agents too: plain output, clear errors, non-zero exit codes,
and outputs written to known paths. The roadmap is in [#1](https://github.com/jeka-dev/android-plugin/issues/1).

> **Status: all the phases of the roadmap.** Not released yet.
> It needs JeKa 0.12.0 or greater (tested with JeKa 0.12.0): with older versions, the AAR dependencies declared without
> `<type>aar</type>` are not found or found in two versions, the code of Kotlin Multiplatform dependencies is
> missing, the AAR can't be published, and the dependencies of each module are resolved again at each build.

## Quick start

```shell
jeka -cp=dev.jeka:android-plugin:<version> android: guide
```

prints [one page](jeka-src/dev/jeka/plugins/android/guide.md) with all you need to create, build, run and test an app. It is
in the plugin, so it matches its version. Give this command to your AI agent: it won't have to read the rest of this README.

## Features

- Compiles Java and Kotlin sources against the `android.jar` of the chosen Android SDK platform.
- Resolves AAR dependencies (AndroidX, Material…) from Google's Maven repository and Maven Central.
- Compiles resources with aapt2, and generates the `R` classes of the module and of its AAR dependencies.
- **Libraries**: checks the resource references, creates the AAR (`classes.jar`, `res/`, `assets/`,
  `AndroidManifest.xml`, `R.txt`, consumer ProGuard rules), and publishes it with `<packaging>aar</packaging>`.
- **Applications**: merges the manifests of the app and of its AAR dependencies, links the resources, converts the
  classes to dex with D8, and creates the APK, aligned and signed with the debug key. Creates the Android App Bundle
  (AAB) with bundletool.
- **Build types**: debug and release, each with its options: R8 shrinking and obfuscation (with the ProGuard rules
  of the app, of its AARs and of its jars), resource shrinking, signing key, application id and version name
  suffixes. `BuildConfig` class and generated resources (`resValue`).
- **Devices**: lists them, installs, starts, stops and uninstalls the app, prints its logs, takes screenshots.
- **Testers**: sends the APK to their phones with Firebase App Distribution, without the Firebase CLI.
- Downloads what it needs on first use, and caches it in the JeKa cache: the SDK platform and the platform tools
  (adb) from Google's SDK repository (checksum verified); aapt2, D8, the manifest merger, apksig and bundletool from
  Google's Maven repository.
- Fast rebuilds: each dependency is dexed once and cached; resources and the APK are rebuilt only when their inputs
  change.

## Initialization

**Required.** The plugin has no effect on the build until it is initialized. Having it in `jeka.classpath`, or setting its
properties, is not enough. Either:

- add `@android=on` to *jeka.properties*, to [initialize it](https://jeka-dev.github.io/jeka/concepts/kbean-lifecycle/#which-kbeans-are-initialized) on every run of `jeka`;
- or name it on the command line, to initialize it for that run only: `jeka project: pack android:`.

| Command | Without initialization | With initialization |
|---|---|---|
| `jeka project: compile` | Compiles without the Android SDK: Android classes are not found. | Compiles against the Android SDK, with the classes generated from the resources. |
| `jeka project: pack` | Creates a plain jar. | Creates the AAR of a library, or the APK of an app (`@android.type=APP`). |
| `jeka android: bundle`, `install`, `run`... | Work: naming `android` initializes it. | Same. |

## Applications

`jeka.properties`:

```properties
jeka.classpath=dev.jeka:android-plugin:<version>

@project=on
@project.moduleId=com.example:hello
@project.version=1.0.0
@project.javaVersion=17

@android=on
@android.type=APP
@android.namespace=com.example.hello
@android.compileSdk=36
@android.minSdk=24

# Accepts the Android SDK license, to let the plugin download the SDK platform and adb: read it first.
@android.acceptLicense=true
```

`@android=on` is required: see [Initialization](#initialization).

`jeka.project.deps`:

```ini
[compile]
androidx.appcompat:appcompat:1.7.0
```

The manifest (`src/main/AndroidManifest.xml`) declares the activities; class names may be relative to the namespace
(`.MainActivity`). The plugin sets the package, the SDK versions and the version code and name.

```shell
jeka project: pack                  # creates jeka-output/<moduleId>.apk, signed with the debug key
jeka android: bundle                # creates jeka-output/<moduleId>.aab
jeka android: emulator              # starts a headless emulator (downloaded on first use), prints its serial
jeka android: devices               # lists the devices and emulators: serial, state, model
jeka project: pack android: run     # builds, installs and starts the app
jeka android: install               # installs the APK
jeka android: logcat                # prints the last log lines of the app
jeka project: pack android: distribute   # sends the APK to testers' phones with Firebase App Distribution
jeka android: screenshot            # saves a screenshot in jeka-output/android/screenshots/ and prints its path
jeka android: preview               # renders the Compose previews on the device, as PNGs and an HTML page
jeka android: connectedTest         # runs the instrumented tests of src/androidTest on the device
jeka android: lint                  # runs Android Lint
jeka android: uiDump                # saves the views on screen as XML, prints them with the point to tap
jeka android: input input.tap=540,1200   # taps; also input.swipe=x1,y1,x2,y2, input.text=..., input.key=BACK
jeka android: stop                  # stops the app
jeka android: emulatorStop          # stops the emulator
jeka android: uninstall             # uninstalls the app
```

With several devices connected, pass the serial of one: `-D@android.device=emulator-5554`.

`android: emulator` downloads the emulator and a system image matching the machine (arm64-v8a on Apple Silicon,
even when the JVM runs under Rosetta; x86_64 otherwise), creates the virtual device in
`~/.jeka/cache/android/avd`, apart from those of Android Studio, and waits until it has booted. Choose the image with
`@android.emulator.api` (default 36) and `@android.emulator.image` (`default`, `google_apis`, `google_apis_playstore`).

The debug build is signed with the debug key of the Android SDK tools (`~/.android/debug.keystore`) if it exists, so
that the app can replace one built by Android Studio; otherwise with a debug key generated in the JeKa cache.

### Release builds

```properties
@android.release.minify=true                 # R8: shrinks, optimizes and obfuscates; rules in proguard-rules.pro
@android.release.shrinkResources=true        # removes the unused resources
@android.release.keystore=release.jks
@android.release.keyAlias=release
@android.release.storePassword=${android.store.password:}  # read from the ANDROID_STORE_PASSWORD env variable
```

The `:` lets the debug builds run without this variable. It needs JeKa 0.12.5: with an older one, write
`${android.store.password}`, and define an empty `android.store.password=` above, which the variable overrides.

```shell
jeka project: pack android: bundle -D@android.buildType=RELEASE
```

The APK and the bundle are signed with this key; without keystore, they are left unsigned (and aligned), with a
warning. R8 writes the mapping file to `jeka-output/android/mapping.txt`.

Each build type has its options, as `@android.debug.applicationIdSuffix=.debug` to install both side by side:
`jeka android: --doc` lists them.

### Send the app to a phone: Firebase App Distribution

`jeka project: pack android: distribute` uploads the APK of the selected variant to
[Firebase App Distribution](https://firebase.google.com/docs/app-distribution), gives it to testers, and prints the link to
install it. Testers are notified. Firebase lists this product as no-cost.

```properties
@android.distribution.appId=1:1234567890:android:0a1b2c3d4e5f67890
@android.distribution.testers=me@example.com
```

```shell
export GOOGLE_APPLICATION_CREDENTIALS=$HOME/keys/firebase-key.json
jeka project: pack android: distribute distribution.releaseNotes="New home screen"
```

Once, in Firebase:

1. In the [Firebase console](https://console.firebase.google.com), create a project, add an Android app to it with the
   application id of the variant (with its suffix, as `com.example.hello.debug`), and open *App Distribution* for this app.
   The file `google-services.json` is not needed. The app id is in the settings of the project.
2. In the [service accounts](https://console.cloud.google.com/iam-admin/serviceaccounts) of the same project, create one with
   the role *Firebase App Distribution Admin*, and a JSON key. This file gives access to App Distribution: keep it out of Git.
   On a CI server, write it from a secret. `@android.distribution.credentialsFile` sets its path instead of the environment
   variable.

Once, on the phone: accept the invitation received by email, with the Google account that was invited, and allow the
installation of apps from this source when Android asks for it.

- Each build must be signed with the same key, or Android refuses to replace the installed one. The debug key is generated on
  each machine: use a keystore of your own (`@android.debug.keystore`) to distribute from several machines or from CI.
- Uploading the same APK again keeps its release, and gives it to the new testers.
- `@android.distribution.groups` gives the release to groups of testers, created in the console.
- Firebase deletes a release 150 days after its upload.
- Only APKs are sent, not bundles (AAB).

### Jetpack Compose

Compose code is compiled by the Compose compiler plugin of Kotlin: add the Kotlin plugin and the Compose libraries.

```properties
jeka.classpath=dev.jeka:android-plugin:<version> & dev.jeka:kotlin-plugin
@kotlin=on
@kotlin.plugins.0=org.jetbrains.kotlin:kotlin-compose-compiler-plugin
```

```ini
[compile]
androidx.activity:activity-compose:1.11.0
androidx.compose.material3:material3:1.4.0
androidx.compose.ui:ui-tooling-preview:1.11.4
```

Kotlin sources go in `src/main/kotlin`. Recent AndroidX libraries need a recent `compileSdk`: the build stops and
lists the libraries needing more than `@android.compileSdk`, read from their AAR metadata.

#### Previews

`jeka project: pack android: preview` renders each top-level `@Preview` function of `src/main/kotlin` on the device
(or emulator), with the `PreviewActivity` of `androidx.compose.ui:ui-tooling`, which must be a dependency of the
debug build. It saves a PNG per preview and an `index.html` in `jeka-output/android/previews/`, and prints their
paths. `@android.preview.filter=Home` renders only the previews whose name contains `Home`. Previews are rendered at
the size of the device: `widthDp`, `heightDp` and `showBackground` are ignored, and previews declared in classes are
not found. Rendering on the JVM, without device, is not supported yet.

### View Binding and core library desugaring

```properties
@android.viewBinding=true              # ActivityMainBinding for activity_main.xml, in <namespace>.databinding
@android.coreLibraryDesugaring=true    # java.time and other recent Java APIs below their Android version
```

View Binding adds `androidx.databinding:viewbinding`; desugaring uses `com.android.tools:desugar_jdk_libs`, dexed
once with L8 and added to the APK. In minified builds, L8 shrinks it to the classes the app references.

### Annotation processing and KSP

- Java annotation processors go in the `[processor]` section of `jeka.project.deps`, as for any JeKa project.
- KSP processors run before compilation, on the Kotlin and Java sources and the generated ones (`BuildConfig`,
  View Binding), with the `R` classes on their classpath, as Room:

  ```properties
  @android.ksp.processors=androidx.room:room-compiler:2.8.5
  @android.ksp.options=room.generateKotlin=true
  ```

### Legacy multidex

Below `minSdk` 21, the classes needed at start go in `classes.dex`: those of the components of the manifest (rules
from aapt2) and the default ones (`Application`, `Instrumentation`, backup agents, `androidx.multidex`). Add
`androidx.multidex:multidex` and use `MultiDexApplication`, as with the Android Gradle plugin.

### Product flavors and variants

```properties
@android.flavors.free.applicationIdSuffix=.free
@android.flavors.free.buildConfigFields=int MAX_ITEMS=3
@android.flavors.paid.versionCode=2
@android.flavors.paid.dependencies=com.example:billing:1.0
```

```shell
jeka android: variants                                       # lists freeDebug, freeRelease, paidDebug, paidRelease
jeka project: pack -D@android.flavor=paid -D@android.buildType=RELEASE
```

`jeka android: buildVariants` tests and packs all the flavors in one command, for the selected build type: each one in its JVM
and in its directory, `jeka-output/variants/paidDebug`. They run at the same time, unless the app depends on other modules of
the build. `@android.outputDir` gives such a directory to a single build.

A variant is a flavor of each dimension and a build type. Its source sets are, from the highest priority:
`src/<variant>` (as `src/paidRelease`), `src/<buildType>`, `src/<flavor>` (and the combination of the flavors with
several dimensions), then `src/main`. Each holds `java`, `kotlin`, `res`, `assets` and an `AndroidManifest.xml`
merged into the main one. Java and Kotlin sources are added; resources and assets of higher priority replace those
of lower priority.

Flavor options: `dimension`, `applicationId`, `applicationIdSuffix`, `versionCode`, `versionName`,
`versionNameSuffix`, `minSdk`, `buildConfigFields`, `resValues`, `dependencies`. With several dimensions, declare
them with `@android.flavorDimensions=tier,env` (the first one has the highest priority) and select a flavor of each:
`-D@android.flavor=paid,staging`. Without selection, the first flavor of each dimension is used. Build types also
take `dependencies`, as `@android.debug.dependencies=androidx.compose.ui:ui-tooling:1.11.4`. Dependencies are Maven
coordinates or paths of modules of the build, as `@android.flavors.play.dependencies=../wear-interface`.
`BuildConfig` gets a `FLAVOR` field.

Libraries have flavors too: their sources, dependencies, resources, assets and manifests are merged the same way. In
the AAR, a resource of a flavor replaces the one of `src/main` of the same type and name, whatever its file; the
elements of a flavor manifest replace those of the same tag and `android:name`.

### Tests and quality

- **Local unit tests** (`src/test/java`, `src/test/kotlin`) run on the JVM with `jeka project: test`, with
  `android.jar` on their classpath. For Robolectric, add `org.robolectric:robolectric`, `junit:junit` and
  `org.junit.vintage:junit-vintage-engine` to the `[test]` dependencies: the plugin writes the
  `com/android/tools/test_config.properties` read by Robolectric: the resources, manifest and assets of the app, or
  of the library, and those of their AAR dependencies, as `includeAndroidResources` in Gradle. In a library, the
  unit tests get `R` classes with the ids of these resources.
- **Instrumented tests** (`src/androidTest/kotlin` and `src/androidTest/java`) run on the device with `jeka project: pack android: connectedTest`:
  the plugin builds the test APK, with `@android.androidTest.dependencies` (default `androidx.test:runner` and
  `androidx.test.ext:junit`) pinned to the versions of the app, and the resources and assets of `src/androidTest`,
  runs AndroidJUnitRunner, prints a line per test (`PASSED`, `FAILED` with its stack, `IGNORED`) and a summary, and
  fails if a test fails. `androidTest.className` selects a class or a method; `androidTest.animationsDisabled=true` turns
  the animations
  off, as Espresso needs.
- **Visual regression**: `android: previewRecord` saves the Compose previews as reference images in
  `src/test/previews`; `android: previewCheck` renders them again and compares them (`SAME`, `DIFFERENT` with the share
  of pixels and a diff image, `NEW`). The status bar is frozen (demo mode) so that captures are reproducible.
- **Android Lint**: `android: lint` checks the sources, resources and manifests of the variant, prints the text
  report, writes an HTML one in `jeka-output/android/lint`, and fails on errors (`lint.failOnError`,
  `lint.warningsAsErrors`). `lint.disable` lists checks to disable, and `lint.config` points to a `lint.xml`.

### Native code, splits, modules and dynamic features

- **Native code**: put a `CMakeLists.txt` in `src/main/cpp` (or an `Android.mk` in `src/main/jni` for ndk-build). The
  NDK (`@android.nativeCode.ndkVersion`) and CMake (`@android.nativeCode.cmakeVersion`) are downloaded on first use; the
  code is built for
  `@android.nativeCode.abis` (all four by default) with `minSdk` as platform, stripped in release builds, and packaged in
  `lib/<abi>/` of the APK, or `jni/<abi>/` of the AAR. `@android.nativeCode.cmakeArguments` adds CMake arguments.
- **Splits**: `@android.abiSplits=true` also creates an APK per ABI (`<module>-arm64-v8a.apk`),
  `@android.densitySplits=true` an APK per density (`<module>-xxhdpi.apk`), next to the universal one. Give them
  distinct version codes before publishing them.
- **Multi-module projects**: a module depends on another with its relative path in `jeka.project.deps`, as
  `../lib`: the AAR of the library is built first, and its code, resources and manifest go in the app. Run the
  build from the parent directory, whose `jeka.properties` lists the modules with `_jeka.child-bases=lib, app`
  (and disables its own KBeans with `_@project=off` and `_@android=off`).
- **Dynamic features**: a module with `@android.type=FEATURE` and `@android.baseModule=../app` holds a feature, with
  `<dist:module>` in its manifest. The app lists them with `@android.dynamicFeatures=../feature`, and
  `android: bundle`, run from the parent directory, puts them in its bundle. `android: installBundle` installs the
  bundle on the device as Google Play would.

### BuildConfig and generated resources

```properties
@android.buildConfig=true
@android.buildConfigFields=String API_URL="https://api.example.com"; int RETRIES=3
@android.release.buildConfigFields=String API_URL="https://api.example.com/prod"
@android.resValues=string build_label=Built by JeKa
```

`BuildConfig` holds `DEBUG`, `BUILD_TYPE`, and `APPLICATION_ID`, `VERSION_CODE`, `VERSION_NAME` for an app
(`LIBRARY_PACKAGE_NAME` for a library), then the custom fields; those of the build type replace the common ones.
As with the Android Gradle plugin, `DEBUG` is `Boolean.parseBoolean("true")`, not a constant: javac keeps the code
depending on it.

## Libraries

`jeka.properties`:

```properties
jeka.classpath=dev.jeka:android-plugin:<version>

@project=on
@project.moduleId=com.example:greeting
@project.version=1.0.0
@project.javaVersion=17

@android=on
@android.namespace=com.example.greeting
@android.compileSdk=36
@android.minSdk=24
@android.acceptLicense=true
```

```shell
jeka project: pack          # creates jeka-output/<moduleId>.aar
jeka maven: publishLocal    # publishes the AAR to the local JeKa repository
```

Before publishing to a remote repository (`maven: publish`), the plugin checks the resource references of the library
against its dependencies and compresses the AAR with the default level, as for a `RELEASE` build.

## In the IDE

Generate the sources (`BuildConfig`, View Binding, KSP) and the `R` classes once, then the IDE metadata:

```shell
jeka project: compile
jeka intellij: sync     # IntelliJ IDEA: .idea/*.iml
jeka eclipse: sync      # VS Code (Java extension) and Eclipse: .classpath and .project
```

The IDE then gets the `android.jar` of the platform, the AAR dependencies, the source folders of the build type and
flavors, and the generated sources (Eclipse metadata from JeKa 0.11.80): completion, navigation and refactoring work as in any Java or Kotlin project.
Run the `jeka` commands from the IDE's terminal or run configurations, and sync again after changing the
dependencies or the resources' ids.

The IDE sees the project as a plain Java or Kotlin one: there is no layout editor, no Compose preview pane and no
Android run configuration, which come with Android Studio's Gradle support. Use `android: run`, `android: preview`
and `android: screenshot` instead.

## Layout

```
src/main/AndroidManifest.xml   # required for an app, optional for a library
src/main/java/                 # Java sources (src/main/kotlin with the Kotlin plugin)
src/main/res/                  # Android resources
src/main/assets/               # assets, optional
consumer-rules.pro             # libraries: ProGuard rules for their consumers, optional
```

`jeka android: info` prints the SDK, the tools and the output paths; `jeka android: --doc` lists the options and
commands.

### Android SDK license

The SDK platform (`android.jar`), the platform tools (`adb`), the emulator and the system images are licensed under the
[Android Software Development Kit License Agreement](https://developer.android.com/studio/terms). The plugin
downloads them only if you set `@android.acceptLicense=true`; otherwise the build stops and says so.

To use an installed Android SDK instead, set its location; nothing is downloaded from the SDK repository then:

```properties
@android.sdkHome=/Users/me/Library/Android/sdk
```

### Kotlin

Add the Kotlin plugin as well:

```properties
jeka.classpath=dev.jeka:android-plugin:<version> & dev.jeka:kotlin-plugin
@kotlin=on
```

Kotlin sources can use the `R` classes from JeKa 0.11.80.

## Properties

| Property | Default | Description |
|---|---|---|
| `@android.type` | `LIBRARY` | `LIBRARY` or `APP`. |
| `@android.buildType` | `DEBUG` | `DEBUG` or `RELEASE`. |
| `@android.debug.*`, `@android.release.*` | | Options of each build type: `debuggable`, `minify`, `shrinkResources`, `proguardFiles`, `applicationIdSuffix`, `versionNameSuffix`, `buildConfigFields`, `resValues`, `keystore`, `storePassword`, `keyAlias`, `keyPassword`. |
| `@android.flavors.<name>.*` | | Product flavors and their options (see above). |
| `@android.flavorDimensions` | | Flavor dimensions, comma-separated. |
| `@android.flavor` | first flavors | Selected flavors, one per dimension. |
| `@android.outputDir` | `jeka-output` | Output directory, to keep the builds of several variants apart. |
| `@android.buildConfig` | `false` | Generates the `BuildConfig` class. |
| `@android.buildConfigFields` | | Custom `BuildConfig` fields, as `String API_URL="https://x"; int RETRIES=3`. |
| `@android.resValues` | | Generated resources, as `string label=Hello; bool flag=true`. A library packs them in its AAR. |
| `@android.verifyResources` | in `RELEASE` builds and before publishing | A library checks with aapt2 that its references to the resources of its dependencies resolve. `DEBUG` builds skip it: the link of the app fails on an unresolved reference anyway, naming the library. |
| `@android.transitiveRClass` | `false` | The `R` class of a library also declares the resources of its dependencies, as `android.nonTransitiveRClass=false` in Gradle. |
| `@android.viewBinding` | `false` | Generates the View Binding classes. |
| `@android.coreLibraryDesugaring` | `false` | Desugars the Java library APIs (java.time...) for older Android versions. |
| `@android.input.tap`, `input.swipe`, `input.text`, `input.key` | | What `android: input` sends. |
| `@android.preview.filter` | | Renders only the previews whose function name contains this text. |
| `@android.nativeCode.abis` | the four ABIs | ABIs of the native code. |
| `@android.nativeCode.ndkVersion`, `@android.nativeCode.cmakeVersion` | `30.0.16248370`, `3.31.0` | Versions of the NDK and of CMake. |
| `@android.abiSplits`, `@android.densitySplits` | `false` | Creates an APK per ABI, per density. |
| `@android.baseModule` | | Base app of a `FEATURE` module. |
| `@android.dynamicFeatures` | | Dynamic feature modules of an app. |
| `@android.ksp.processors`, `ksp.options` | | KSP processors (Maven coordinates) and their options. |
| `@android.emulator.api` | `36` | API level of the system image of `android: emulator`. |
| `@android.emulator.image` | `default` | Kind of system image: `default` (AOSP), `google_apis`, `google_apis_playstore`. |
| `@android.namespace` | | Package of the `R` class, and of the classes named relatively in the manifest. Required. |
| `@android.applicationId` | the namespace | Application id of an app. |
| `@android.compileSdk` | `36` | Version of the SDK platform to compile against, e.g. `36`, `36.1` or `37` (found as `android-37.0`). |
| `@android.minSdk` | `24` | Minimum API level. |
| `@android.targetSdk` | API level of `compileSdk` | API level an app targets. |
| `@android.resourceConfigurations` | all | Languages and densities an app keeps, as `en,fr,pt-rBR` (`resourceConfigurations` in Gradle). |
| `@android.packagingExcludes` | none | Files left out of the APK besides the default ones, as globs: `META-INF/README.md,**/*.txt` (`packaging.resources.excludes` in Gradle). |
| `@android.lint.disable`, `lint.config` | | Lint checks to disable, and a `lint.xml` configuration. |
| `@android.androidTest.animationsDisabled` | `false` | Animations off during the instrumented tests. |
| `@android.versionCode` | `1` | Version code of an app. |
| `@android.versionName` | the project version | Version name of an app. |
| `@android.acceptLicense` | `false` | Accepts the Android SDK license, to download the SDK platform and adb. |
| `@android.sdkHome` | | Local Android SDK to use instead of downloading from the SDK repository. |
| `@android.distribution.*` | | Options of `android: distribute`: `appId`, `credentialsFile`, `testers`, `groups`, `releaseNotes`. |
| `@android.device` | the only one connected | Serial of the device used by the device commands. |
| `@android.logcatLines` | `200` | Number of lines printed by `android: logcat`. |
| `@android.toolVersions.aapt2` | `9.5.3-16666295` | Version of `com.android.tools.build:aapt2`. |
| `@android.toolVersions.r8` | `9.5.36` | Version of `com.android.tools:r8` (D8). |
| `@android.toolVersions.manifestMerger` | `32.5.3` | Version of `com.android.tools.build:manifest-merger`. |
| `@android.toolVersions.apksig` | `9.5.3` | Version of `com.android.tools.build:apksig`. |
| `@android.toolVersions.bundletool` | `1.18.3` | Version of `com.android.tools.build:bundletool`. |

## How it works

`@android=on` configures the `project` KBean:

1. Adds Google's Maven repository (`https://dl.google.com/android/maven2/`).
2. Replaces each `.aar` of the classpaths by the jars it contains, extracted in `~/.jeka/cache/android/aars`.
   Drops `kotlin-stdlib-jdk7` and `-jdk8` older than 1.8 when `kotlin-stdlib` 1.8+ is there, as it contains them
   (Gradle does it with the constraints of its module metadata). For Kotlin Multiplatform dependencies, resolves
   their Android module, or their JVM one, also in place of a JVM module brought by another library. `jeka project: depTree`
   [tells the one used](https://jeka-dev.github.io/jeka/concepts/dependency-resolution/#kotlin-multiplatform-libraries).
3. Adds `android.jar` to the compile classpath, not to the runtime one.
4. Before compilation, processes the manifest and the resources, and generates the `R` classes. Skipped when the
   inputs are unchanged. The `R` classes are written as class files (`jeka-output/android/r-classes`), as the
   Android Gradle plugin does: javac compiles against them, and they are copied with the compiled classes. Each module
   depends on up to hundreds of `R` classes: as sources, they were 1.15 million lines to compile in AntennaPod.
   aapt2 runs as daemons (`aapt2 daemon`), as in the Android Gradle plugin: one per module built at the same time,
   started on first use and stopped at the end of the build, instead of a process per command (105 for AntennaPod).
   `-Djeka.android.aapt2.daemon=false` runs a process per command instead.
   - Library: `aapt2 link --static-lib --merge-only` gives the library `R` class (non-final ids, as consumers
     renumber them). In `DEBUG` builds, its `R.txt` is read from the resource files instead, as the Android Gradle
     plugin does, with the same symbols (`-Djeka.android.parseResources=false` links them). In `RELEASE` builds and before publishing (`@android.verifyResources`), the resource
     references are checked against the AAR dependencies; the `R` classes of the dependencies come from their
     `R.txt`, generated once for all the modules (cached in `~/.jeka/cache/android/r-classes`).
   - App: the manifest merger merges the manifests of the app and of its AARs; `aapt2 link` links all the resources
     and gives the app `R` class; the `R` class of each AAR holds the symbols of its `R.txt`, with the ids of the app.
5. Creates the main artifact:
   - Library: the AAR. The `R` classes are left out of `classes.jar`: the consumers generate them.
   - App: D8 dexes each dependency once (cached in `~/.jeka/cache/android/dex`), merges them once (for
     `minSdk` 21+), and dexes the project classes at each build: only the groups of classes that changed, in a debug
     build with `minSdk` 24+ and without core library desugaring. With `minify`, R8 processes the classes and the
     dependencies instead, with default rules (as `proguard-android-optimize.txt`), the rules of the app, those of
     the AARs (`proguard.txt`), those embedded in the jars (`META-INF/com.android.tools/r8/`, or
     `META-INF/proguard/`) and those of aapt2 (classes referenced by the manifest and the layouts). With
     `shrinkResources`, R8 also shrinks the resources, linked in proto format then converted back.
     The APK holds the resources, the dex files, the Java resources of the dependencies and the native libraries of
     the AARs, aligned; apksig signs it.

   `DEBUG` builds compress their AAR, APK and bundle with the fastest level, and the archives read only by the build
   (`R` classes, classes to dex) are always compressed so: `RELEASE` builds and published AARs keep the default level.

`android: bundle` links the resources again in proto format, and builds the bundle with bundletool from the same
dex files; it is signed with jarsigner.

## Limitations

- In minified builds, the desugared library keeps the classes the app references, with all their members.
- No Data Binding (Google recommends View Binding or Compose), and no rendering of the previews on the JVM: previews
  are rendered on a device or an emulator.
- Two build types only, `debug` and `release`.
- Lint reads the project without the Gradle model: the modules a module depends on are given to Lint as libraries
  (AARs), not as projects. When a view id is declared in the module and in such a dependency with different view
  types, Lint may report the cast to the type of the module as wrong (`WrongViewCast`).
- Dynamic features: their own dependencies (besides those of the base app) are not supported; build and bundle them
  from the parent directory. On-demand delivery works through Google Play only; locally, `installBundle` installs
  the install-time features, which bundletool merges into the base APK.
- `android.jar` is on the classpath rather than the boot classpath: Java APIs missing from Android are not reported at
  compile time.

## Examples

From this repository, build the plugin first with `./jeka jekasrc: pack`, then:

- [samples/library](samples/library): a small library using AppCompat.
  `cd samples/library && jeka -D@android.acceptLicense=true project: pack`
- [samples/app](samples/app): an app with an AppCompat activity, resources, assets, View Binding, `BuildConfig`,
  core library desugaring and a minified release build.
- [samples/flavors](samples/flavors): an app with `free` and `paid` flavors, each with its code, resources and
  `BuildConfig` fields, and a manifest for debug builds.
- [samples/native](samples/native): an app calling C++ code through JNI, built with CMake.
- [samples/modules](samples/modules): an app depending on a library module of the same project.
- [samples/dynamic](samples/dynamic): an app with a dynamic feature module, in its bundle.
- [samples/room](samples/room): an app in Kotlin with a Room database, processed by KSP.
- [samples/compose](samples/compose): an app in Kotlin with Jetpack Compose and Material 3. It needs the Kotlin
  plugin of the same JeKa version.
  `cd samples/app && jeka -D@android.acceptLicense=true project: pack android: run`
