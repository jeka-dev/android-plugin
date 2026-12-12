package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Creates and runs headless emulators. Their virtual devices (AVDs) are kept in the JeKa cache, apart from those
 * of Android Studio.
 */
final class Emulators {

    private static final int FIRST_PORT = 5554;

    private static final int LAST_PORT = 5682;

    private final JkAndroidSdk sdk;

    private final Adb adb;

    Emulators(JkAndroidSdk sdk, Adb adb) {
        this.sdk = sdk;
        this.adb = adb;
    }

    static Path avdHome() {
        return JkLocator.getCacheDir().resolve("android").resolve("avd");
    }

    static String avdName(int api, String tag, String abi) {
        return "jeka-api" + api + "-" + tag + "-" + abi;
    }

    /**
     * Writes the virtual device for the specified system image, unless it exists.
     */
    Path createAvd(int api, String tag, String abi) {
        Path systemImage = sdk.getSystemImage(api, tag, abi);
        String name = avdName(api, tag, abi);
        Path avdDir = avdHome().resolve(name + ".avd");
        if (Files.isRegularFile(avdDir.resolve("config.ini"))) {
            return avdDir;
        }
        JkUtilsPath.createDirectories(avdDir);
        String sysDir = sdk.getRootDir().relativize(systemImage).toString().replace('\\', '/') + "/";
        String config = String.join("\n",
                "avd.ini.encoding=UTF-8",
                "AvdId=" + name,
                "avd.ini.displayname=" + name,
                "image.sysdir.1=" + sysDir,
                "tag.id=" + tag,
                "abi.type=" + abi,
                "hw.cpu.arch=" + ("arm64-v8a".equals(abi) ? "arm64" : "x86_64"),
                "hw.cpu.ncore=4",
                "hw.ramSize=2048",
                "disk.dataPartition.size=6G",
                "hw.lcd.width=1080",
                "hw.lcd.height=2400",
                "hw.lcd.density=420",
                "hw.keyboard=yes",
                "hw.gpu.enabled=yes",
                "hw.gpu.mode=swiftshader_indirect",
                "PlayStore.enabled=false",
                "");
        try {
            Files.writeString(avdDir.resolve("config.ini"), config);
            Files.writeString(avdHome().resolve(name + ".ini"), String.join("\n",
                    "avd.ini.encoding=UTF-8",
                    "path=" + avdDir.toAbsolutePath(),
                    "target=android-" + api,
                    ""));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        JkLog.info("Virtual device %s created in %s", name, avdDir);
        return avdDir;
    }

    /**
     * Starts a headless emulator of the specified system image, waits until it has booted, and returns its serial.
     * The emulator keeps running after JeKa exits; its output goes to a log file in the AVD directory.
     */
    String start(int api, String tag, String abi, int bootTimeoutSeconds) {
        Path emulator = sdk.getEmulator();
        Path avdDir = createAvd(api, tag, abi);
        String name = avdName(api, tag, abi);
        int port = freePort();
        String serial = "emulator-" + port;
        Path log = avdDir.resolve("emulator.log");
        ProcessBuilder builder = new ProcessBuilder(emulator.toString(), "-avd", name, "-port",
                Integer.toString(port), "-no-window", "-no-audio", "-no-boot-anim", "-gpu", "swiftshader_indirect",
                "-no-snapshot-save")
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().put("ANDROID_AVD_HOME", avdHome().toAbsolutePath().toString());
        builder.environment().put("ANDROID_SDK_ROOT", sdk.getRootDir().toAbsolutePath().toString());
        builder.environment().put("ANDROID_HOME", sdk.getRootDir().toAbsolutePath().toString());
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot start " + emulator, e);
        }
        JkLog.info("Emulator %s starting on %s, logs in %s", name, serial, log);
        long deadline = System.currentTimeMillis() + bootTimeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("The emulator stopped (exit code " + process.exitValue() + "):\n"
                        + tail(log));
            }
            if (adb.isBooted(serial)) {
                return serial;
            }
            sleep(2000);
        }
        process.destroy();
        throw new IllegalStateException("The emulator did not boot within " + bootTimeoutSeconds + " seconds:\n"
                + tail(log));
    }

    private int freePort() {
        Set<String> serials = adb.devices().stream().map(Adb.Device::serial).collect(Collectors.toSet());
        for (int port = FIRST_PORT; port <= LAST_PORT; port += 2) {
            if (!serials.contains("emulator-" + port)) {
                return port;
            }
        }
        throw new IllegalStateException("No free port for a new emulator.");
    }

    private static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 20), lines.size()));
        } catch (IOException e) {
            return "";
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

}
