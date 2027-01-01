# Build an Android app with JeKa

This page is enough to create, build, run and test an app: no need to read the README, the sources of the plugin, nor
`jeka --llms`. Nothing to install: the JDK, the Android SDK and the emulator are downloaded on first use.

## Create

Three files at the root of the project, here for Kotlin, Jetpack Compose and Room. Remove what you don't use.

`jeka.properties`:

```properties
jeka.version=${jekaVersion}
jeka.java.version=21
jeka.classpath=dev.jeka:android-plugin:${pluginVersion} & dev.jeka:kotlin-plugin

@project=on
@project.moduleId=com.example:hello
@project.version=1.0.0
@project.javaVersion=21

# Kotlin, with the Compose compiler
@kotlin=on
@kotlin.plugins.0=org.jetbrains.kotlin:kotlin-compose-compiler-plugin

@android=on
@android.type=APP
@android.namespace=com.example.hello
@android.compileSdk=36
@android.minSdk=26
# Default: the namespace
@android.applicationId=com.example.hello
# To increase with each version given to users
@android.versionCode=1
# KSP processors, separated by spaces, and their options
@android.ksp.processors=androidx.room:room-compiler:2.8.5
@android.ksp.options=room.generateKotlin=true
# Accepts https://developer.android.com/studio/terms : only if your user agrees
@android.acceptLicense=true
```

`jeka.project.deps`, one `group:name:version` per line. These versions work together with `compileSdk` 36:

```ini
[compile]
androidx.activity:activity-compose:1.12.4
androidx.compose.material3:material3:1.4.0
androidx.compose.ui:ui:1.11.4
androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0
androidx.lifecycle:lifecycle-runtime-compose:2.10.0
androidx.room:room-runtime:2.8.5

[test]
junit:junit:4.13.2
org.junit.vintage:junit-vintage-engine:5.13.4
```

`.gitignore`: `/jeka-output/` and `/.jeka-work/`.

Then the usual Android layout: `src/main/AndroidManifest.xml` (without `package` nor SDK versions, which come from
`jeka.properties`), `src/main/kotlin`, `src/main/java`, `src/main/res`, and the tests in `src/test/kotlin`.

## Build and test

```shell
jeka project: test pack           # unit tests, on the JVM, then the APK: jeka-output/com.example.hello.apk
jeka project: test pack --clean   # same, from scratch
jeka project: test "test.includePatterns=.*NotesTest"
jeka project: depTree             # to understand a dependency problem
```

A build that succeeds ends with `APK (debug) created at ...`. One that fails has a line starting with `ERROR`, and a non-zero
exit code. The APK is signed with a debug key kept from a build to the next: a new version installs over the former one.

Tests that need Android classes on the JVM use Robolectric: add `org.robolectric:robolectric:4.18.1` and
`androidx.test.ext:junit:1.3.0` to `[test]`. The plugin gives it the manifest and the resources of the app. For Compose
screens, add `androidx.compose.ui:ui-test-junit4:1.11.4`.

Tests on a device go in `src/androidTest/kotlin`, and run with the emulator started (see below):

```properties
# In jeka.properties. The last two are for Compose screens: createAndroidComposeRule<MainActivity>()
@android.androidTest.dependencies=androidx.test:runner:1.7.0 androidx.test.ext:junit:1.3.0 androidx.compose.ui:ui-test-junit4:1.11.4
@android.debug.dependencies=androidx.compose.ui:ui-test-manifest:1.11.4
```

```shell
jeka project: pack android: connectedTest                                       # all of them
jeka project: pack android: connectedTest androidTest.className=com.example.hello.ScreenTest
```

## Dependencies

Declare the root module of a library, without `-android` nor `-jvm`, as with Gradle: `com.squareup.okhttp3:okhttp:5.4.0`. JeKa reads its
Gradle module metadata and uses its Android module, `okhttp-android`, or its JVM one if it has no Android module (Kotlin Multiplatform
libraries). If another library brings `okhttp-jvm`, the Android one replaces it too: no duplicate, nothing to exclude. `jeka project: depTree`
tells the module used: `okhttp-jvm:5.4.0 [Android variant: okhttp-android]`. A library with a jar and an AAR gives its AAR.

## Several modules

