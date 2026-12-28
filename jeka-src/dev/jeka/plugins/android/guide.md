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
@project.javaVersion=17

# Kotlin, with the Compose compiler
@kotlin=on
@kotlin.plugin.0=org.jetbrains.kotlin:kotlin-compose-compiler-plugin

@android=on
@android.type=APP
@android.namespace=com.example.hello
@android.compileSdk=36
@android.minSdk=26
# To increase with each version given to users
@android.versionCode=1
# KSP processors, separated by spaces, and their options
@android.kspProcessors=androidx.room:room-compiler:2.8.5
@android.kspOptions=room.generateKotlin=true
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

## Run on an emulator

```shell
jeka android: emulator                # starts it without window, and returns when it is ready. Can run during a build
jeka project: pack android: run       # builds, installs and starts the app
jeka android: uiDump                  # what is on screen: texts, descriptions, and the point to tap for each
jeka android: input tap=540,1200      # also text=hello, key=BACK, swipe=x1,y1,x2,y2
jeka android: screenshot              # prints the path of the PNG
jeka android: logcat                  # last log lines of the app
jeka android: emulatorStop
```

To chain many actions, call adb directly, it is faster: `~/.jeka/cache/android/sdk/platform-tools/adb`.

## Go further

- Release build: `jeka project: pack -D@android.buildType=RELEASE`, with `@android.release.minify=true` for R8.
  `jeka android: bundle` creates the AAB.
- `jeka android: lint` runs Android Lint.
- `jeka android: --doc` lists all the options and commands. Flavors, native code, modules, libraries:
  https://github.com/jeka-dev/android-plugin
