package dev.jeka.plugins.android;

import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The ProGuard rules given to R8, besides those of the app and of its AARs.
 */
final class ProguardRules {

    // The essential rules of proguard-android-optimize.txt of the Android Gradle plugin
    static final String DEFAULT = """
            # Default rules of the JeKa Android plugin, as proguard-android-optimize.txt of the Android Gradle plugin
            -allowaccessmodification
            -dontusemixedcaseclassnames
            -keepattributes AnnotationDefault,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,RuntimeVisibleTypeAnnotations
            -keepattributes Signature,InnerClasses,EnclosingMethod

            -keepclasseswithmembernames,includedescriptorclasses class * {
                native <methods>;
            }
            -keepclassmembers public class * extends android.view.View {
                void set*(***);
                *** get*();
            }
            -keepclassmembers class * extends android.app.Activity {
                public void *(android.view.View);
            }
            -keepclassmembers enum * {
                public static **[] values();
                public static ** valueOf(java.lang.String);
            }
            -keepclassmembers class * implements android.os.Parcelable {
                public static final ** CREATOR;
            }
            -keepclassmembers class **.R$* {
                public static <fields>;
            }
            -keepclassmembers class * {
                @android.webkit.JavascriptInterface <methods>;
            }

            -keep class androidx.annotation.Keep
            -keep @androidx.annotation.Keep class * { *; }
            -keepclasseswithmembers class * {
                @androidx.annotation.Keep <methods>;
            }
            -keepclasseswithmembers class * {
                @androidx.annotation.Keep <fields>;
            }
            -keepclasseswithmembers class * {
                @androidx.annotation.Keep <init>(...);
            }

            -dontwarn android.support.**
            -dontwarn org.jetbrains.annotations.**

            # Provided by the devices, as android.*: referenced by androidx.window, used by Compose and Material 3
            -dontwarn androidx.window.extensions.**
            -dontwarn androidx.window.sidecar.**
            """;

    private static final String R8_RULES_DIR = "META-INF/com.android.tools/r8/";

    private static final String PROGUARD_RULES_DIR = "META-INF/proguard/";

    private ProguardRules() {
    }

    // The classes to keep in classes.dex below API 21, besides those of the manifest
    static final String MAIN_DEX_DEFAULT = """
            # Classes needed to start the app below API 21 (legacy multidex)
            -keep public class * extends android.app.Instrumentation {
                <init>();
                void onCreate(...);
            }
            -keep public class * extends android.app.Application {
                <init>();
                void attachBaseContext(android.content.Context);
            }
            -keep public class * extends android.app.backup.BackupAgent {
                <init>();
            }
            -keep public class * extends java.lang.annotation.Annotation {
                *;
            }
            -keep class androidx.multidex.** {
                *;
            }
            """;

    static Path writeMainDexDefault(Path target) {
        JkUtilsPath.createDirectories(target.getParent());
        try {
            Files.writeString(target, MAIN_DEX_DEFAULT);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return target;
    }

    static Path writeDefault(Path target) {
        JkUtilsPath.createDirectories(target.getParent());
        try {
            Files.writeString(target, DEFAULT);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return target;
    }

    /**
     * Extracts the rules embedded in the jars: those for R8 (META-INF/com.android.tools/r8/) if any, the ProGuard
     * ones (META-INF/proguard/) otherwise, as the Android Gradle plugin does.
     */
    static List<Path> extractFromJars(List<Path> jars, Path targetDir) {
        List<Path> result = new ArrayList<>();
        int index = 0;
        for (Path jar : jars) {
            try (ZipFile zipFile = new ZipFile(jar.toFile())) {
                List<? extends ZipEntry> r8Rules = rules(zipFile, R8_RULES_DIR);
                List<? extends ZipEntry> rules = r8Rules.isEmpty() ? rules(zipFile, PROGUARD_RULES_DIR) : r8Rules;
                for (ZipEntry entry : rules) {
                    String fileName = entry.getName().substring(entry.getName().lastIndexOf('/') + 1);
                    Path target = targetDir.resolve("jar-" + (index++) + "-" + fileName);
                    try (InputStream in = zipFile.getInputStream(entry)) {
                        Files.copy(in, target);
                    }
                    result.add(target);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read the ProGuard rules of " + jar, e);
            }
        }
        return result;
    }

    private static List<? extends ZipEntry> rules(ZipFile zipFile, String dir) {
        return zipFile.stream()
                .filter(entry -> !entry.isDirectory())
                .filter(entry -> entry.getName().startsWith(dir))
                .filter(entry -> entry.getName().indexOf('/', dir.length()) < 0)
                .sorted(Comparator.comparing(ZipEntry::getName))
                .toList();
    }

}
