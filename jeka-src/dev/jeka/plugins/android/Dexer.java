package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Converts Java bytecode to dex with D8, run in-process in an isolated class loader.
 * <p>
 * Each dependency jar is dexed once and cached in the JeKa cache: a build only dexes the classes of the project,
 * then merges them with the cached dex files of its dependencies.
 */
final class Dexer {

    static final String DEFAULT_VERSION = "9.5.36";

    private static final int NATIVE_MULTIDEX_API = 21;

    private final Tools tools;

    private final String version;

    private final Path androidJar;

    private final int minSdk;

    Dexer(Tools tools, String version, Path androidJar, int minSdk) {
        this.tools = tools;
        this.version = version;
        this.androidJar = androidJar;
        this.minSdk = minSdk;
    }

    String version() {
        return version;
    }

    static Path cacheDir() {
        return JkLocator.getCacheDir().resolve("android").resolve("dex");
    }

    /**
     * Dexes the project classes and the dependency jars, and returns the dex files to put in the APK, in order:
     * the first one becomes <i>classes.dex</i>, the next ones <i>classes2.dex</i>, <i>classes3.dex</i>...
     * <p>
     * From API 21, Android loads several dex files natively: the dependencies are merged once and cached, and a
     * build only dexes the project classes. Below, everything is merged at each build.
     */
    List<Path> dex(Path classesJar, List<Path> jars, boolean debug, Path workDir) {
        List<Path> dependencyJars = jars.stream().map(path -> path.toAbsolutePath().normalize()).distinct().toList();
        List<Path> dependencyDexes = new ArrayList<>();
        int dexed = 0;
        for (Path jar : dependencyJars) {
            Path cached = cachedDexDir(jar, debug);
            if (!Files.isDirectory(cached)) {
                dexDependency(jar, dependencyJars, debug, cached);
                dexed++;
            }
            dexFiles(cached).stream().filter(path -> !dependencyDexes.contains(path)).forEach(dependencyDexes::add);
        }
        JkLog.verbose("%s dependency jars dexed, %s taken from the cache.", dexed, dependencyJars.size() - dexed);
        Path outputDir = workDir.resolve("dex");
        recreate(outputDir);
        List<String> args = new ArrayList<>(commonArgs(debug));
        args.addAll(classpathArgs(dependencyJars, null));
        args.addAll(List.of("--output", outputDir.toString(), classesJar.toString()));
        if (minSdk < NATIVE_MULTIDEX_API) {
            dependencyDexes.forEach(path -> args.add(path.toString()));
            run(args);
            return dexFiles(outputDir);
        }
        run(args);
        List<Path> result = new ArrayList<>(dexFiles(outputDir));
        if (!dependencyDexes.isEmpty()) {
            result.addAll(dexFiles(mergedDependencies(dependencyDexes, debug)));
        }
        return result;
    }

    // The dex files of the dependencies merged into as few files as possible, cached
    private Path mergedDependencies(List<Path> dependencyDexes, boolean debug) {
        String key = AndroidLibraryBuild.sha256(dependencyDexes.stream().map(Path::toString)
                .reduce("", (a, b) -> a + "\n" + b)).substring(0, 16);
        Path target = cacheDir().resolve(version).resolve("merged-" + key + "-api" + minSdk + (debug ? "-debug" : ""));
        if (Files.isDirectory(target)) {
            return target;
        }
        JkUtilsPath.createDirectories(target.getParent());
        try {
            Path temp = Files.createTempDirectory(target.getParent(), target.getFileName() + "-");
            List<String> args = new ArrayList<>(commonArgs(debug));
            args.addAll(List.of("--output", temp.toString()));
            dependencyDexes.forEach(path -> args.add(path.toString()));
            run(args);
            moveAtomically(temp, target);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return target;
    }

    private static void moveAtomically(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Created concurrently by another process
            JkUtilsPath.deleteQuietly(temp, false);
            if (!Files.isDirectory(target)) {
                throw e;
            }
        }
    }

