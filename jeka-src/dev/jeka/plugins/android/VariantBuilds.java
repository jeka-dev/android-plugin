package dev.jeka.plugins.android;

import dev.jeka.core.api.java.JkJavaProcess;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.system.JkOs;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Builds several variants, each in its JVM and in its output directory: a JeKa run configures the project for one
 * variant.
 */
final class VariantBuilds {

    /**
     * A build to run.
     *
     * @param name The variant, as 'freeDebug'.
     * @param outputDir Its output directory, relative to the base directory.
     * @param args The arguments of JeKa.
     */
    record Build(String name, String outputDir, List<String> args) {
    }

    private record Result(int exitCode, String output) {
    }

    // System properties of the JVM and of JeKa, not given by the user
    private static final List<String> OWN_PROPERTIES = List.of("java.", "javax.", "sun.", "jdk.", "os.", "user.",
            "file.", "path.", "line.", "native.", "stdin.", "stdout.", "stderr.", "awt.", "apple.", "http.nonProxyHosts",
            "ftp.nonProxyHosts", "socksNonProxyHosts", "picocli.", "maven.classifier.", "jeka.platform.",
            "jeka.current.basedir");

    private VariantBuilds() {
    }

    /**
     * Runs the specified builds, at most <code>parallel</code> at the same time, and prints the output of each one once
     * it is done. All of them run, even if one fails.
     *
     * @throws IllegalStateException if some failed.
     */
    static void run(Path baseDir, List<Build> builds, int parallel) {
        List<String> failed = new ArrayList<>();
        ExecutorService executor = Executors.newFixedThreadPool(Math.max(1, parallel));
        try {
            List<Future<Result>> futures = new ArrayList<>();
            for (Build build : builds) {
                Callable<Result> task = () -> run(baseDir, build);
                futures.add(executor.submit(task));
            }
            for (int i = 0; i < builds.size(); i++) {
                Result result = futures.get(i).get();
                System.out.println("--- " + builds.get(i).name());
                System.out.println(result.output().stripTrailing());
                if (result.exitCode() != 0) {
                    failed.add(builds.get(i).name());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Cannot run a build: " + e.getCause().getMessage(), e.getCause());
        } finally {
            executor.shutdownNow();
        }
        if (!failed.isEmpty()) {
            throw new IllegalStateException("The build of " + String.join(", ", failed) + " failed: see above.");
        }
    }

    private static Result run(Path baseDir, Build build) throws IOException, InterruptedException {
        Path log = baseDir.resolve(build.outputDir()).resolve("build.log");
        AndroidFiles.createDirectories(log.getParent());
        List<String> command = new ArrayList<>();
        command.add(JkJavaProcess.CURRENT_JAVA_EXEC_DIR.resolve(JkOs.isWindows() ? "java.exe" : "java").toString());
        command.addAll(ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(arg -> !arg.startsWith("-agentlib") && !arg.startsWith("-Djeka.current.basedir=")).toList());
        command.addAll(List.of("-Djeka.current.basedir=" + baseDir, "-cp", absoluteClasspath(),
                "dev.jeka.core.tool.Main"));
        command.addAll(build.args());
        JkLog.verbose("Build of %s: %s", build.name(), build.args());
        Process process = new ProcessBuilder(command)
                .directory(baseDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        Thread killer = new Thread(process::destroy);
        Runtime.getRuntime().addShutdownHook(killer);
        try {
            int exitCode = process.waitFor();
            return new Result(exitCode, new String(Files.readAllBytes(log), StandardCharsets.UTF_8));
        } finally {
            process.destroy();
            try {
                Runtime.getRuntime().removeShutdownHook(killer);
            } catch (IllegalStateException e) {
                // The JVM is stopping
            }
        }
    }

    // The one of this JVM, whose relative paths are relative to its own working directory
    private static String absoluteClasspath() {
        List<String> result = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
            if (!entry.isEmpty()) {
                result.add(Path.of(entry).toAbsolutePath().toString());
            }
        }
        return String.join(java.io.File.pathSeparator, result);
    }

    /**
     * The '-D' options given by the user to this run, for the builds to get them too.
     */
    static List<String> userOptions(Map<?, ?> systemProperties) {
        Map<String, String> result = new TreeMap<>();
        systemProperties.forEach((key, value) -> {
            String name = key.toString();
            if (OWN_PROPERTIES.stream().noneMatch(name::startsWith)) {
                result.put(name, value.toString());
            }
        });
        return result.entrySet().stream().map(e -> "-D" + e.getKey() + "=" + e.getValue()).toList();
    }

}
