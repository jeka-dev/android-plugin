package dev.jeka.plugins.android;

import dev.jeka.core.api.java.JkJavaProcess;
import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.system.JkProcess;
import dev.jeka.core.api.utils.JkUtilsPath;
import dev.jeka.core.api.utils.JkUtilsSystem;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;

/**
 * Signs APKs with apksig and AABs with jarsigner, using the debug keystore.
 */
final class Signing {

    static final String APKSIG_DEFAULT_VERSION = "9.5.3";

    static final String DEBUG_ALIAS = "androiddebugkey";

    static final String DEBUG_PASSWORD = "android";

    /**
     * A key to sign with.
     */
    record SigningConfig(Path keystore, String storePassword, String keyAlias, String keyPassword) {

        static SigningConfig debug() {
            return new SigningConfig(debugKeystore(), DEBUG_PASSWORD, DEBUG_ALIAS, DEBUG_PASSWORD);
        }

        @Override
        public String toString() {
            return keystore + " (alias " + keyAlias + ")";
        }
    }

    private final Tools tools;

    private final String apksigVersion;

    Signing(Tools tools, String apksigVersion) {
        this.tools = tools;
        this.apksigVersion = apksigVersion;
    }

    /**
     * Returns the debug keystore: the one of the Android SDK tools (<i>~/.android/debug.keystore</i>) if it exists,
     * so that apps built by Android Studio and JeKa can replace each other on a device, or one generated in the
     * JeKa cache otherwise.
     */
    static Path debugKeystore() {
        Path androidUserHome = System.getenv("ANDROID_USER_HOME") != null
                ? Paths.get(System.getenv("ANDROID_USER_HOME"))
                : Paths.get(System.getProperty("user.home")).resolve(".android");
        Path sdkKeystore = androidUserHome.resolve("debug.keystore");
        if (Files.isRegularFile(sdkKeystore)) {
            return sdkKeystore;
        }
        Path keystore = JkLocator.getCacheDir().resolve("android").resolve("debug.keystore");
        if (!Files.isRegularFile(keystore)) {
            generateDebugKeystore(keystore);
        }
        return keystore;
    }

