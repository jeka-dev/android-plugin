package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.system.JkLog;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Converts Java bytecode to dex with D8, run in-process in an isolated class loader.
 * <p>
 * Each dependency jar is dexed once and cached in the JeKa cache: a build only dexes the classes of the project,
 * then merges them with the cached dex files of its dependencies.
 */
final class Dexer {

    static final String DEFAULT_VERSION = "9.5.36";

    private static final int NATIVE_MULTIDEX_API = 21;

    private static final int NATIVE_DEFAULT_METHODS_API = 24;

    private static final int CLASSES_PER_GROUP = 50;

    private static final int MAX_GROUPS = 64;

    private final Tools tools;

    private final String version;

    private final Path androidJar;

    private final int minSdk;

    // null without core library desugaring
    private final Desugaring desugaring;

    Dexer(Tools tools, String version, Path androidJar, int minSdk, Desugaring desugaring) {
        this.tools = tools;
        this.version = version;
        this.androidJar = androidJar;
        this.minSdk = minSdk;
        this.desugaring = desugaring;
    }

    String version() {
        return version;
    }

    private String desugaringSuffix() {
        return desugaring == null ? "" : "-desugar" + desugaring.version();
    }

    static Path cacheDir() {
        return JkLocator.getCacheDir().resolve("android").resolve("dex");
    }

    /**
     * Dexes the project classes and the dependency jars, and returns the dex files to put in the APK, in order:
     * the first one becomes <i>classes.dex</i>, the next ones <i>classes2.dex</i>, <i>classes3.dex</i>...
     * <p>
     * From API 21, Android loads several dex files natively: the dependencies are merged once and cached, and a
     * build only dexes the project classes. Below, everything is merged at each build. From API 24, a debug build only
     * dexes the project classes that changed, with those of the same group.
     */
    List<Path> dex(Path classesJar, List<Path> jars, boolean debug, Path workDir) {
        return dex(classesJar, jars, debug, workDir, null);
    }

    /**
     * @param mainDexRules Rules of the classes to put in classes.dex below API 21, or null.
     */
    List<Path> dex(Path classesJar, List<Path> jars, boolean debug, Path workDir, List<Path> mainDexRules) {
        List<Path> dependencyJars = jars.stream().map(path -> path.toAbsolutePath().normalize()).distinct().toList();
        List<Path> dependencyDexes = new ArrayList<>();
        List<Path> globals = new ArrayList<>();
        Map<Path, Path> missing = new LinkedHashMap<>();  // the jar to dex, by cache directory
        for (Path jar : dependencyJars) {
            Path cached = cachedDexDir(jar, debug);
            if (!Files.isDirectory(cached)) {
                missing.putIfAbsent(cached, jar);
            }
        }
        // The largest first: one of them, started last, would run alone at the end
        List<Path> toDex = missing.keySet().stream()
                .sorted(Comparator.comparingLong((Path cached) -> missing.get(cached).toFile().length()).reversed())
                .toList();
        Tools.inParallel(toDex, cached -> dexDependency(missing.get(cached), dependencyJars, debug, cached));
        for (Path jar : dependencyJars) {
            Path cached = cachedDexDir(jar, debug);
            dexFiles(cached).stream().filter(path -> !dependencyDexes.contains(path)).forEach(dependencyDexes::add);
            if (Files.isRegularFile(cached.resolve(GLOBALS_FILE))) {
                globals.add(cached.resolve(GLOBALS_FILE));
            }
        }
        JkLog.verbose("%s dependency jars dexed, %s taken from the cache.", missing.size(),
                dependencyJars.size() - missing.size());
        if (debug && dexesClassesAlone()) {
            List<Path> result = new ArrayList<>(dexByGroup(classesJar, workDir.resolve("dex-groups")));
            if (!dependencyDexes.isEmpty()) {
                result.addAll(dexFiles(mergedDependencies(dependencyDexes, globals, true)));
            }
            return result;
        }
        Path outputDir = workDir.resolve("dex");
        recreate(outputDir);
        List<String> args = new ArrayList<>(commonArgs(debug));
        args.addAll(classpathArgs(dependencyJars, null));
        args.addAll(List.of("--output", outputDir.toString(), classesJar.toString()));
        if (minSdk < NATIVE_MULTIDEX_API) {
            if (mainDexRules != null) {
                mainDexRules.forEach(rules -> args.addAll(List.of("--main-dex-rules", rules.toString())));
            }
            dependencyDexes.forEach(path -> args.add(path.toString()));
            globals.forEach(path -> args.addAll(List.of("--globals", path.toString())));
            run(args);
            List<Path> result = new ArrayList<>(dexFiles(outputDir));
            result.addAll(desugaredLibrary(debug));
            return result;
        }
        run(args);
        List<Path> result = new ArrayList<>(dexFiles(outputDir));
        if (!dependencyDexes.isEmpty()) {
            result.addAll(dexFiles(mergedDependencies(dependencyDexes, globals, debug)));
        }
        result.addAll(desugaredLibrary(debug));
        return result;
    }

