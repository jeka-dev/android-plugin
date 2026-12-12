package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.system.JkProcResult;
import dev.jeka.core.api.system.JkProcess;
import dev.jeka.core.api.utils.JkUtilsString;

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
        if (!JkUtilsString.isBlank(requested)) {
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

    void install(String serial, Path apk) {
        String output = run(List.of("-s", serial, "install", "-r", "-t", apk.toString()), "adb install");
        if (!output.contains("Success")) {
            throw new IllegalStateException("adb install failed:\n" + output);
        }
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
