![Build Status](https://github.com/jeka-dev/android-plugin/actions/workflows/main.yml/badge.svg)

# Android plugin for JeKa

Builds Android libraries (AAR) with [JeKa](https://jeka.dev), from the command line, without Android Studio and
without installing the Android SDK.

The plugin is designed for terminals, scripts and AI agents: plain output, clear errors, non-zero exit codes, and
outputs written to known paths. The roadmap (applications, device commands, previews…) is in
[#1](https://github.com/jeka-dev/android-plugin/issues/1).

> **Status: phase 1, Android libraries only.** Not released yet.
> It needs JeKa 0.11.80 or greater (not released yet): with older versions, the AAR dependencies declared without
> `<type>aar</type>` are not found, and the AAR can't be published.

## Features

- Compiles Java and Kotlin sources against the `android.jar` of the chosen Android SDK platform.
- Resolves AAR dependencies (AndroidX, Material…) from Google's Maven repository and Maven Central.
- Compiles resources with aapt2, and generates the `R` classes of the library and of its AAR dependencies.
- Checks that the resources reference existing resources of the library and of its dependencies.
- Creates the AAR: `classes.jar`, `res/`, `assets/`, `AndroidManifest.xml`, `R.txt`, consumer ProGuard rules.
- Publishes it to Maven repositories, with `<packaging>aar</packaging>`.
- Downloads what it needs on first use, and caches it in the JeKa cache: the SDK platform from Google's SDK repository
  (checksum verified), aapt2 for the current OS from Google's Maven repository.

## How to use

Add the plugin and configure it in `jeka.properties`:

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

# Accepts the Android SDK license, to let the plugin download the SDK platform: read it first.
@android.acceptLicense=true
```

Declare the dependencies in `jeka.project.deps`, as for any JeKa project:

```ini
[compile]
androidx.appcompat:appcompat:1.7.0
```

Put the sources in the usual Android layout:

```
src/main/AndroidManifest.xml   # optional for a library: package and uses-sdk are set by the plugin
src/main/java/                 # Java sources (src/main/kotlin with the Kotlin plugin)
src/main/res/                  # Android resources
src/main/assets/               # assets, optional
consumer-rules.pro             # ProGuard rules for the consumers of the library, optional
```

Then:

```shell
jeka project: pack          # creates jeka-output/<moduleId>.aar
jeka maven: publishLocal    # publishes the AAR to the local JeKa repository
jeka android: info          # prints the SDK, the tools and the output paths
jeka android: --doc         # lists the options
```

### Android SDK license

The SDK platform (`android.jar`) is licensed under the
[Android Software Development Kit License Agreement](https://developer.android.com/studio/terms). The plugin
downloads it only if you set `@android.acceptLicense=true`; otherwise the build stops and says so.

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

## Options

| Property | Default | Description |
|---|---|---|
| `@android.namespace` | | Package of the generated `R` class and of the manifest. Required. |
| `@android.compileSdk` | `36` | Version of the SDK platform to compile against, e.g. `36` or `36.1`. |
| `@android.minSdk` | `24` | Minimum API level, written in the manifest. |
| `@android.acceptLicense` | `false` | Accepts the Android SDK license, to download the SDK platform. |
| `@android.sdkHome` | | Local Android SDK to use instead of downloading the SDK platform. |
| `@android.aapt2Version` | `9.5.3-16666295` | Version of `com.android.tools.build:aapt2`. |
| `@android.type` | `LIBRARY` | `LIBRARY`, or `APP` (not supported yet). |

## How it works

`@android=on` configures the `project` KBean:

1. Adds Google's Maven repository (`https://dl.google.com/android/maven2/`).
2. Replaces each `.aar` of the classpaths by the jars it contains, extracted in `~/.jeka/cache/android/aars`.
3. Adds `android.jar` to the compile classpath.
4. Before compilation, writes the manifest (`package` from the namespace, `uses-sdk` from `minSdk`), compiles the
   resources with `aapt2 compile`, generates the library `R` class with `aapt2 link --static-lib --merge-only`
   (non-final ids, as consumers renumber them), checks the resource references against the AAR dependencies,
   and generates the `R` classes of the AAR dependencies from their `R.txt`. Skipped when the inputs are unchanged.
5. Creates the AAR as the main artifact. The `R` classes are left out of `classes.jar`: the consumers generate them.

## Limitations

- Libraries only: applications (APK, AAB) and device commands come in
  [phase 2](https://github.com/jeka-dev/android-plugin/issues/3).
- `android.jar` is on the classpath rather than the boot classpath: Java APIs missing from Android are not reported at
  compile time.
- No build types, flavors, BuildConfig, data binding, NDK, unit tests with Android stubs, lint: see the
  [roadmap](https://github.com/jeka-dev/android-plugin/issues/1).

## Sample

[samples/library](samples/library) is a small library using AppCompat. From this repository:

```shell
./jeka base: pack                        # builds the plugin
cd samples/library
../../jeka -Djeka.version=<0.11.80 or greater> -D@android.acceptLicense=true project: pack
```