    private static synchronized void generateDebugKeystore(Path keystore) {
        if (Files.isRegularFile(keystore)) {
            return;
        }
        JkUtilsPath.createDirectories(keystore.getParent());
        Path temp = keystore.resolveSibling("debug-" + ProcessHandle.current().pid() + ".keystore");
        JkUtilsPath.deleteIfExists(temp);
        Path keytool = JkJavaProcess.CURRENT_JAVA_EXEC_DIR.resolve(JkUtilsSystem.IS_WINDOWS ? "keytool.exe" : "keytool");
        Tools.run(JkProcess.of(keytool, "-genkeypair", "-keystore", temp.toString(),
                "-storetype", "PKCS12", "-storepass", DEBUG_PASSWORD, "-keypass", DEBUG_PASSWORD,
                "-alias", DEBUG_ALIAS, "-keyalg", "RSA", "-keysize", "2048", "-validity", "10950",
                "-dname", "CN=Android Debug,O=Android,C=US"), "keytool -genkeypair");
        try {
            Files.move(temp, keystore);
        } catch (java.nio.file.FileAlreadyExistsException e) {
            JkUtilsPath.deleteIfExists(temp);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        JkLog.info("Debug keystore generated at %s", keystore);
    }

    /**
     * Aligns and signs the specified unsigned APK into the target, with signature schemes v2 and v3, plus v1 if
     * the min SDK is below 24.
     */
    void signApk(Path unsignedApk, Path target, SigningConfig config, int minSdk) {
        KeyStore.PrivateKeyEntry key = loadKey(config);
        ClassLoader classLoader = tools.classLoader(Tools.APKSIG + ":" + apksigVersion);
        try {
            Class<?> configBuilderClass = classLoader.loadClass("com.android.apksig.ApkSigner$SignerConfig$Builder");
            Object configBuilder = configBuilderClass.getConstructor(String.class, PrivateKey.class, List.class)
                    .newInstance("CERT", key.getPrivateKey(), certificates(key));
            Object signerConfig = configBuilderClass.getMethod("build").invoke(configBuilder);
            Class<?> signerBuilderClass = classLoader.loadClass("com.android.apksig.ApkSigner$Builder");
            Object signerBuilder = signerBuilderClass.getConstructor(List.class).newInstance(List.of(signerConfig));
            invoke(signerBuilder, "setInputApk", File.class, unsignedApk.toFile());
            invoke(signerBuilder, "setOutputApk", File.class, target.toFile());
            invoke(signerBuilder, "setMinSdkVersion", int.class, minSdk);
            invoke(signerBuilder, "setV1SigningEnabled", boolean.class, minSdk < 24);
            invoke(signerBuilder, "setV2SigningEnabled", boolean.class, true);
            invoke(signerBuilder, "setV3SigningEnabled", boolean.class, true);
            Object signer = signerBuilderClass.getMethod("build").invoke(signerBuilder);
            signer.getClass().getMethod("sign").invoke(signer);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("Cannot sign " + unsignedApk + ": " + e.getCause().getMessage(),
                    e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot run apksig " + apksigVersion, e);
        }
    }

    /**
     * Signs the specified bundle in place with jarsigner, as bundles are signed with the JAR signature scheme.
     * The passwords are passed in environment variables, not on the command line.
     */
    static void signBundle(Path bundle, SigningConfig config) {
        Path jarsigner = JkJavaProcess.CURRENT_JAVA_EXEC_DIR.resolve(
                JkUtilsSystem.IS_WINDOWS ? "jarsigner.exe" : "jarsigner");
        if (!Files.isRegularFile(jarsigner)) {
            throw new IllegalStateException("No jarsigner found in " + jarsigner.getParent()
                    + ": signing a bundle needs a JDK, not a JRE.");
        }
        Tools.run(JkProcess.of(jarsigner, "-keystore", config.keystore().toString(),
                        "-storepass:env", "JEKA_ANDROID_STORE_PASSWORD", "-keypass:env", "JEKA_ANDROID_KEY_PASSWORD",
                        "-sigalg", "SHA256withRSA", "-digestalg", "SHA-256", bundle.toString(), config.keyAlias())
                .setEnv("JEKA_ANDROID_STORE_PASSWORD", config.storePassword())
                .setEnv("JEKA_ANDROID_KEY_PASSWORD", config.keyPassword()), "jarsigner");
    }

    private static KeyStore.PrivateKeyEntry loadKey(SigningConfig config) {
        Path keystore = config.keystore();
        if (!Files.isRegularFile(keystore)) {
            throw new IllegalStateException("Keystore " + keystore + " not found.");
        }
        try (InputStream in = Files.newInputStream(keystore)) {
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(in, config.storePassword().toCharArray());
            KeyStore.Entry entry = store.getEntry(config.keyAlias(),
                    new KeyStore.PasswordProtection(config.keyPassword().toCharArray()));
            if (!(entry instanceof KeyStore.PrivateKeyEntry privateKeyEntry)) {
                throw new IllegalStateException("No private key '" + config.keyAlias() + "' in " + keystore
                        + ". Check the key alias.");
            }
            return privateKeyEntry;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read the key '" + config.keyAlias() + "' of " + keystore
                    + ": " + e.getMessage() + ". Check the passwords.", e);
        }
    }

    private static List<X509Certificate> certificates(KeyStore.PrivateKeyEntry entry) {
        Certificate[] chain = entry.getCertificateChain();
        return Arrays.stream(chain).map(X509Certificate.class::cast).toList();
    }

    private static void invoke(Object target, String method, Class<?> type, Object value)
            throws ReflectiveOperationException {
        target.getClass().getMethod(method, type).invoke(target, value);
    }

}