    /**
     * Whether the dex code of a class depends on this class and those nested in it only. Before API 24, D8 copies the
     * default methods of the interfaces in the classes implementing them, and the desugared library does it for its own.
     */
    private boolean dexesClassesAlone() {
        return minSdk >= NATIVE_DEFAULT_METHODS_API && desugaring == null;
    }

    // Dexes the classes by groups, so that a change dexes again the groups of the classes that changed only. The other
    // dex files are those of the last build.
    private List<Path> dexByGroup(Path classesJar, Path cacheDir) {
        AndroidFiles.createDirectories(cacheDir);
        List<Map<String, byte[]>> groups = groups(readClasses(classesJar));
        Map<Path, Map<String, byte[]>> byTarget = new LinkedHashMap<>();
        groups.forEach(group -> byTarget.put(cacheDir.resolve(groupKey(group)), group));
        List<Path> missing = byTarget.keySet().stream().filter(target -> !Files.isDirectory(target)).toList();
        Tools.inParallel(missing, target -> dexGroup(byTarget.get(target), target));
        JkLog.verbose("%s groups of classes dexed, out of %s.", missing.size(), groups.size());
        try (Stream<Path> files = Files.list(cacheDir)) {
            files.filter(path -> !byTarget.containsKey(path)).toList()
                    .forEach(path -> AndroidFiles.deleteQuietly(path, false));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return byTarget.keySet().stream().flatMap(target -> dexFiles(target).stream()).toList();
    }

    private void dexGroup(Map<String, byte[]> classes, Path target) {
        try {
            Path temp = Files.createTempDirectory(target.getParent(), "temp-");
            Path jar = temp.resolve("classes.jar");
            try (ZipOutputStream zip = Zips.open(jar, false)) {
                for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
                    Zips.putBytes(zip, entry.getKey(), entry.getValue(), false);
                }
            }
            List<String> args = new ArrayList<>(commonArgs(true));
            args.addAll(List.of("--output", temp.toString(), jar.toString()));
            run(args);
            Files.delete(jar);
            moveAtomically(temp, target);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Splits classes in groups. A class is always in the same one, with its nested classes, whatever the others are, as long
     * as the size of the project stays of the same order.
     */
    static List<Map<String, byte[]>> groups(Map<String, byte[]> classes) {
        int count = 1;
        while (count < MAX_GROUPS && classes.size() > count * CLASSES_PER_GROUP) {
            count *= 4;
        }
        Map<Integer, Map<String, byte[]>> result = new TreeMap<>();
        for (Map.Entry<String, byte[]> entry : new TreeMap<>(classes).entrySet()) {
            // The hash codes of names that look alike are close: multiplying spreads them
            int hash = outermostClass(entry.getKey()).hashCode() * 0x9E3779B9;
            int group = (hash ^ hash >>> 16) & count - 1;
            result.computeIfAbsent(group, key -> new LinkedHashMap<>()).put(entry.getKey(), entry.getValue());
        }
        return new ArrayList<>(result.values());
    }

    // 'com/example/Outer$Inner$1.class' -> 'com/example/Outer'. The name of a class may start with '$'.
    private static String outermostClass(String path) {
        String name = path.replaceFirst("\\.class$", "");
        int dollar = name.indexOf('$', name.lastIndexOf('/') + 2);
        return dollar < 0 ? name : name.substring(0, dollar);
    }

    private String groupKey(Map<String, byte[]> classes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((version + " " + minSdk + " " + androidJar).getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
                digest.update(("\n" + entry.getKey() + " " + entry.getValue().length + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                digest.update(entry.getValue());
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, byte[]> readClasses(Path jar) {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                try (InputStream in = zip.getInputStream(entry)) {
                    result.put(entry.getName(), in.readAllBytes());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result;
    }

    /**
     * Shrinks, optimizes and obfuscates the project classes and the dependency jars with R8, and returns the dex
     * files, in order. Shrinks the resources too if resources is not null.
     *
     * @param resources The proto-format resources to shrink, and the shrunk ones to write, or null.
     */
    List<Path> shrink(Path classesJar, List<Path> jars, List<Path> rules, Path mappingFile, Path[] resources,
                      Path workDir, List<Path> mainDexRules) {
        List<Path> programJars = jars.stream().map(path -> path.toAbsolutePath().normalize()).distinct().toList();
        Path outputDir = workDir.resolve("dex");
        recreate(outputDir);
        AndroidFiles.createDirectories(mappingFile.getParent());
        List<String> args = new ArrayList<>(commonArgs(false));
        args.addAll(List.of("--output", outputDir.toString(), "--pg-map-output", mappingFile.toString()));
        rules.forEach(rule -> args.addAll(List.of("--pg-conf", rule.toString())));
        if (mainDexRules != null) {
            mainDexRules.forEach(rule -> args.addAll(List.of("--main-dex-rules", rule.toString())));
        }
        if (resources != null) {
            args.addAll(List.of("--android-resources", resources[0].toString(), resources[1].toString()));
        }
        // The rules keeping the part of the desugared library used by the app, to shrink it
        Path desugaredLibRules = workDir.resolve("desugared-library-rules.pro");
        if (desugaring != null) {
            AndroidFiles.deleteIfExists(desugaredLibRules);
        }
        args.add(classesJar.toString());
        programJars.forEach(jar -> args.add(jar.toString()));
        run("R8", args);
        List<Path> result = new ArrayList<>(dexFiles(outputDir));
        if (desugaring != null) {
            traceDesugaredLibraryUse(result, desugaredLibRules);
            result.addAll(shrunkDesugaredLibrary(desugaredLibRules, workDir.resolve("desugared-library")));
        }
        return result;
    }

    // The dex files of the dependencies merged into as few files as possible, cached
    private Path mergedDependencies(List<Path> dependencyDexes, List<Path> globals, boolean debug) {
        String key = AndroidLibraryBuild.sha256(dependencyDexes.stream().map(Path::toString)
                .reduce("", (a, b) -> a + "\n" + b)).substring(0, 16);
        Path target = cacheDir().resolve(version).resolve("merged-" + key + "-api" + minSdk + (debug ? "-debug" : "")
                + desugaringSuffix());
        if (Files.isDirectory(target)) {
            return target;
        }
        AndroidFiles.createDirectories(target.getParent());
        try {
            Path temp = Files.createTempDirectory(target.getParent(), target.getFileName() + "-");
            List<String> args = new ArrayList<>(commonArgs(debug));
            args.addAll(List.of("--output", temp.toString()));
            dependencyDexes.forEach(path -> args.add(path.toString()));
            // The classes shared by the dependencies, as the base class of the desugared records
            globals.forEach(path -> args.addAll(List.of("--globals", path.toString())));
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
            AndroidFiles.deleteQuietly(temp, false);
            if (!Files.isDirectory(target)) {
                throw e;
            }
        }
    }

    private void dexDependency(Path jar, List<Path> classpath, boolean debug, Path target) {
        Path parent = target.getParent();
        AndroidFiles.createDirectories(parent);
        try {
            Path temp = Files.createTempDirectory(parent, target.getFileName() + "-");
            List<String> args = new ArrayList<>(commonArgs(debug));
            args.add("--intermediate");
            args.addAll(List.of("--globals-output", temp.resolve(GLOBALS_FILE).toString()));
            args.addAll(classpathArgs(classpath, jar));
            args.addAll(List.of("--output", temp.toString(), jar.toString()));
            run(args);
            moveAtomically(temp, target);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Whether the dex files of a jar can be packaged as they are, next to the others: from API 21, which loads all
     * the dex files of the APK.
     */
    boolean supportsStandaloneDex() {
        return minSdk >= NATIVE_MULTIDEX_API;
    }

    /**
     * Returns the final dex files of the specified jar, dexed once and cached by its checksum: for classes that
     * change less often than the project ones, as the R classes of an app, that only the resources change.
     */
    List<Path> dexStandalone(Path jar, boolean debug) {
        Path target = cachedDexDir(jar, debug).resolveSibling("standalone-" + cachedDexDir(jar, debug).getFileName());
        if (!Files.isDirectory(target)) {
            AndroidFiles.createDirectories(target.getParent());
            try {
                Path temp = Files.createTempDirectory(target.getParent(), target.getFileName() + "-");
                List<String> args = new ArrayList<>(commonArgs(debug));
                args.addAll(List.of("--output", temp.toString(), jar.toString()));
                run(args);
                moveAtomically(temp, target);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return dexFiles(target);
    }

    // The global synthetic classes of an intermediate dex, as RecordTag, created once when merging
    private static final String GLOBALS_FILE = "globals.zip";

    private List<String> commonArgs(boolean debug) {
        List<String> result = new ArrayList<>(List.of(debug ? "--debug" : "--release", "--min-api",
                Integer.toString(minSdk), "--lib", androidJar.toString()));
        if (desugaring != null) {
            result.addAll(List.of("--desugared-lib", desugaring.config().toString()));
        }
        return result;
    }

    // Writes the rules keeping the classes of the desugared library that the app dex files reference
    private void traceDesugaredLibraryUse(List<Path> appDexFiles, Path rules) {
        try {
            Files.writeString(rules, DexTypes.desugaredLibraryKeepRules(appDexFiles));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // The desugared library dexed and shrunk by L8, keeping what the app uses: not cached, as it depends on the app
    private List<Path> shrunkDesugaredLibrary(Path rules, Path outputDir) {
        recreate(outputDir);
        List<String> args = new ArrayList<>(commonArgs(false));
        args.addAll(List.of("--output", outputDir.toString()));
        if (Files.isRegularFile(rules)) {
            args.addAll(List.of("--pg-conf", rules.toString()));
        }
        desugaring.libraryJars().forEach(jar -> args.add(jar.toString()));
        run("L8", args);
        return dexFiles(outputDir);
    }

    // The desugared library dexed by L8, cached, or nothing without core library desugaring
    private List<Path> desugaredLibrary(boolean debug) {
        if (desugaring == null) {
            return List.of();
        }
        Path target = cacheDir().resolve(version).resolve("desugar_jdk_libs-" + desugaring.version() + "-api"
                + minSdk + (debug ? "-debug" : ""));
        if (!Files.isDirectory(target)) {
            AndroidFiles.createDirectories(target.getParent());
            try {
                Path temp = Files.createTempDirectory(target.getParent(), target.getFileName() + "-");
                List<String> args = new ArrayList<>(commonArgs(debug));
                args.addAll(List.of("--output", temp.toString()));
                desugaring.libraryJars().forEach(jar -> args.add(jar.toString()));
                run("L8", args);
                moveAtomically(temp, target);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return dexFiles(target);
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
        String sha1 = JkPathFile.of(jar).checksum("SHA-1").substring(0, 12);
        return cacheDir().resolve(version).resolve(name + "-" + sha1 + "-api" + minSdk + (debug ? "-debug" : "")
                + desugaringSuffix());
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

    private void run(List<String> args) {
        run("D8", args);
    }

    // D8.main() and R8.main() exit the JVM on error: run(command) throws instead. Diagnostics go to the JeKa log.
    private void run(String tool, List<String> args) {
        String toolName = tool.toLowerCase();
        JkLog.verbose("%s %s", toolName, String.join(" ", args));
        ClassLoader classLoader = tools.classLoader(Tools.R8 + ":" + version);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(classLoader);
        List<String> errors = new ArrayList<>();
        try {
            Class<?> originClass = classLoader.loadClass("com.android.tools.r8.origin.Origin");
            Class<?> handlerClass = classLoader.loadClass("com.android.tools.r8.DiagnosticsHandler");
            Class<?> commandClass = classLoader.loadClass("com.android.tools.r8." + tool + "Command");
            Object origin = originClass.getMethod("root").invoke(null);
            Object handler = diagnosticsHandler(handlerClass, errors, toolName);
            Object builder = commandClass.getMethod("parse", String[].class, originClass, handlerClass)
                    .invoke(null, args.toArray(new String[0]), origin, handler);
            Object command = builder.getClass().getMethod("build").invoke(builder);
            classLoader.loadClass("com.android.tools.r8." + tool).getMethod("run", commandClass).invoke(null, command);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            String details = errors.isEmpty() ? String.valueOf(cause.getMessage()) : String.join("\n", errors);
            throw new IllegalStateException(toolName + " failed:\n" + details, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot run " + toolName + " " + version, e);
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static Object diagnosticsHandler(Class<?> handlerClass, List<String> errors, String toolName) {
        InvocationHandler invocationHandler = (proxy, method, methodArgs) -> {
            String name = method.getName();
            if ((name.equals("error") || name.equals("warning") || name.equals("info"))
                    && methodArgs != null && methodArgs.length == 1) {
                String message = describe(methodArgs[0]);
                if (name.equals("error")) {
                    errors.add(message);
                } else {
                    JkLog.verbose("%s %s: %s", toolName, name, message);
                }
                return null;
            }
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, methodArgs);
            }
            return switch (name) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == methodArgs[0];
                case "toString" -> "JeKa " + toolName + " diagnostics handler";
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
            AndroidFiles.deleteQuietly(dir, false);
        }
        AndroidFiles.createDirectories(dir);
    }

}
