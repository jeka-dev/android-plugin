package dev.jeka.plugins.android;

import dev.jeka.core.api.depmanagement.JkCoordinateFileProxy;
import dev.jeka.core.api.depmanagement.JkRepoSet;
import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.system.JkProcResult;
import dev.jeka.core.api.system.JkProcess;
import dev.jeka.core.api.utils.JkUtilsPath;
import dev.jeka.core.api.utils.JkUtilsSystem;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The aapt2 tool, downloaded from Google's Maven repository for the current OS, and run as an external process.
 */
final class Aapt2 {

    static final String DEFAULT_VERSION = "9.5.3-16666295";

    static final String MODULE = "com.android.tools.build:aapt2";

    private final JkRepoSet repos;

    private final String version;

    private Path executable;

    private Aapt2(JkRepoSet repos, String version) {
        this.repos = repos;
        this.version = version;
    }

    static Aapt2 of(JkRepoSet repos, String version) {
        return new Aapt2(repos, version);
    }

    String getVersion() {
        return version;
    }

    static String osClassifier() {
        if (JkUtilsSystem.IS_WINDOWS) {
            return "windows";
        }
        if (JkUtilsSystem.IS_MACOS) {
            return "osx";
        }
        return "linux";
    }

    String coordinate() {
        return MODULE + ":" + osClassifier() + ":" + version;
    }

    Path cachedExecutable() {
        String fileName = JkUtilsSystem.IS_WINDOWS ? "aapt2.exe" : "aapt2";
        return JkLocator.getCacheDir().resolve("android").resolve("aapt2").resolve(version).resolve(fileName);
    }

    /**
     * Returns the aapt2 executable, downloading it first if needed.
     */
    synchronized Path executable() {
        if (executable != null) {
            return executable;
        }
        Path target = cachedExecutable();
        if (!Files.isRegularFile(target)) {
            Path jar = JkCoordinateFileProxy.of(repos, coordinate()).get();
            extract(jar, target);
        }
        executable = target;
        return executable;
    }

    private static void extract(Path jar, Path target) {
        String fileName = target.getFileName().toString();
        JkUtilsPath.createDirectories(target.getParent());
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(jar))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().equals(fileName)) {
                    Path temp = Files.createTempFile(target.getParent(), fileName, ".tmp");
                    copy(zip, temp);
                    if (!JkUtilsSystem.IS_WINDOWS) {
                        JkPathFile.of(temp).setPosixExecPermissions(true, true, true);
                    }
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    return;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        throw new IllegalStateException("No " + fileName + " found in " + jar);
    }

    private static void copy(InputStream in, Path target) throws IOException {
        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Compiles the resources of the specified directory into a zip of flat files.
     */
    void compileDir(Path resDir, Path outputZip) {
        JkUtilsPath.createDirectories(outputZip.getParent());
        run(List.of("compile", "--dir", resDir.toString(), "-o", outputZip.toString()));
    }

    void link(List<String> args) {
        List<String> all = new ArrayList<>();
        all.add("link");
        all.addAll(args);
        run(all);
    }

    private void run(List<String> args) {
        JkProcess process = JkProcess.of(executable(), args.toArray(new String[0]))
                .setFailOnError(false)
                .setLogCommand(JkLog.isVerbose())
                .setCollectStdout(true)
                .setCollectStderr(true);
        JkProcResult result = process.exec();
        String stdout = new String(result.getStdout()).trim();
        String stderr = new String(result.getStderr()).trim();
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("aapt2 " + args.get(0) + " failed (exit code " + result.getExitCode()
                    + "):\n" + join(stdout, stderr));
        }
        String output = join(stdout, stderr);
        if (!output.isEmpty()) {
            JkLog.verbose(output);
        }
    }

    private static String join(String first, String second) {
        if (first.isEmpty()) {
            return second;
        }
        return second.isEmpty() ? first : first + "\n" + second;
    }

}
