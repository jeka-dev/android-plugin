package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Runs Kotlin Symbol Processing (KSP2) before compilation, as Room or Moshi processors, with the command line tool
 * of KSP.
 */
final class Ksp {

    static final String DEFAULT_VERSION = "2.3.15";

    static final String GENERATOR_NAME = "android-ksp";

    private static final String GROUP = "com.google.devtools.ksp:";

    private final JkProject project;

    private final Tools tools;

    private final String version;

    Ksp(JkProject project, Tools tools, String version) {
        this.project = project;
        this.tools = tools;
        this.version = version;
    }

    /**
     * Runs the specified processors on the Kotlin and Java sources, writing the generated sources in outputDir.
     *
     * @param options Processor options, as 'room.schemaLocation=schemas'.
     */
    void run(List<String> processors, List<String> options, Path outputDir) {
        outputDir = outputDir.toAbsolutePath();
        JkPathTree.of(outputDir).createIfNotExist().deleteContent();
        Path workDir = project.getOutputDir().resolve("android/ksp").toAbsolutePath();
        JkUtilsPath.createDirectories(workDir);
        List<Path> sourceRoots = new ArrayList<>();
        for (String dir : List.of("src/main/kotlin", "src/main/java")) {
            Path root = project.getBaseDir().resolve(dir).toAbsolutePath();
            if (Files.isDirectory(root)) {
                sourceRoots.add(root);
            }
        }
        // The other generated sources, as the R classes
        project.compilation.getGeneratedSourceDirs().stream()
                .filter(dir -> !dir.getFileName().toString().equals(GENERATOR_NAME))
                .filter(Files::isDirectory)
                .map(Path::toAbsolutePath)
                .forEach(sourceRoots::add);
        List<Path> processorPath = new ArrayList<>();
        processors.forEach(processor -> processorPath.addAll(tools.classpath(processor)));
        String jvmTarget = project.getJvmTargetVersion() == null ? "17" : project.getJvmTargetVersion().toString();
        List<String> args = new ArrayList<>(List.of(
                "-jvm-target=" + jvmTarget,
                "-module-name=" + project.getBaseDir().getFileName(),
                "-source-roots=" + join(sourceRoots),
                "-project-base-dir=" + project.getBaseDir().toAbsolutePath(),
                "-output-base-dir=" + workDir,
                "-caches-dir=" + workDir.resolve("caches"),
                "-class-output-dir=" + workDir.resolve("classes"),
                "-kotlin-output-dir=" + outputDir,
                "-java-output-dir=" + outputDir,
                "-resource-output-dir=" + workDir.resolve("resources"),
                "-language-version=2.2",
                "-api-version=2.2",
                "-libraries=" + join(project.compilation.resolveDependenciesAsFiles())));
        if (!options.isEmpty()) {
            args.add("-processor-options=" + String.join(":", options));
        }
        args.add(join(processorPath));
        JkLog.verbose("KSP %s", String.join(" ", args));
        tools.runJava(List.of(GROUP + "symbol-processing-aa-embeddable:" + version,
                        GROUP + "symbol-processing-api:" + version,
                        GROUP + "symbol-processing-common-deps:" + version),
                "com.google.devtools.ksp.cmdline.KSPJvmMain", args);
        long count = JkPathTree.of(outputDir).andMatching("**/*.kt", "**/*.java").count(Integer.MAX_VALUE, false);
        JkLog.info("KSP generated %s source files with %s.", count, processors);
    }

    private static String join(List<Path> paths) {
        return paths.stream().map(path -> path.toAbsolutePath().toString())
                .collect(Collectors.joining(File.pathSeparator));
    }

}
