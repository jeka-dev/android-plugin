package dev.jeka.plugins.android;

import dev.jeka.core.api.http.JkHttpRequest;
import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;
import dev.jeka.core.api.utils.JkUtilsSystem;
import dev.jeka.core.api.utils.JkUtilsZip;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * Gives access to the components of the Android SDK needed by a build, such as the <i>android.jar</i> of a
 * platform.
 * <p>
 * Components come either from a locally installed SDK, or are downloaded from Google's SDK repository and cached in
 * the JeKa cache directory. Downloading requires the acceptance of the Android SDK license.
 */
public final class JkAndroidSdk {

    /**
     * Base URL of Google's SDK repository.
     */
    public static final String REPOSITORY_URL = "https://dl.google.com/android/repository/";

    /**
     * URL of the terms of the Android SDK license.
     */
    public static final String LICENSE_URL = "https://developer.android.com/studio/terms";

    private static final String REPOSITORY_INDEX = "repository2-3.xml";

    private static final String STABLE_CHANNEL = "channel-0";

    private static final Map<Path, ReentrantLock> PACKAGE_LOCKS = new ConcurrentHashMap<>();

    private final Path sdkHome;

    private final boolean licenseAccepted;

    private JkAndroidSdk(Path sdkHome, boolean licenseAccepted) {
        this.sdkHome = sdkHome;
        this.licenseAccepted = licenseAccepted;
    }

    /**
     * Returns an SDK whose components are downloaded on first use into the JeKa cache.
     *
     * @param licenseAccepted <code>true</code> if the user accepted the Android SDK license: nothing is downloaded
     *                        otherwise.
     */
    public static JkAndroidSdk ofDownloaded(boolean licenseAccepted) {
        return new JkAndroidSdk(null, licenseAccepted);
    }

    /**
     * Returns an SDK whose components are read from the specified local installation. Nothing is downloaded.
     */
    public static JkAndroidSdk ofLocal(Path sdkHome) {
        return new JkAndroidSdk(Objects.requireNonNull(sdkHome), true);
    }

    /**
     * Returns the directory of the SDK components downloaded by JeKa.
     */
    public static Path getCacheDir() {
        return JkLocator.getCacheDir().resolve("android").resolve("sdk");
    }

    /**
     * Returns <code>true</code> if this SDK reads a local installation instead of downloading components.
     */
    public boolean isLocal() {
        return sdkHome != null;
    }

    /**
     * Returns the root directory of this SDK: the local installation, or the cache of downloaded components.
     */
    public Path getRootDir() {
        return sdkHome != null ? sdkHome : getCacheDir();
    }

    /**
     * Returns the directory of the specified platform. It may not exist yet.
     *
     * @param compileSdk The platform version, as <code>36</code> or <code>36.1</code>.
     */
    public Path getPlatformDir(String compileSdk) {
        Path platforms = getRootDir().resolve("platforms");
        Path dir = platforms.resolve("android-" + compileSdk);
        // From API 37, platforms are named with their minor version: 'android-37.0'
        Path minorDir = platforms.resolve("android-" + compileSdk + ".0");
        if (!compileSdk.contains(".") && !Files.isDirectory(dir) && Files.isDirectory(minorDir)) {
            return minorDir;
        }
        return dir;
    }

    /**
     * Returns <code>true</code> if the <i>android.jar</i> of the specified platform is present, without downloading.
     */
    public boolean hasPlatform(String compileSdk) {
        return Files.isRegularFile(getPlatformDir(compileSdk).resolve("android.jar"));
    }

