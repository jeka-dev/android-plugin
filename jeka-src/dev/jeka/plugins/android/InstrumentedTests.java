package dev.jeka.plugins.android;

import java.nio.file.StandardCopyOption;

import dev.jeka.core.api.depmanagement.JkDependencySet;
import dev.jeka.core.api.depmanagement.resolution.JkResolveResult;
import dev.jeka.core.api.file.JkPathMatcher;
import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.file.JkPathTreeSet;
import dev.jeka.core.api.java.JkJavaCompileSpec;
import dev.jeka.core.api.java.JkJavaCompilerToolChain;
import dev.jeka.core.api.java.JkJavaVersion;
import dev.jeka.core.api.kotlin.JkKotlinCompiler;
import dev.jeka.core.api.kotlin.JkKotlinJvmCompileSpec;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.system.JkLog;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Instrumented tests: builds the test APK from src/androidTest/kotlin and src/androidTest/java, then runs it on a device with the app.
 */
final class InstrumentedTests {

    static final String RUNNER = "androidx.test.runner.AndroidJUnitRunner";

    static final String DEFAULT_DEPENDENCIES = "androidx.test:runner:1.7.0 androidx.test.ext:junit:1.3.0";

    private final JkProject project;

    private final AndroidAppBuild.AppSettings settings;

    private final Supplier<JkKotlinCompiler> kotlinCompiler;

    /**
     * @param kotlinCompiler Called only if there are Kotlin tests.
     */
    InstrumentedTests(JkProject project, AndroidAppBuild.AppSettings settings,
                      Supplier<JkKotlinCompiler> kotlinCompiler) {
        this.project = project;
        this.settings = settings;
        this.kotlinCompiler = kotlinCompiler;
    }

    // Kotlin and Java files can be in both directories, as in Android Studio
    private JkPathTreeSet sources() {
        return JkPathTreeSet.ofRoots(project.getBaseDir().resolve("src/androidTest/kotlin"),
                project.getBaseDir().resolve("src/androidTest/java"));
    }

    private boolean hasSources(String pattern) {
        return sources().andMatcher(JkPathMatcher.of(pattern)).containFiles();
    }

    private Path testResDir() {
        return project.getBaseDir().resolve("src/androidTest/res");
    }

    private Path testAssetsDir() {
        return project.getBaseDir().resolve("src/androidTest/assets");
    }

    private Path workDir() {
        return project.getOutputDir().resolve("android/android-test");
    }

    Path testApk() {
        return project.getOutputDir().resolve(project.artifactLocator.getMainArtifactPath().getFileName().toString()
                .replaceFirst("\\.apk$", "") + "-androidTest.apk");
    }

    String testApplicationId() {
        return settings.applicationId() + ".test";
    }

