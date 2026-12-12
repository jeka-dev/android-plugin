package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.system.JkProcess;
import dev.jeka.core.api.utils.JkUtilsPath;
import dev.jeka.core.api.utils.JkUtilsSystem;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Builds the native code of the module with the NDK, for each ABI: with CMake (src/main/cpp/CMakeLists.txt) or
 * ndk-build (src/main/jni/Android.mk).
 */
final class NativeBuild {

    static final String DEFAULT_NDK_VERSION = "30.0.16248370";

    static final String DEFAULT_CMAKE_VERSION = "3.31.0";

    static final List<String> ALL_ABIS = List.of("armeabi-v7a", "arm64-v8a", "x86", "x86_64");

    /**
     * Options of the native build.
     */
    record Options(JkAndroidSdk sdk, String ndkVersion, String cmakeVersion, List<String> abis, int minSdk,
                   boolean debug, List<String> cmakeArguments) {
    }

    private final Path baseDir;

    private final Path workDir;

    NativeBuild(Path baseDir, Path workDir) {
        this.baseDir = baseDir;
        this.workDir = workDir;
    }

    Path cmakeLists() {
        return baseDir.resolve("src/main/cpp/CMakeLists.txt");
    }

    Path androidMk() {
        return baseDir.resolve("src/main/jni/Android.mk");
    }

    boolean hasNativeCode() {
        return Files.isRegularFile(cmakeLists()) || Files.isRegularFile(androidMk());
    }

    /**
     * Builds the native libraries, and returns them by ABI. Returns an empty map if the module has no native code.
     */
    Map<String, List<Path>> build(Options options) {
        if (!hasNativeCode()) {
            return Map.of();
        }
        for (String abi : options.abis()) {
            if (!ALL_ABIS.contains(abi)) {
                throw new IllegalStateException("Unknown ABI '" + abi + "'. ABIs: " + ALL_ABIS + ".");
            }
        }
        Path ndk = options.sdk().getNdk(options.ndkVersion());
        String buildType = options.debug() ? "debug" : "release";
        Path libsDir = workDir.resolve("native/" + buildType + "/libs");
        JkLog.startTask("build-native-code");
        try {
            if (Files.isRegularFile(cmakeLists())) {
                Path cmake = options.sdk().getCmake(options.cmakeVersion());
                for (String abi : options.abis()) {
                    buildWithCmake(ndk, cmake, abi, options, libsDir.resolve(abi));
                }
            } else {
                buildWithNdkBuild(ndk, options, libsDir);
            }
        } finally {
            JkLog.endTask();
        }
        Map<String, List<Path>> result = new TreeMap<>();
        for (String abi : options.abis()) {
            List<Path> libs = sharedLibraries(libsDir.resolve(abi));
            if (!options.debug()) {
                libs = strip(ndk, libs, workDir.resolve("native/release/stripped").resolve(abi));
            }
            result.put(abi, libs);
        }
        JkLog.info("Native libraries built for %s: %s", options.abis(), result.values().stream()
                .flatMap(List::stream).map(path -> path.getFileName().toString()).distinct().sorted().toList());
        return result;
    }

    private void buildWithCmake(Path ndk, Path cmake, String abi, Options options, Path outputDir) {
        String executable = cmake.resolve(JkUtilsSystem.IS_WINDOWS ? "bin/cmake.exe" : "bin/cmake").toString();
        String ninja = cmake.resolve(JkUtilsSystem.IS_WINDOWS ? "bin/ninja.exe" : "bin/ninja").toString();
        Path buildDir = workDir.resolve("native/" + (options.debug() ? "debug" : "release") + "/cmake").resolve(abi);
        JkUtilsPath.createDirectories(outputDir);
        List<String> configure = new ArrayList<>(List.of(
                "-S", cmakeLists().getParent().toString(),
                "-B", buildDir.toString(),
                "-G", "Ninja",
                "-DCMAKE_MAKE_PROGRAM=" + ninja,
                "-DCMAKE_TOOLCHAIN_FILE=" + ndk.resolve("build/cmake/android.toolchain.cmake"),
                "-DANDROID_NDK=" + ndk,
                "-DANDROID_ABI=" + abi,
                "-DANDROID_PLATFORM=android-" + options.minSdk(),
                "-DCMAKE_BUILD_TYPE=" + (options.debug() ? "Debug" : "Release"),
                "-DCMAKE_LIBRARY_OUTPUT_DIRECTORY=" + outputDir.toAbsolutePath(),
                "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON"));
        configure.addAll(options.cmakeArguments());
        Tools.run(JkProcess.of(Path.of(executable), configure.toArray(new String[0])), "cmake (" + abi + ")");
        Tools.run(JkProcess.of(Path.of(executable), "--build", buildDir.toString()), "cmake --build (" + abi + ")");
    }

    private void buildWithNdkBuild(Path ndk, Options options, Path libsDir) {
        Path ndkBuild = ndk.resolve(JkUtilsSystem.IS_WINDOWS ? "ndk-build.cmd" : "ndk-build");
        List<String> args = new ArrayList<>(List.of(
                "NDK_PROJECT_PATH=null",
                "APP_BUILD_SCRIPT=" + androidMk(),
                "APP_ABI=" + String.join(" ", options.abis()),
                "APP_PLATFORM=android-" + options.minSdk(),
                "NDK_OUT=" + workDir.resolve("native/" + (options.debug() ? "debug" : "release") + "/obj"),
                "NDK_LIBS_OUT=" + libsDir,
                "NDK_DEBUG=" + (options.debug() ? "1" : "0")));
        Path applicationMk = androidMk().resolveSibling("Application.mk");
        if (Files.isRegularFile(applicationMk)) {
            args.add("NDK_APPLICATION_MK=" + applicationMk);
        }
        Tools.run(JkProcess.of(ndkBuild, args.toArray(new String[0])), "ndk-build");
    }

    private static List<Path> sharedLibraries(Path dir) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(path -> path.getFileName().toString().endsWith(".so")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Removes the debug symbols, as the Android Gradle plugin does for release builds
    private static List<Path> strip(Path ndk, List<Path> libs, Path targetDir) {
        Path strip = llvmStrip(ndk);
        JkUtilsPath.createDirectories(targetDir);
        List<Path> result = new ArrayList<>();
        for (Path lib : libs) {
            Path target = targetDir.resolve(lib.getFileName());
            Tools.run(JkProcess.of(strip, "--strip-unneeded", "-o", target.toString(), lib.toString()), "llvm-strip");
            result.add(target);
        }
        return result;
    }

    static Path llvmStrip(Path ndk) {
        Path prebuilt = ndk.resolve("toolchains/llvm/prebuilt");
        try (Stream<Path> hosts = Files.list(prebuilt)) {
            Path host = hosts.filter(Files::isDirectory).findFirst()
                    .orElseThrow(() -> new IllegalStateException("No LLVM toolchain in " + prebuilt));
            return host.resolve(JkUtilsSystem.IS_WINDOWS ? "bin/llvm-strip.exe" : "bin/llvm-strip");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
