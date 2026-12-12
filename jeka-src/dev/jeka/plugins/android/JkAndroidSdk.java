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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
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
        JkLog.startTask("download-android-sdk-package");
        try {
            Archive archive = findArchive(packagePath);
            JkLog.info("Downloading %s (%s MB) from %s", packagePath, archive.size / (1024 * 1024),
                    REPOSITORY_URL + archive.url);
            Path cacheDir = getCacheDir();
            JkUtilsPath.createDirectories(cacheDir);
            Path zip = Files.createTempFile(cacheDir, "package-", ".zip");
            Path extractDir = Files.createTempDirectory(cacheDir, "package-");
            try {
                JkHttpRequest.of(REPOSITORY_URL + archive.url).downloadFile(zip);
                String sha1 = JkPathFile.of(zip).getChecksum("SHA-1");
                if (!archive.sha1.equalsIgnoreCase(sha1)) {
                    throw new IllegalStateException("Checksum mismatch for " + REPOSITORY_URL + archive.url
                            + ": expected SHA-1 " + archive.sha1 + " but got " + sha1);
                }
                JkUtilsZip.unzip(zip, extractDir);
                Path content = findDirContaining(extractDir, markerFile);
                if (!JkUtilsSystem.IS_WINDOWS) {
                    setExecutable(content);
                }
                JkUtilsPath.createDirectories(target.getParent());
                try {
                    Files.move(content, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.FileAlreadyExistsException e) {
                    // Installed concurrently by another process
                }
                JkLog.info("%s installed in %s", packagePath, target);
            } finally {
                JkUtilsPath.deleteIfExists(zip);
                if (Files.exists(extractDir)) {
                    JkUtilsPath.deleteQuietly(extractDir, false);
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        } finally {
            JkLog.endTask();
        }
    }

    // Zip extraction loses the permissions: the tools at the root of a package are made executable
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

    private static Archive findArchiveOrNull(String packagePath) {
        try {
            return findArchive(packagePath);
        } catch (IllegalStateException e) {
            return null;
        }
    }

    // Reads Google's repository index to find the archive of the specified package.
    static Archive findArchive(String packagePath) {
        Path index;
        try {
            index = Files.createTempFile("android-repository-", ".xml");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        try {
            JkHttpRequest.of(REPOSITORY_URL + REPOSITORY_INDEX).downloadFile(index);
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