    /**
     * Builds the signed test APK: the test classes and the test dependencies missing from the app.
     */
    Path buildTestApk(List<String> dependencies) {
        boolean kotlinTests = hasSources("**/*.kt");
        boolean javaTests = hasSources("**/*.java");
        if (!kotlinTests && !javaTests) {
            throw new IllegalStateException("No instrumented test found in src/androidTest/kotlin nor "
                    + "src/androidTest/java of " + project.getBaseDir() + ".");
        }
        Path workDir = workDir();
        if (Files.exists(workDir)) {
            AndroidFiles.deleteQuietly(workDir, false);
        }
        AndroidFiles.createDirectories(workDir);

        // Test dependencies, with the versions of the app for the modules they share, as the Android Gradle plugin
        // does: the test APK runs in the process of the app, and other versions would shadow those of the app
        JkResolveResult appResult = project.pack.resolveRuntimeDependencies();
        JkDependencySet testDeps = JkDependencySet.of()
                .withVersionProvider(appResult.getDependencyTree().getResolvedVersions());
        for (String dependency : dependencies) {
            testDeps = testDeps.and(dependency);
        }
        List<Path> testFiles = project.dependencyResolver.resolveFiles(testDeps);
        Set<Path> appFiles = new HashSet<>(normalized(appResult.getFiles().toList()));
        List<Path> testOnlyFiles = normalized(testFiles).stream().filter(file -> !appFiles.contains(file)).toList();
        List<AarArchive> testOnlyAars = AarDependencies.aarsOf(testOnlyFiles);

        // Manifest, merged with those of the test AARs, and resources
        Aapt2 aapt2 = settings.aapt2();
        Path mainManifest = workDir.resolve("main-AndroidManifest.xml");
        writeTestManifest(mainManifest);
        Path manifest = workDir.resolve("AndroidManifest.xml");
        List<String> mergerArgs = new ArrayList<>(List.of("--main", mainManifest.toString()));
        List<String> libManifests = testOnlyAars.stream().map(aar -> aar.getDir().resolve("AndroidManifest.xml"))
                .filter(Files::isRegularFile).map(Path::toString).toList();
        if (!libManifests.isEmpty()) {
            mergerArgs.addAll(List.of("--libs", String.join(java.io.File.pathSeparator, libManifests)));
        }
        mergerArgs.addAll(List.of("--property", "PACKAGE=" + testApplicationId(),
                "--property", "MIN_SDK_VERSION=" + settings.minSdk(),
                "--property", "TARGET_SDK_VERSION=" + settings.targetSdk(),
                "--remove-tools-declarations", "--log", "WARNING", "--out", manifest.toString()));
        settings.tools().runJava(Tools.MANIFEST_MERGER + ":" + settings.manifestMergerVersion(),
                "com.android.manifmerger.Merger", mergerArgs);
        Path resources = workDir.resolve("resources.ap_");
        Path rTxt = workDir.resolve("R.txt");
        List<String> linkArgs = new ArrayList<>(List.of("-I", settings.androidJar().toString(),
                "--manifest", manifest.toString(), "--auto-add-overlay", "--debug-mode", "--non-final-ids",
                "--output-text-symbols", rTxt.toString(), "-o", resources.toString()));
        for (AarArchive aar : testOnlyAars) {
            if (aar.hasResources()) {
                linkArgs.addAll(List.of("-R", aar.compiledResources(aapt2).toString()));
            }
        }
        // Resources and assets of the tests (src/androidTest/res and assets), as the Android Gradle plugin does
        boolean hasTestRes = AndroidLibraryBuild.hasFiles(testResDir());
        if (hasTestRes) {
            Path compiledTestRes = workDir.resolve("compiled-test-res.zip");
            aapt2.compileDir(testResDir(), compiledTestRes);
            linkArgs.addAll(List.of("-R", compiledTestRes.toString()));
        }
        if (Files.isDirectory(testAssetsDir())) {
            linkArgs.addAll(List.of("-A", testAssetsDir().toString()));
        }
        aapt2.link(linkArgs);

        // R classes of the test AARs, as class files, then the tests
        Path rClassDir = workDir.resolve("r-classes");
        JkPathTree.of(rClassDir).createIfNotExists().deleteContent();
        Map<String, String> values = Files.isRegularFile(rTxt) ? RClassWriter.readValues(rTxt) : Map.of();
        // The R class of the tests, for their own resources
        if (hasTestRes) {
            RClassWriter testWriter = new RClassWriter();
            testWriter.addSymbols(rTxt);
            testWriter.writeClasses(rClassDir, testApplicationId());
        }
        for (AarArchive aar : testOnlyAars) {
            String packageName = aar.packageName();
            if (packageName != null && Files.isRegularFile(aar.rTxt())) {
                RClassWriter writer = RClassWriter.withValuesOf(values);
                writer.addSymbols(aar.rTxt());
                if (!writer.isEmpty()) {
                    writer.writeClasses(rClassDir, packageName);
                }
            }
        }
        Path classDir = workDir.resolve("classes");
        List<Path> classpath = new ArrayList<>();
        classpath.add(rClassDir);
        classpath.add(project.compilation.layout.resolveClassDir());
        classpath.addAll(project.compilation.resolveDependenciesAsFiles());
        classpath.addAll(testFiles);
        JkJavaVersion javaVersion = project.getJvmTargetVersion() == null ? JkJavaVersion.V17
                : project.getJvmTargetVersion();
        if (kotlinTests) {
            boolean compiled = kotlinCompiler.get().compile(JkKotlinJvmCompileSpec.of()
                    .setSources(sources())
                    .setClasspath(classpath)
                    .setOutputDir(classDir)
                    .setTargetVersion(javaVersion)
                    // The tests see the internal declarations of the app
                    .addOptions("-Xfriend-paths=" + project.compilation.layout.resolveClassDir().toAbsolutePath()));
            if (!compiled) {
                throw new IllegalStateException("Compilation of the instrumented tests failed.");
            }
            classpath.add(0, classDir);
        }
        if (javaTests) {
            JkJavaCompileSpec spec = JkJavaCompileSpec.of()
                    .setSources(sources().andMatcher(JkPathMatcher.of("**/*.java")))
                    .setClasspath(classpath)
                    .setOutputDir(classDir);
            JkJavaCompilerToolChain.Status status = project.compilerToolChain.compile(javaVersion, spec);
            if (status == JkJavaCompilerToolChain.Status.FAILED) {
                throw new IllegalStateException("Compilation of the instrumented tests failed.");
            }
        }

        // Dex and package, with the R classes of the test AARs
        JkPathTree.of(rClassDir).copyTo(classDir, StandardCopyOption.REPLACE_EXISTING);
        Path classesJar = workDir.resolve("classes.jar");
        try (java.util.zip.ZipOutputStream zip = Zips.open(classesJar, true)) {
            for (Path file : Zips.sortedFiles(classDir)) {
                Zips.putFile(zip, Zips.relativePath(classDir, file), file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Path> jars = testOnlyFiles.stream().filter(file -> file.toString().endsWith(".jar")).toList();
        List<Path> dexFiles = settings.dexer().dex(classesJar, jars, true, workDir);
        Path unsigned = workDir.resolve("unsigned.apk");
        try (ApkZipWriter zip = new ApkZipWriter(unsigned, true)) {
            try (ZipFile zipFile = new ZipFile(resources.toFile())) {
                for (ZipEntry entry : zipFile.stream().filter(e -> !e.isDirectory()).toList()) {
                    try (InputStream in = zipFile.getInputStream(entry)) {
                        zip.put(entry.getName(), in.readAllBytes(), entry.getMethod() != ZipEntry.STORED);
                    }
                }
            }
            for (int i = 0; i < dexFiles.size(); i++) {
                zip.put(AndroidAppBuild.dexName(i), Files.readAllBytes(dexFiles.get(i)), true);
            }
            for (Path jar : jars) {
                try (ZipFile zipFile = new ZipFile(jar.toFile())) {
                    for (ZipEntry entry : AndroidAppBuild.javaResources(zipFile,
                            AndroidAppBuild.javaResourceFilter(settings.packagingExcludes()))) {
                        try (InputStream in = zipFile.getInputStream(entry)) {
                            zip.put(entry.getName(), in.readAllBytes(), true);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Signing.SigningConfig signingConfig = settings.signingConfig();
        if (signingConfig == null) {
            throw new IllegalStateException("The app of the " + settings.buildTypeName() + " build type is not "
                    + "signed: instrumented tests need it signed with the key of the test APK. Run them on a debug "
                    + "build, or set a keystore.");
        }
        settings.signing().signApk(unsigned, testApk(), signingConfig, settings.minSdk());
        JkLog.info("Test APK created at %s", testApk());
        return testApk();
    }

    private void writeTestManifest(Path target) {
        String manifest = """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="%s">
                    <application />
                    <instrumentation
                        android:name="%s"
                        android:targetPackage="%s"
                        android:label="Tests of %s" />
                </manifest>
                """.formatted(testApplicationId(), RUNNER, settings.applicationId(), settings.applicationId());
        try {
            Files.writeString(target, manifest);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Path> normalized(List<Path> paths) {
        return paths.stream().map(path -> path.toAbsolutePath().normalize()).toList();
    }

    // ----------------------------------- Results -----------------------------------------------

    enum Status { PASSED, FAILED, IGNORED, SKIPPED }

    record TestResult(String className, String method, Status status, String stack) {

        String name() {
            return className + "." + method;
        }
    }

    record Results(List<TestResult> tests, boolean completed, String message) {

        long count(Status status) {
            return tests.stream().filter(test -> test.status == status).count();
        }

        boolean success() {
            return completed && count(Status.FAILED) == 0;
        }
    }

    /**
     * Parses the raw output of 'am instrument -r'.
     */
    static Results parse(String output) {
        List<TestResult> tests = new ArrayList<>();
        Map<String, String> status = new LinkedHashMap<>();
        Map<String, String> result = new LinkedHashMap<>();
        String lastKey = null;
        Map<String, String> lastMap = status;
        boolean completed = false;
        for (String line : output.split("\\R", -1)) {
            if (line.startsWith("INSTRUMENTATION_STATUS: ")) {
                lastMap = status;
                lastKey = put(status, line.substring("INSTRUMENTATION_STATUS: ".length()));
            } else if (line.startsWith("INSTRUMENTATION_STATUS_CODE: ")) {
                int code = parseCode(line.substring("INSTRUMENTATION_STATUS_CODE: ".length()));
                Status testStatus = switch (code) {
                    case 0 -> Status.PASSED;
                    case -1, -2 -> Status.FAILED;
                    case -3 -> Status.IGNORED;
                    case -4 -> Status.SKIPPED;
                    default -> null;  // 1: test started, 2: in progress
                };
                if (testStatus != null && status.containsKey("class") && status.containsKey("test")) {
                    tests.add(new TestResult(status.get("class"), status.get("test"), testStatus,
                            status.getOrDefault("stack", "")));
                }
                status = new LinkedHashMap<>();
                lastKey = null;
            } else if (line.startsWith("INSTRUMENTATION_RESULT: ")) {
                lastMap = result;
                lastKey = put(result, line.substring("INSTRUMENTATION_RESULT: ".length()));
            } else if (line.startsWith("INSTRUMENTATION_CODE: ")) {
                completed = parseCode(line.substring("INSTRUMENTATION_CODE: ".length())) == -1
                        && !result.containsKey("shortMsg");
                lastKey = null;
            } else if (lastKey != null) {
                lastMap.put(lastKey, lastMap.get(lastKey) + "\n" + line);
            }
        }
        String message = result.containsKey("shortMsg") ? result.get("shortMsg")
                + (result.containsKey("longMsg") ? ": " + result.get("longMsg") : "")
                : result.getOrDefault("stream", "").trim();
        return new Results(tests, completed, message);
    }

    private static String put(Map<String, String> map, String keyValue) {
        int equal = keyValue.indexOf('=');
        String key = equal < 0 ? keyValue : keyValue.substring(0, equal);
        map.put(key, equal < 0 ? "" : keyValue.substring(equal + 1));
        return key;
    }

    private static int parseCode(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return Integer.MIN_VALUE;
        }
    }

    /**
     * Formats the results as plain text: one line per test, the first lines of the failures, and a summary.
     */
    static String format(Results results) {
        StringBuilder sb = new StringBuilder();
        for (TestResult test : results.tests()) {
            sb.append(test.status()).append(' ').append(test.name()).append('\n');
            if (test.status() == Status.FAILED && !test.stack().isBlank()) {
                test.stack().lines().limit(12).forEach(line -> sb.append("    ").append(line).append('\n'));
            }
        }
        sb.append("Instrumented tests: ").append(results.tests().size()).append(" run, ")
                .append(results.count(Status.FAILED)).append(" failed, ")
                .append(results.count(Status.IGNORED) + results.count(Status.SKIPPED)).append(" skipped");
        if (!results.completed()) {
            sb.append(". The run did not complete");
            if (!results.message().isBlank()) {
                sb.append(": ").append(results.message().lines().findFirst().orElse(""));
            }
        }
        sb.append('\n');
        return sb.toString();
    }

}
