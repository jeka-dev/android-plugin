package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Builds a dynamic feature module: its code compiled against the base app, its resources linked against those of
 * the base app with their own package id, and its module of the bundle of the base app.
 */
final class FeatureBuild {

    static final String FEATURE_PACKAGE_ID = "0x80";

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    /**
     * What a feature needs from its base app.
     */
    record Base(String applicationId, int versionCode, String versionName, Path linkedResources, Path classDir) {
    }

    private final JkProject project;

    private final AndroidLibraryBuild.AndroidSettings settings;

    private final String name;

    FeatureBuild(JkProject project, AndroidLibraryBuild.AndroidSettings settings) {
        this.project = project;
        this.settings = settings;
        this.name = project.getBaseDir().getFileName().toString();
    }

    String name() {
        return name;
    }

    private Path workDir() {
        return project.getOutputDir().resolve("android");
    }

    Path moduleZip() {
        return project.artifactLocator.getArtifactPath("", "zip");
    }

    private Path linkedResources() {
        return workDir().resolve("resources-proto.ap_");
    }

    /**
     * Writes the manifest of the feature, links its resources against those of the base app (proto format, for the
     * bundle), and generates its R class.
     */
    void generateResources(Path generatedSourceDir, Base base) {
        JkPathTree.of(generatedSourceDir).createIfNotExist().deleteContent();
        JkUtilsPath.createDirectories(workDir());
        Path manifest = workDir().resolve("AndroidManifest.xml");
        writeManifest(project.getBaseDir().resolve("src/main/AndroidManifest.xml"), base, manifest);
        Aapt2 aapt2 = settings.aapt2();
        Path compiledRes = workDir().resolve("compiled-res.zip");
        JkUtilsPath.deleteIfExists(compiledRes);
        Path resDir = project.getBaseDir().resolve("src/main/res");
        List<String> args = new ArrayList<>(List.of("--proto-format",
                "-I", settings.androidJar().toString(),
                "-I", base.linkedResources().toString(),
                "--package-id", FEATURE_PACKAGE_ID, "--allow-reserved-package-id",
                "--manifest", manifest.toString(),
                "--java", generatedSourceDir.toString(),
                "--custom-package", settings.namespace(),
                "--non-final-ids", "--auto-add-overlay",
                "-o", linkedResources().toString()));
        if (AndroidLibraryBuild.hasFiles(resDir)) {
            aapt2.compileDir(resDir, compiledRes);
            args.addAll(List.of("-R", compiledRes.toString()));
        }
        Path assets = project.getBaseDir().resolve("src/main/assets");
        if (Files.isDirectory(assets)) {
            args.addAll(List.of("-A", assets.toString()));
        }
        aapt2.link(args);
        JkLog.info("Resources of the feature %s linked against the base app %s.", name, base.applicationId());
    }

    private void writeManifest(Path source, Base base, Path target) {
        writeManifest(source, base, name, settings.namespace(), settings.minSdk(), target);
    }

    // The manifest of a feature split: the package of the base app, the split name, absolute class names
    static void writeManifest(Path source, Base base, String name, String namespace, int minSdk, Path target) {
        if (!Files.isRegularFile(source)) {
            throw new IllegalStateException("No manifest found at " + source + ": a dynamic feature declares "
                    + "<dist:module> in its manifest.");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document document = factory.newDocumentBuilder().parse(source.toFile());
            Element manifest = document.getDocumentElement();
            manifest.setAttribute("package", base.applicationId());
            manifest.setAttribute("split", name);
            manifest.setAttributeNS(ANDROID_NS, "android:isFeatureSplit", "true");
            manifest.setAttributeNS(ANDROID_NS, "android:versionCode", Integer.toString(base.versionCode()));
            manifest.setAttributeNS(ANDROID_NS, "android:versionName", base.versionName());
            AndroidManifests.expandClassNames(manifest, namespace);
            Element usesSdk = document.createElement("uses-sdk");
            usesSdk.setAttributeNS(ANDROID_NS, "android:minSdkVersion", Integer.toString(minSdk));
            manifest.insertBefore(usesSdk, manifest.getFirstChild());
            JkUtilsPath.createDirectories(target.getParent());
            var transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.transform(new DOMSource(document), new StreamResult(target.toFile()));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot process the manifest " + source + ": " + e.getMessage(), e);
        }
    }

    /**
     * Creates the module of the feature for the bundle of the base app: manifest, resources, dex.
     */
    void createModule(Path target, Dexer dexer, boolean debug) {
        if (!Files.isRegularFile(linkedResources())) {
            throw new IllegalStateException("No linked resources found at " + linkedResources()
                    + ": compile the feature first.");
        }
        Path classDir = project.compilation.layout.resolveClassDir();
        Path classesJar = workDir().resolve("classes.jar");
        try (ZipOutputStream zip = Zips.open(classesJar, true)) {
            if (Files.isDirectory(classDir)) {
                for (Path file : Zips.sortedFiles(classDir)) {
                    String entry = Zips.relativePath(classDir, file);
                    if (entry.endsWith(".class")) {
                        Zips.putFile(zip, entry, file);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Path> dexFiles = dexer.dex(classesJar, List.of(), debug, workDir());
        JkUtilsPath.createDirectories(target.getParent());
        try (ApkZipWriter zip = new ApkZipWriter(target, settings.fastCompression())) {
            try (ZipFile zipFile = new ZipFile(linkedResources().toFile())) {
                for (ZipEntry entry : zipFile.stream().filter(e -> !e.isDirectory()).toList()) {
                    try (InputStream in = zipFile.getInputStream(entry)) {
                        zip.put(AndroidAppBuild.bundleEntryName(entry.getName()), in.readAllBytes(),
                                entry.getMethod() != ZipEntry.STORED);
                    }
                }
            }
            for (int i = 0; i < dexFiles.size(); i++) {
                zip.put("dex/" + AndroidAppBuild.dexName(i), Files.readAllBytes(dexFiles.get(i)), true);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        JkLog.info("Feature module %s created at %s", name, target);
    }

}