    /**
     * Returns the <i>android.jar</i> of the specified platform, downloading the platform first if needed.
     *
     * @throws IllegalStateException if the platform is missing from a local SDK, if the license is not accepted,
     *                               or if the platform does not exist.
     */
    public Path getAndroidJar(String compileSdk) {
        Path androidJar = getPlatformDir(compileSdk).resolve("android.jar");
        if (Files.isRegularFile(androidJar)) {
            return androidJar;
        }
        if (isLocal()) {
            throw new IllegalStateException("Android platform " + compileSdk + " is not installed in " + sdkHome
                    + ": " + androidJar + " is missing. Install it with: sdkmanager \"platforms;android-"
                    + compileSdk + "\", or remove @android.sdkHome to let JeKa download it.");
        }
        checkLicenseAccepted("the Android SDK platform " + compileSdk);
        String packagePath = "platforms;android-" + compileSdk;
        Path target = getPlatformDir(compileSdk);
        if (!compileSdk.contains(".") && findArchiveOrNull(packagePath) == null
                && findArchiveOrNull(packagePath + ".0") != null) {
            packagePath = packagePath + ".0";
            target = target.resolveSibling("android-" + compileSdk + ".0");
        }
        downloadPackage(packagePath, "android.jar", target);
        return target.resolve("android.jar");
    }

    /**
     * Returns the directory of the platform tools (adb). It may not exist yet.
     */
    public Path getPlatformToolsDir() {
        return getRootDir().resolve("platform-tools");
    }

    /**
     * Returns the adb executable, downloading the platform tools first if needed.
     *
     * @throws IllegalStateException if adb is missing from a local SDK, or if the license is not accepted.
     */
    public Path getAdb() {
        String fileName = JkUtilsSystem.IS_WINDOWS ? "adb.exe" : "adb";
        Path adb = getPlatformToolsDir().resolve(fileName);
        if (Files.isRegularFile(adb)) {
            return adb;
        }
        if (isLocal()) {
            throw new IllegalStateException("adb is not installed in " + sdkHome + ": " + adb + " is missing. "
                    + "Install it with: sdkmanager \"platform-tools\", or remove @android.sdkHome to let JeKa "
                    + "download it.");
        }
        checkLicenseAccepted("the Android SDK platform tools (adb)");
        downloadPackage("platform-tools", fileName, getPlatformToolsDir());
        return adb;
    }

    private void checkLicenseAccepted(String what) {
        if (!licenseAccepted) {
            throw new IllegalStateException("Downloading " + what + " requires "
                    + "accepting the Android Software Development Kit License Agreement (" + LICENSE_URL + ").\n"
                    + "Read it, then add '@android.acceptLicense=true' to jeka.properties, or pass "
                    + "'-D@android.acceptLicense=true' on the command line.\n"
                    + "Alternatively, set '@android.sdkHome' to a local Android SDK.");
        }
    }

    // Downloads a package of the SDK repository, and moves its directory containing markerFile to target
    private void downloadPackage(String packagePath, String markerFile, Path target) {
        downloadPackage(REPOSITORY_URL + REPOSITORY_INDEX, packagePath, markerFile, target);
    }

    // One download per package at a time: the modules of a parallel build run in threads of one JVM, and several
    // builds may share the cache. The package may be installed while waiting for the lock: checked again under it.
    private void downloadPackage(String indexUrl, String packagePath, String markerFile, Path target) {
        Path key = target.toAbsolutePath().normalize();
        ReentrantLock jvmLock = PACKAGE_LOCKS.computeIfAbsent(key, k -> new ReentrantLock());
        if (!jvmLock.tryLock()) {
            JkLog.info("Waiting for %s, downloaded by another module.", packagePath);
            jvmLock.lock();
        }
        try {
            Path lockFile = lockFile(key);
            JkUtilsPath.createDirectories(lockFile.getParent());
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE)) {
                FileLock fileLock = channel.tryLock();
                if (fileLock == null) {
                    JkLog.info("Waiting for %s, downloaded by another build.", packagePath);
                    fileLock = channel.lock();
                }
                try {
                    if (isInstalled(key, markerFile)) {
                        JkLog.verbose("%s already installed in %s", packagePath, target);
                        return;
                    }
                    doDownloadPackage(indexUrl, packagePath, markerFile, key);
                } finally {
                    fileLock.release();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            jvmLock.unlock();
        }
    }

    // The lock files are kept out of the SDK, read by the Android tools
    private static Path lockFile(Path target) {
        return getCacheDir().resolve(".locks")
                .resolve(target.getFileName() + "-" + Integer.toHexString(target.toString().hashCode()) + ".lock");
    }

