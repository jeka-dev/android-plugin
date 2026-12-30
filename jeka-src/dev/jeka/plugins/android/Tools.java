package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkDependencySet;
import dev.jeka.core.api.depmanagement.JkRepoSet;
import dev.jeka.core.api.depmanagement.resolution.JkDependencyResolver;
import dev.jeka.core.api.java.JkJavaProcess;
import dev.jeka.core.api.system.JkAbstractProcess;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.system.JkProcResult;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * The Android build tools published on Google's Maven repository, resolved by JeKa and run either in a separate
 * JVM or in an isolated class loader.
 */
final class Tools {

    static final String R8 = "com.android.tools:r8";

    static final String MANIFEST_MERGER = "com.android.tools.build:manifest-merger";

    static final String APKSIG = "com.android.tools.build:apksig";

    static final String BUNDLETOOL = "com.android.tools.build:bundletool";

    private static final String KOTLIN_STDLIB = "org.jetbrains.kotlin:kotlin-stdlib:2.2.21";

    private static final Map<String, List<Path>> CLASSPATHS = new ConcurrentHashMap<>();

    private static final Map<String, ClassLoader> CLASS_LOADERS = new ConcurrentHashMap<>();

    private final JkRepoSet repos;

    Tools(JkRepoSet repos) {
        this.repos = repos;
    }

    /**
     * Returns the jars of the specified module and of its dependencies, downloading them if needed.
     */
    List<Path> classpath(String coordinate) {
        return CLASSPATHS.computeIfAbsent(coordinate, key -> {
            JkDependencySet deps = JkDependencySet.of().and(key);
            // bundletool uses the Kotlin standard library (to install APKs), missing from its POM
            if (key.startsWith(BUNDLETOOL + ":")) {
                deps = deps.and(KOTLIN_STDLIB);
            }
            return JkDependencyResolver.of(repos).resolveFiles(deps);
        });
    }

    /**
     * Returns a class loader on the specified tool, isolated from JeKa and the build classes.
     */
    ClassLoader classLoader(String coordinate) {
        return CLASS_LOADERS.computeIfAbsent(coordinate, key -> {
            URL[] urls = classpath(key).stream().map(Tools::toUrl).toArray(URL[]::new);
            return new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
        });
    }

    /**
     * Runs the main class of the specified tools, sharing a JVM, failing with its output if it fails.
     */
    String runJava(List<String> coordinates, String mainClass, List<String> args) {
        List<Path> classpath = new ArrayList<>();
        coordinates.forEach(coordinate -> classpath.addAll(classpath(coordinate)));
        JkJavaProcess process = JkJavaProcess.ofJava(mainClass)
                .setClasspath(classpath.stream().distinct().toList())
                .addParams(args);
        return run(process, simpleName(mainClass));
    }

    /**
     * Runs the main class of the specified tool in a new JVM, failing with its output if it fails.
     */
    String runJava(String coordinate, String mainClass, List<String> args) {
        JkJavaProcess process = JkJavaProcess.ofJava(mainClass)
                .setClasspath(classpath(coordinate))
                .addParams(args);
        return run(process, simpleName(mainClass) + " " + (args.isEmpty() ? "" : args.get(0)));
    }

    /**
     * Runs the specified process with its output collected, returns its output, and fails with it if the process
     * fails.
     */
    static String run(JkAbstractProcess<?> process, String description) {
        process.setFailOnError(false)
                .setLogCommand(JkLog.isVerbose())
                .setLogWithJekaDecorator(false)
                .setCollectStdout(true)
                .setCollectStderr(true);
        JkProcResult result = process.exec();
        String stdout = new String(result.getStdout()).trim();
        String stderr = new String(result.getStderr()).trim();
        String output = join(stdout, stderr);
        if (result.getExitCode() != 0) {
            throw new IllegalStateException(description.trim() + " failed (exit code " + result.getExitCode()
                    + "):\n" + output);
        }
        if (!output.isEmpty()) {
            JkLog.verbose(output);
        }
        return stdout;
    }

    static String join(String first, String second) {
        if (first.isEmpty()) {
            return second;
        }
        return second.isEmpty() ? first : first + "\n" + second;
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    private static URL toUrl(Path path) {
        try {
            return path.toUri().toURL();
        } catch (MalformedURLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs an action on each item, on as many threads as processors. All of them run, then the first failure is thrown.
     */
    static <T> void inParallel(Collection<T> items, Consumer<T> action) {
        if (items.size() < 2) {
            items.forEach(action);
            return;
        }
        ExecutorService executor = Executors.newFixedThreadPool(
                Math.min(items.size(), Runtime.getRuntime().availableProcessors()));
        try {
            List<Future<?>> futures = new ArrayList<>();
            items.forEach(item -> futures.add(executor.submit(() -> action.accept(item))));
            RuntimeException failure = null;
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    if (failure == null) {
                        failure = e.getCause() instanceof RuntimeException cause ? cause
                                : new IllegalStateException(e.getCause());
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            executor.shutdown();
        }
    }

}