    private void dexDependency(Path jar, List<Path> classpath, boolean debug, Path target) {
        Path parent = target.getParent();
        JkUtilsPath.createDirectories(parent);
        try {
            Path temp = Files.createTempDirectory(parent, target.getFileName() + "-");
            List<String> args = new ArrayList<>(commonArgs(debug));
            args.add("--intermediate");
            args.addAll(classpathArgs(classpath, jar));
            args.addAll(List.of("--output", temp.toString(), jar.toString()));
            run(args);
            moveAtomically(temp, target);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<String> commonArgs(boolean debug) {
        return List.of(debug ? "--debug" : "--release", "--min-api", Integer.toString(minSdk),
                "--lib", androidJar.toString());
    }

    // The other jars are needed to desugar the classes of a jar
    private static List<String> classpathArgs(List<Path> jars, Path excluded) {
        List<String> result = new ArrayList<>();
        for (Path jar : jars) {
            if (!jar.equals(excluded)) {
                result.add("--classpath");
                result.add(jar.toString());
            }
        }
        return result;
    }

    private Path cachedDexDir(Path jar, boolean debug) {
        String name = jar.getFileName().toString().replaceFirst("\\.jar$", "");
        // The jars of an AAR are named after it
        Path parent = jar.getParent();
        if (parent != null && Files.exists(parent.resolve(".jeka-aar"))) {
            name = parent.getFileName() + "-" + name;
        } else if (parent != null && parent.getParent() != null && Files.exists(parent.getParent().resolve(".jeka-aar"))) {
            name = parent.getParent().getFileName() + "-" + name;
        }
        String sha1 = JkPathFile.of(jar).getChecksum("SHA-1").substring(0, 12);
        return cacheDir().resolve(version).resolve(name + "-" + sha1 + "-api" + minSdk + (debug ? "-debug" : ""));
    }

    private static List<Path> dexFiles(Path dir) {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(path -> path.toString().endsWith(".dex"))
                    .sorted(Comparator.comparing(Path::getParent).thenComparingInt(Dexer::dexIndex))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // D8.main() exits the JVM on error: D8.run(D8Command) throws instead. Its diagnostics go to the JeKa log.
    private void run(List<String> args) {
        JkLog.verbose("d8 %s", String.join(" ", args));
        ClassLoader classLoader = tools.classLoader(Tools.R8 + ":" + version);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(classLoader);
        List<String> errors = new ArrayList<>();
        try {
            Class<?> originClass = classLoader.loadClass("com.android.tools.r8.origin.Origin");
            Class<?> handlerClass = classLoader.loadClass("com.android.tools.r8.DiagnosticsHandler");
            Class<?> commandClass = classLoader.loadClass("com.android.tools.r8.D8Command");
            Object origin = originClass.getMethod("root").invoke(null);
            Object handler = diagnosticsHandler(handlerClass, errors);
            Object builder = commandClass.getMethod("parse", String[].class, originClass, handlerClass)
                    .invoke(null, args.toArray(new String[0]), origin, handler);
            Object command = builder.getClass().getMethod("build").invoke(builder);
            classLoader.loadClass("com.android.tools.r8.D8").getMethod("run", commandClass).invoke(null, command);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            String details = errors.isEmpty() ? String.valueOf(cause.getMessage()) : String.join("\n", errors);
            throw new IllegalStateException("d8 failed:\n" + details, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot run d8 " + version, e);
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static Object diagnosticsHandler(Class<?> handlerClass, List<String> errors) {
        InvocationHandler invocationHandler = (proxy, method, methodArgs) -> {
            String name = method.getName();
            if ((name.equals("error") || name.equals("warning") || name.equals("info"))
                    && methodArgs != null && methodArgs.length == 1) {
                String message = describe(methodArgs[0]);
                if (name.equals("error")) {
                    errors.add(message);
                } else {
                    JkLog.verbose("d8 %s: %s", name, message);
                }
                return null;
            }
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, methodArgs);
            }
            return switch (name) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == methodArgs[0];
                case "toString" -> "JeKa d8 diagnostics handler";
                default -> null;
            };
        };
        return Proxy.newProxyInstance(handlerClass.getClassLoader(), new Class<?>[] {handlerClass},
                invocationHandler);
    }

    // Message of a com.android.tools.r8.Diagnostic, with its origin
    private static String describe(Object diagnostic) {
        try {
            String message = (String) diagnostic.getClass().getMethod("getDiagnosticMessage").invoke(diagnostic);
            Object origin = diagnostic.getClass().getMethod("getOrigin").invoke(diagnostic);
            String originText = origin == null ? "" : origin.toString();
            return originText.isEmpty() || originText.equals("<unknown>") ? message : originText + ": " + message;
        } catch (ReflectiveOperationException e) {
            return diagnostic.toString();
        }
    }

    static int dexIndex(Path dex) {
        String digits = dex.getFileName().toString().replaceAll("\\D", "");
        return digits.isEmpty() ? 1 : Integer.parseInt(digits);
    }

    private static void recreate(Path dir) {
        if (Files.exists(dir)) {
            JkUtilsPath.deleteQuietly(dir, false);
        }
        JkUtilsPath.createDirectories(dir);
    }

}