    private static boolean isInstalled(Path target, String markerFile) {
        return Files.isRegularFile(target.resolve(markerFile));
    }

    private void doDownloadPackage(String indexUrl, String packagePath, String markerFile, Path target) {
        String baseUrl = indexUrl.substring(0, indexUrl.lastIndexOf('/') + 1);
        JkLog.startTask("download-android-sdk-package");
        try {
            Archive archive = findArchive(indexUrl, packagePath);
            String url = baseUrl + archive.url;
            JkLog.info("Downloading %s (%s MB) from %s", packagePath, archive.size / (1024 * 1024), url);
            Path cacheDir = getCacheDir();
            JkUtilsPath.createDirectories(cacheDir);
            Path zip = Files.createTempFile(cacheDir, "package-", ".zip");
            Path extractDir = Files.createTempDirectory(cacheDir, "package-");
            try {
                JkHttpRequest.of(url).downloadFile(zip);
                String sha1 = JkPathFile.of(zip).getChecksum("SHA-1");
                if (!archive.sha1.equalsIgnoreCase(sha1)) {
                    throw new IllegalStateException("Checksum mismatch for " + url + ": expected SHA-1 "
                            + archive.sha1 + " but got " + sha1);
                }
                boolean systemUnzip = unzip(zip, extractDir);
                Path content = findDirContaining(extractDir, markerFile);
                if (!JkUtilsSystem.IS_WINDOWS && !systemUnzip) {
                    setExecutable(content);
                }
                JkUtilsPath.createDirectories(target.getParent());
                if (Files.exists(target)) {
                    // Left incomplete, as its marker file is missing (checked under the lock)
                    JkUtilsPath.deleteQuietly(target, false);
                }
                try {
                    Files.move(content, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (FileSystemException e) {
                    // Already exists (FileAlreadyExistsException, DirectoryNotEmptyException, or another one
                    // depending on the OS): installed meanwhile by a build not taking the lock, as an older version
                    if (!isInstalled(target, markerFile)) {
                        throw e;
                    }
                    JkLog.info("%s installed by another build in %s", packagePath, target);
                    return;
                }
                JkLog.info("%s installed in %s", packagePath, target);
            } finally {
                JkUtilsPath.deleteIfExists(zip);
                if (Files.exists(extractDir)) {
                    JkUtilsPath.deleteQuietly(extractDir, false);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            JkLog.endTask();
        }
    }

    // The unzip command keeps the permissions and the symbolic links, as those of the frameworks of the emulator on
    // macOS: it is used when available. Returns false if the archive is extracted by Java instead.
    private static boolean unzip(Path zip, Path targetDir) {
        if (!JkUtilsSystem.IS_WINDOWS) {
            try {
                Process process = new ProcessBuilder("unzip", "-q", "-o", zip.toString(), "-d", targetDir.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
                if (process.waitFor() == 0) {
                    return true;
                }
            } catch (java.io.IOException e) {
                // No unzip command
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        JkUtilsZip.unzip(zip, targetDir);
        return false;
    }

    // Java's extraction loses the permissions: the tools at the root of a package are made executable
    private static void setExecutable(Path dir) throws java.io.IOException {
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(Files::isRegularFile)
                    .forEach(file -> JkPathFile.of(file).setPosixExecPermissions(true, true, true));
        }
    }

    private static Path findDirContaining(Path root, String fileName) {
        try (Stream<Path> paths = Files.walk(root, 2)) {
            return paths.filter(path -> Files.isRegularFile(path.resolve(fileName)))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No " + fileName + " found in downloaded archive."));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // ----------------------------------- NDK and CMake -----------------------------------------

    /**
     * Returns the directory of the specified NDK, downloading it first if needed.
     */
    public Path getNdk(String version) {
        Path dir = getRootDir().resolve("ndk").resolve(version);
        if (Files.isRegularFile(dir.resolve("source.properties"))) {
            return dir;
        }
        if (isLocal()) {
            throw new IllegalStateException("NDK " + version + " is not installed in " + sdkHome + ". Install it "
                    + "with: sdkmanager \"ndk;" + version + "\", or remove @android.sdkHome to let JeKa download it.");
        }
        checkLicenseAccepted("the Android NDK " + version);
        downloadPackage("ndk;" + version, "source.properties", dir);
        return dir;
    }

    /**
     * Returns the directory of the specified CMake (with Ninja), downloading it first if needed.
     */
    public Path getCmake(String version) {
        Path dir = getRootDir().resolve("cmake").resolve(version);
        String executable = JkUtilsSystem.IS_WINDOWS ? "bin/cmake.exe" : "bin/cmake";
        if (Files.isRegularFile(dir.resolve(executable))) {
            return dir;
        }
        if (isLocal()) {
            throw new IllegalStateException("CMake " + version + " is not installed in " + sdkHome + ". Install it "
                    + "with: sdkmanager \"cmake;" + version + "\", or remove @android.sdkHome to let JeKa download it.");
        }
        checkLicenseAccepted("CMake " + version);
        downloadPackage("cmake;" + version, executable, dir);
        return dir;
    }

    // ----------------------------------- Emulator ----------------------------------------------

    /**
     * Returns the emulator directory. It may not exist yet.
     */
    public Path getEmulatorDir() {
        return getRootDir().resolve("emulator");
    }

    /**
     * Returns the emulator executable, downloading the emulator first if needed.
     */
    public Path getEmulator() {
        String fileName = JkUtilsSystem.IS_WINDOWS ? "emulator.exe" : "emulator";
        Path emulator = getEmulatorDir().resolve(fileName);
        if (Files.isRegularFile(emulator)) {
            return emulator;
        }
        if (isLocal()) {
            throw new IllegalStateException("The emulator is not installed in " + sdkHome + ": " + emulator
                    + " is missing. Install it with: sdkmanager \"emulator\", or remove @android.sdkHome to let JeKa "
                    + "download it.");
        }
        checkLicenseAccepted("the Android emulator");
        downloadPackage("emulator", fileName, getEmulatorDir());
        return emulator;
    }

    /**
     * Returns the directory of a system image, as 'system-images/android-36/default/arm64-v8a', downloading it
     * first if needed.
     *
     * @param tag 'default' (AOSP), 'google_apis' or 'google_apis_playstore'.
     */
    public Path getSystemImage(int api, String tag, String abi) {
        String relativePath = "system-images/android-" + api + "/" + tag + "/" + abi;
        Path dir = getRootDir().resolve(relativePath);
        if (Files.isRegularFile(dir.resolve("system.img"))) {
            return dir;
        }
        String packagePath = relativePath.replace('/', ';');
        if (isLocal()) {
            throw new IllegalStateException("System image " + packagePath + " is not installed in " + sdkHome
                    + ". Install it with: sdkmanager \"" + packagePath + "\", or remove @android.sdkHome to let JeKa "
                    + "download it.");
        }
        checkLicenseAccepted("the Android system image " + packagePath);
        String repository = "default".equals(tag) ? "android" : tag;
        downloadPackage(REPOSITORY_URL + "sys-img/" + repository + "/sys-img2-3.xml", packagePath, "system.img",
                dir);
        return dir;
    }

    /**
     * Returns the ABI of the system images that the emulator runs natively on this machine: arm64-v8a on
     * Apple Silicon and ARM Linux, x86_64 otherwise.
     */
    public static String hostAbi() {
        return "aarch64".equals(currentHostArch()) ? "arm64-v8a" : "x86_64";
    }

    // The architecture of the machine, even when the JVM runs under Rosetta on Apple Silicon
    static String currentHostArch() {
        String arch = System.getProperty("os.arch").toLowerCase();
        if (arch.equals("aarch64") || arch.equals("arm64")) {
            return "aarch64";
        }
        if (JkUtilsSystem.IS_MACOS) {
            try {
                Process process = new ProcessBuilder("sysctl", "-n", "hw.optional.arm64")
                        .redirectErrorStream(true).start();
                String output = new String(process.getInputStream().readAllBytes()).trim();
                if (process.waitFor() == 0 && output.equals("1")) {
                    return "aarch64";
                }
            } catch (java.io.IOException e) {
                // Not Apple Silicon
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return "x64";
    }

    // ----------------------------------- Repository index ------------------------------------

    private static Archive findArchiveOrNull(String packagePath) {
        try {
            return findArchive(packagePath);
        } catch (IllegalStateException e) {
            return null;
        }
    }

    // Reads Google's repository index to find the archive of the specified package.
    static Archive findArchive(String packagePath) {
        return findArchive(REPOSITORY_URL + REPOSITORY_INDEX, packagePath);
    }

    static Archive findArchive(String indexUrl, String packagePath) {
        Path index;
        try {
            index = Files.createTempFile("android-repository-", ".xml");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        try {
            JkHttpRequest.of(indexUrl).downloadFile(index);
            return findArchive(index, packagePath);
        } finally {
            JkUtilsPath.deleteIfExists(index);
        }
    }

    static Archive findArchive(Path repositoryIndex, String packagePath) {
        Document document;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setNamespaceAware(false);
            document = factory.newDocumentBuilder().parse(repositoryIndex.toFile());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read the Android SDK repository index " + repositoryIndex, e);
        }
        List<Archive> candidates = new ArrayList<>();
        NodeList packages = document.getElementsByTagName("remotePackage");
        for (int i = 0; i < packages.getLength(); i++) {
            Element remotePackage = (Element) packages.item(i);
            if (!packagePath.equals(remotePackage.getAttribute("path"))) {
                continue;
            }
            String channel = attributeOfFirst(remotePackage, "channelRef", "ref");
            Element revisionElement = (Element) remotePackage.getElementsByTagName("revision").item(0);
            long revision = revisionElement == null ? 0 : intOrZero(textOfFirst(revisionElement, "major")) * 1_000_000L
                    + intOrZero(textOfFirst(revisionElement, "minor")) * 1_000L
                    + intOrZero(textOfFirst(revisionElement, "micro"));
            NodeList archives = remotePackage.getElementsByTagName("archive");
            for (int j = 0; j < archives.getLength(); j++) {
                Element archive = (Element) archives.item(j);
                String hostOs = textOfFirst(archive, "host-os");
                if (hostOs != null && !hostOs.equals(currentHostOs())) {
                    continue;
                }
                String hostArch = textOfFirst(archive, "host-arch");
                if (hostArch != null && !hostArch.equals(currentHostArch())) {
                    continue;
                }
                Element complete = (Element) archive.getElementsByTagName("complete").item(0);
                if (complete == null) {
                    continue;
                }
                candidates.add(new Archive(textOfFirst(complete, "url"), textOfFirst(complete, "checksum"),
                        Long.parseLong(Objects.requireNonNullElse(textOfFirst(complete, "size"), "0")),
                        STABLE_CHANNEL.equals(channel), revision));
            }
        }
        return candidates.stream()
                .max(Comparator.comparing((Archive archive) -> archive.stable)
                        .thenComparingLong(archive -> archive.revision))
                .orElseThrow(() -> new IllegalStateException("Package '" + packagePath
                        + "' not found in the Android SDK repository (" + REPOSITORY_URL + REPOSITORY_INDEX
                        + ")." + (packagePath.startsWith("platforms;") ? " Check the value of @android.compileSdk."
                        : "")));
    }

    private static String currentHostOs() {
        String os = System.getProperty("os.name").toLowerCase();
        if (os.contains("win")) {
            return "windows";
        }
        if (os.contains("mac")) {
            return "macosx";
        }
        return "linux";
    }

    private static String textOfFirst(Element parent, String tagName) {
        NodeList nodes = parent.getElementsByTagName(tagName);
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent().trim();
    }

    private static String attributeOfFirst(Element parent, String tagName, String attribute) {
        NodeList nodes = parent.getElementsByTagName(tagName);
        return nodes.getLength() == 0 ? null : ((Element) nodes.item(0)).getAttribute(attribute);
    }

    private static int intOrZero(String value) {
        try {
            return value == null ? 0 : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    record Archive(String url, String sha1, long size, boolean stable, long revision) {
    }

}