An app can stay at the root of the project, and share the module `core` with a second app, `other`. The modules inherit the
properties of the root, but those that start with `_`:

```properties
# jeka.properties, at the root
jeka.version=${jekaVersion}
jeka.java.version=21
jeka.classpath=dev.jeka:android-plugin:${pluginVersion} & dev.jeka:kotlin-plugin
_jeka.child-bases=core, other
@project=on
@project.version=1.0.0
@project.javaVersion=21
@kotlin=on
@android=on
@android.compileSdk=36
@android.minSdk=26
@android.acceptLicense=true
_@project.moduleId=com.example:hello
_@kotlin.plugins.0=org.jetbrains.kotlin:kotlin-compose-compiler-plugin
_@android.type=APP
_@android.namespace=com.example.hello

# core/jeka.properties: an Android library. For plain Kotlin, replace the last two lines with @android=off
@project.moduleId=com.example:core
@android.type=LIBRARY
@android.namespace=com.example.core

# other/jeka.properties
@project.moduleId=com.example:other
@kotlin.plugins.0=org.jetbrains.kotlin:kotlin-compose-compiler-plugin
@android.type=APP
@android.namespace=com.example.other
```

Each module has its own `jeka.project.deps`, `src` and `jeka-output`. An app uses `core` with its path in `[compile]`: `./core` for
the app at the root, `../core` for `other`.

```shell
jeka project: test pack               # all the modules, from the root
jeka -cb=other project: test pack     # one module
jeka -cb=other android: run           # the commands on a device are for one module
```

## Editions (product flavors)

```properties
@android.buildConfig=true
@android.flavors.free.applicationIdSuffix=.free
@android.flavors.free.buildConfigFields=int MAX_ITEMS=3; boolean ADS=true
@android.flavors.paid.applicationIdSuffix=.paid
@android.flavors.paid.buildConfigFields=int MAX_ITEMS=100; boolean ADS=false
```

The code reads `BuildConfig.MAX_ITEMS` and `BuildConfig.FLAVOR`. What is specific to an edition goes in `src/free/kotlin`,
`src/free/res`..., which add to `src/main`, or replace its resources.

```shell
jeka android: buildVariants                          # tests and packs all the editions, at the same time
# -> jeka-output/variants/freeDebug/com.example.hello.apk and jeka-output/variants/paidDebug/com.example.hello.apk
jeka project: test pack -D@android.flavor=paid       # only one, in jeka-output, as without flavors
```

## Release

```properties
@android.release.minify=true
@android.release.shrinkResources=true
@android.release.keystore=release.jks
@android.release.keyAlias=mykey
# From the environment variable KEYSTORE_PASSWORD. With the ':', the debug builds don't need it
@android.release.storePassword=${keystore.password:}
```

```shell
KEYSTORE_PASSWORD=... jeka project: test pack -D@android.buildType=RELEASE       # jeka-output/com.example.hello.apk
KEYSTORE_PASSWORD=... jeka android: buildVariants -D@android.buildType=RELEASE   # .../variants/freeRelease, paidRelease
```

R8 applies the rules of the libraries, and those of `proguard-rules.pro` if this file exists. The key also signs
`jeka android: bundle`, which creates the AAB. The version is `@project.version` and `@android.versionCode`.

## Run on an emulator

```shell
jeka android: emulator                # starts it without window, and returns when it is ready. Can run during a build
jeka project: pack android: run       # builds, installs and starts the app
jeka android: uiDump                  # what is on screen: texts, descriptions, and the point to tap for each
jeka android: input input.tap=540,1200   # also input.text=hello, input.key=BACK, input.swipe=x1,y1,x2,y2
jeka android: screenshot              # prints the path of the PNG
jeka android: logcat                  # last log lines of the app
jeka android: emulatorStop
```

To chain many actions, or to install an APK of `jeka-output/variants`, call adb directly, it is faster:
`~/.jeka/cache/android/sdk/platform-tools/adb`. The app reaches a server of this machine at `10.0.2.2`, also without internet.

## Go further

- `jeka android: lint` runs Android Lint.
- `jeka android: --doc` lists all the options and commands. Native code, publishing a library, view binding:
  https://github.com/jeka-dev/android-plugin
