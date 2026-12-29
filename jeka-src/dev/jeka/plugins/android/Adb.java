package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.system.JkProcResult;
import dev.jeka.core.api.system.JkProcess;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Drives devices and emulators with adb.
 */
final class Adb {

    private final Path executable;

    Adb(Path executable) {
        this.executable = executable;
    }

    record Device(String serial, String state, String model) {

        boolean isOnline() {
            return "device".equals(state);
        }
    }

    /**
     * Returns the devices and emulators known by adb, online or not.
     */
    List<Device> devices() {
        return parseDevices(run(List.of("devices", "-l"), "adb devices"));
    }

    static List<Device> parseDevices(String output) {
        List<Device> result = new ArrayList<>();
        for (String line : output.split("\\R")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("List of devices") || line.startsWith("*")) {
                continue;
            }
            String[] tokens = line.split("\\s+");
            if (tokens.length < 2) {
                continue;
            }
            String model = "";
            for (String token : tokens) {
                if (token.startsWith("model:")) {
                    model = token.substring("model:".length());
                }
            }
            result.add(new Device(tokens[0], tokens[1], model));
        }
        return result;
    }

    /**
     * Returns the serial of the device to use: the specified one, or the only online device.
     */
    String selectDevice(String requested) {
        List<Device> devices = devices();
        List<Device> online = devices.stream().filter(Device::isOnline).toList();
        if (!(requested == null || requested.isBlank())) {
            String serial = requested.trim();
            Device device = devices.stream().filter(d -> d.serial.equals(serial)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Device '" + serial + "' not found. "
                            + describe(devices)));
            if (!device.isOnline()) {
                throw new IllegalStateException("Device '" + serial + "' is " + device.state + ", not ready.");
            }
            return serial;
        }
        if (online.isEmpty()) {
            throw new IllegalStateException("No device connected. Start an emulator or connect a device with USB "
                    + "debugging enabled, then check with 'jeka android: devices'. " + describe(devices));
        }
        if (online.size() > 1) {
            throw new IllegalStateException("Several devices are connected: choose one with "
                    + "'-D@android.device=<serial>'. " + describe(devices));
        }
        return online.get(0).serial;
    }

    private static String describe(List<Device> devices) {
        if (devices.isEmpty()) {
            return "adb lists no device.";
        }
        StringBuilder sb = new StringBuilder("Devices:");
        devices.forEach(d -> sb.append("\n  ").append(d.serial).append(" ").append(d.state)
                .append(d.model.isEmpty() ? "" : " " + d.model));
        return sb.toString();
    }

    /**
     * Returns true if the device is online and has finished booting.
     */
    boolean isBooted(String serial) {
        JkProcResult result = process(List.of("-s", serial, "shell", "getprop", "sys.boot_completed")).exec();
        return result.getExitCode() == 0 && "1".equals(new String(result.getStdout()).trim());
    }

    /**
     * Runs a shell command on the device, and returns its output, empty if it fails.
     */
    String tryShell(String serial, String... command) {
        List<String> args = new ArrayList<>(List.of("-s", serial, "shell"));
        args.addAll(List.of(command));
        JkProcResult result = process(args).exec();
        return result.getExitCode() == 0 ? new String(result.getStdout()).trim() : "";
    }

    /**
     * Returns the serial of the running emulator of the specified virtual device, or <code>null</code>.
     */
    String runningEmulator(String avdName) {
        for (Device device : devices()) {
            if (device.serial.startsWith("emulator-")) {
                JkProcResult result = process(List.of("-s", device.serial, "emu", "avd", "name")).exec();
                if (new String(result.getStdout()).lines().map(String::trim).anyMatch(avdName::equals)) {
                    return device.serial;
                }
            }
        }
        return null;
    }

    /**
     * Stops an emulator, and waits until it is gone: its virtual device can then be started again.
     */
    void killEmulator(String serial) {
        run(List.of("-s", serial, "emu", "kill"), "adb emu kill");
        for (int i = 0; i < 60 && devices().stream().anyMatch(device -> device.serial.equals(serial)); i++) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    void install(String serial, Path apk) {
        JkProcResult result = process(List.of("-s", serial, "install", "-r", "-t", apk.toString())).exec();
        String output = Tools.join(new String(result.getStdout()).trim(), new String(result.getStderr()).trim());
        if (result.getExitCode() == 0 && output.contains("Success")) {
            return;
        }
        if (output.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) {
            throw new IllegalStateException("The app installed on " + serial + " is signed with another key (e.g. "
                    + "a release build replaced by a debug one). Uninstall it first, losing its data: "
                    + "'jeka android: uninstall'.\n" + output);
        }
        throw new IllegalStateException("adb install failed (exit code " + result.getExitCode() + "):\n" + output);
    }

    /**
     * Uninstalls the specified app, returns <code>false</code> if it was not installed.
     */
    boolean uninstall(String serial, String applicationId) {
        JkProcResult result = process(List.of("-s", serial, "uninstall", applicationId)).exec();
        String output = Tools.join(new String(result.getStdout()).trim(), new String(result.getStderr()).trim());
        if (output.contains("Success")) {
            return true;
        }
        if (output.contains("DELETE_FAILED_INTERNAL_ERROR") || output.contains("Unknown package")
                || output.contains("not installed")) {
            return false;
        }
        throw new IllegalStateException("adb uninstall failed (exit code " + result.getExitCode() + "):\n" + output);
    }

    void start(String serial, String applicationId, String activity) {
        String output = shell(serial, "am", "start", "-W", "-n", applicationId + "/" + activity);
        if (output.contains("Error")) {
            throw new IllegalStateException("Cannot start " + applicationId + "/" + activity + ":\n" + output);
        }
    }

    /**
     * Starts an activity with a string extra in a new process (the app is stopped first, so that a running instance
     * doesn't ignore the extra), and waits until it is displayed.
     */
    void start(String serial, String applicationId, String activity, String extraKey, String extraValue) {
        String output = shell(serial, "am", "start", "-S", "-W", "-n", applicationId + "/" + activity,
                "--es", extraKey, extraValue);
        if (output.contains("Error")) {
            throw new IllegalStateException("Cannot start " + applicationId + "/" + activity + ":\n" + output);
        }
    }

    /**
     * Runs instrumented tests, waiting for their end, and returns the raw output of 'am instrument -r'.
     */
    String instrument(String serial, String testApplicationId, String runner, String testClass,
                      boolean noAnimations) {
        List<String> args = new ArrayList<>(List.of("-s", serial, "shell", "am", "instrument", "-w", "-r"));
        // Window and transition animations off during the tests, as animationsDisabled in Gradle
        if (noAnimations) {
            args.add("--no-window-animation");
        }
        if (testClass != null) {
            args.addAll(List.of("-e", "class", testClass));
        }
        args.add(testApplicationId + "/" + runner);
        JkProcResult result = process(args).exec();
        return new String(result.getStdout(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Shows a fixed status bar (clock, battery, network, no notification), so that screenshots are reproducible,
     * or restores the normal one.
     */
    void demoMode(String serial, boolean enabled) {
        if (!enabled) {
            process(List.of("-s", serial, "shell", "am", "broadcast", "-a", "com.android.systemui.demo",
                    "-e", "command", "exit")).exec();
            return;
        }
        process(List.of("-s", serial, "shell", "settings", "put", "global", "sysui_demo_allowed", "1")).exec();
        List<List<String>> commands = List.of(
                List.of("-e", "command", "enter"),
                List.of("-e", "command", "clock", "-e", "hhmm", "1200"),
                List.of("-e", "command", "battery", "-e", "level", "100", "-e", "plugged", "false"),
                List.of("-e", "command", "network", "-e", "wifi", "show", "-e", "level", "4"),
                List.of("-e", "command", "network", "-e", "mobile", "show", "-e", "datatype", "none", "-e", "level", "4"),
                List.of("-e", "command", "notifications", "-e", "visible", "false"));
        for (List<String> command : commands) {
            List<String> args = new ArrayList<>(List.of("-s", serial, "shell", "am", "broadcast", "-a",
                    "com.android.systemui.demo"));
            args.addAll(command);
            process(args).exec();
        }
    }

    void stop(String serial, String applicationId) {
        shell(serial, "am", "force-stop", applicationId);
    }

    /**
     * Returns the process id of the running app, or <code>null</code> if it is not running.
     */
    String pid(String serial, String applicationId) {
        JkProcResult result = process(List.of("-s", serial, "shell", "pidof", applicationId)).exec();
        String output = new String(result.getStdout()).trim();
        return result.getExitCode() == 0 && !output.isEmpty() ? output.split("\\s+")[0] : null;
    }

    /**
     * Returns the last lines of the device log, of the specified process only if pid is not null.
     */
    String logcat(String serial, String pid, int lines) {
        List<String> args = new ArrayList<>(List.of("-s", serial, "logcat", "-d", "-v", "threadtime",
                "-t", Integer.toString(lines)));
        if (pid != null) {
            args.add("--pid=" + pid);
        }
        return run(args, "adb logcat");
    }

    byte[] screenshot(String serial) {
        JkProcResult result = process(List.of("-s", serial, "exec-out", "screencap", "-p")).exec();
        if (result.getExitCode() != 0 || result.getStdout().length == 0) {
            throw new IllegalStateException("adb screencap failed (exit code " + result.getExitCode() + "):\n"
                    + new String(result.getStderr()).trim());
        }
        return result.getStdout();
    }

    /**
     * Returns the hierarchy of the views on the screen, as written by uiautomator.
     */
    String uiDump(String serial) {
        String remote = "/sdcard/jeka-ui-dump.xml";
        String output = shell(serial, "uiautomator", "dump", remote);
        if (!output.contains("dumped to")) {
            throw new IllegalStateException("uiautomator dump failed:\n" + output);
        }
        JkProcResult result = process(List.of("-s", serial, "exec-out", "cat", remote)).exec();
        process(List.of("-s", serial, "shell", "rm", "-f", remote)).exec();
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("Cannot read " + remote + ": " + new String(result.getStderr()).trim());
        }
        return new String(result.getStdout(), java.nio.charset.StandardCharsets.UTF_8);
    }

    void tap(String serial, int x, int y) {
        shell(serial, "input", "tap", Integer.toString(x), Integer.toString(y));
    }

    void swipe(String serial, int x1, int y1, int x2, int y2, int durationMs) {
        shell(serial, "input", "swipe", Integer.toString(x1), Integer.toString(y1), Integer.toString(x2),
                Integer.toString(y2), Integer.toString(durationMs));
    }

    void text(String serial, String text) {
        shell(serial, "input", "text", escapeInputText(text));
    }

    void key(String serial, String key) {
        String keyCode = key.trim().toUpperCase(java.util.Locale.ROOT);
        if (!keyCode.matches("\\d+") && !keyCode.startsWith("KEYCODE_")) {
            keyCode = "KEYCODE_" + keyCode;
        }
        shell(serial, "input", "keyevent", keyCode);
    }

    // 'input text' takes %s for spaces, and the text goes through the device shell
    static String escapeInputText(String text) {
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (c == ' ') {
                sb.append("%s");
            } else if ("()<>|;&*\\~\"'`$#?![]{}".indexOf(c) >= 0) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private String shell(String serial, String... command) {
        List<String> args = new ArrayList<>(List.of("-s", serial, "shell"));
        args.addAll(List.of(command));
        return run(args, "adb shell " + command[0]);
    }

    private String run(List<String> args, String description) {
        return Tools.run(process(args), description);
    }

    private JkProcess process(List<String> args) {
        JkLog.verbose("adb %s", String.join(" ", args));
        return JkProcess.of(executable, args.toArray(new String[0]))
                .setFailOnError(false)
                .setLogCommand(false)
                .setLogWithJekaDecorator(false)
                .setCollectStdout(true)
                .setCollectStderr(true);
    }

}
