package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Core library desugaring: lets the app use Java APIs missing from older Android versions (java.time...).
 * D8 and R8 rewrite their usages with the configuration of <i>desugar_jdk_libs</i>, and L8 dexes the library.
 */
final class Desugaring {

    static final String DEFAULT_VERSION = "2.1.5";

    static final String MODULE = "com.android.tools:desugar_jdk_libs";

    private static final String CONFIG_ENTRY = "META-INF/desugar/d8/desugar.json";

    private final Tools tools;

    private final String version;

    Desugaring(Tools tools, String version) {
        this.tools = tools;
        this.version = version;
    }

    String version() {
        return version;
    }

    /**
     * The jars of the library to dex with L8: desugar_jdk_libs, without its configuration.
     */
    List<Path> libraryJars() {
        return classpath().stream()
                .filter(jar -> !jar.getFileName().toString().startsWith("desugar_jdk_libs_configuration"))
                .toList();
    }

    /**
     * The configuration given to D8, R8 and L8, extracted from desugar_jdk_libs_configuration.
     */
    synchronized Path config() {
        Path target = JkLocator.getCacheDir().resolve("android/desugar").resolve(version).resolve("desugar.json");
        if (Files.isRegularFile(target)) {
            return target;
        }
        Path configJar = classpath().stream()
                .filter(jar -> jar.getFileName().toString().startsWith("desugar_jdk_libs_configuration"))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No desugar_jdk_libs_configuration found in the "
                        + "dependencies of " + MODULE + ":" + version));
        JkUtilsPath.createDirectories(target.getParent());
        try (ZipFile zip = new ZipFile(configJar.toFile())) {
            ZipEntry entry = zip.getEntry(CONFIG_ENTRY);
            if (entry == null) {
                throw new IllegalStateException("No " + CONFIG_ENTRY + " in " + configJar);
            }
            Path temp = Files.createTempFile(target.getParent(), "desugar-", ".json");
            try (InputStream in = zip.getInputStream(entry)) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return target;
    }

    private List<Path> classpath() {
        return tools.classpath(MODULE + ":" + version);
    }

}
