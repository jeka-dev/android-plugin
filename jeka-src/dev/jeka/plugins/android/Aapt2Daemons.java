package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs aapt2 commands in long-lived <code>aapt2 daemon</code> processes, as the Android Gradle plugin does, instead
 * of starting a process per command.
 * <p>
 * Each executable has a pool of daemons, created on demand: one per thread running aapt2 at the same time (the
 * modules of a parallel build), bounded by the number of processors. A daemon runs one command at a time. They are
 * stopped when the JVM exits; if the JVM is killed, they stop when their standard input closes.
 * <p>
 * Protocol of the daemon: it prints <i>Ready</i> on its standard output once started; it reads a command as one
 * argument per line, ended by an empty line; it writes the messages of the command to its standard error, then
 * <i>Error</i> if the command failed, then <i>Done</i>.
 */
final class Aapt2Daemons {

    static final String DISABLE_PROPERTY = "jeka.android.aapt2.daemon";

    private static final Map<Path, Pool> POOLS = new ConcurrentHashMap<>();

    private static final AtomicInteger STARTED = new AtomicInteger();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(Aapt2Daemons::stopAll, "aapt2-daemons-shutdown"));
    }

    private Aapt2Daemons() {
    }

    /**
     * Runs the aapt2 command in a daemon of the executable. Returns <code>false</code> if it could not, as no daemon
     * can start or the daemon stopped during the command: the caller runs the command in its own process instead.
     *
     * @throws IllegalStateException if the command failed, with the messages of aapt2.
     */
    static boolean run(Path executable, List<String> args, String description) {
        if ("false".equals(System.getProperty(DISABLE_PROPERTY))
                || args.stream().anyMatch(arg -> arg.isEmpty() || arg.contains("\n") || arg.contains("\r"))) {
            return false;
        }
        Pool pool = POOLS.computeIfAbsent(executable, Pool::new);
        Daemon daemon = pool.acquire();
        if (daemon == null) {
            return false;
        }
        Result result;
        try {
            result = daemon.run(args);
        } catch (IOException e) {
            JkLog.verbose("The aapt2 daemon stopped (%s): %s runs in its own process.", e.getMessage(),
                    description);
            pool.discard(daemon);
            return false;
        }
        pool.release(daemon);
        if (!result.success) {
            throw new IllegalStateException(description.trim() + " failed:\n" + result.output);
        }
        if (!result.output.isEmpty()) {
            JkLog.verbose(result.output);
        }
        return true;
    }

    /**
     * Returns the number of daemons started by this JVM.
     */
    static int startedCount() {
        return STARTED.get();
    }

    /**
     * Stops all the daemons. They start again on demand.
     */
    static void stopAll() {
        List<Pool> pools = new ArrayList<>(POOLS.values());
        POOLS.clear();
        pools.forEach(Pool::stop);
    }

    private record Result(boolean success, String output) {
    }

    private static final class Pool {

        private final Path executable;

        private final int max = Math.max(1, Runtime.getRuntime().availableProcessors());

        private final Deque<Daemon> idle = new ArrayDeque<>();

        private final List<Daemon> all = new ArrayList<>();

        private boolean disabled;

        Pool(Path executable) {
            this.executable = executable;
        }

        // Returns null if no daemon can start
        Daemon acquire() {
            synchronized (this) {
                while (true) {
                    if (disabled) {
                        return null;
                    }
                    if (!idle.isEmpty()) {
                        return idle.pop();
                    }
                    if (all.size() < max) {
                        break;
                    }
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                all.add(null);  // reserves the slot while starting
            }
            Daemon daemon = Daemon.start(executable);
            synchronized (this) {
                all.remove(null);
                if (daemon == null) {
                    disabled = true;
                    notifyAll();
                    return null;
                }
                all.add(daemon);
                return daemon;
            }
        }

        synchronized void release(Daemon daemon) {
            idle.push(daemon);
            notifyAll();
        }

        void discard(Daemon daemon) {
            synchronized (this) {
                all.remove(daemon);
                notifyAll();
            }
            daemon.stop();
        }

        void stop() {
            List<Daemon> daemons;
            synchronized (this) {
                daemons = new ArrayList<>(all);
                all.clear();
                idle.clear();
                disabled = true;
                notifyAll();
            }
            daemons.stream().filter(java.util.Objects::nonNull).forEach(Daemon::stop);
        }

    }

    private static final class Daemon {

        private final Process process;

        private final Writer input;

        private final BufferedReader errors;

        private final StringBuffer stdout;

        private Daemon(Process process, StringBuffer stdout) {
            this.process = process;
            this.input = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
            this.errors = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8));
            this.stdout = stdout;
        }

        // Returns null if the daemon can't start
        static Daemon start(Path executable) {
            Process process;
            try {
                process = new ProcessBuilder(executable.toString(), "daemon").start();
            } catch (IOException e) {
                JkLog.verbose("Cannot start the aapt2 daemon (%s): aapt2 runs in a process per command.",
                        e.getMessage());
                return null;
            }
            try {
                BufferedReader out = new BufferedReader(new InputStreamReader(process.getInputStream(),
                        StandardCharsets.UTF_8));
                String first = out.readLine();
                if (!"Ready".equals(first)) {
                    JkLog.verbose("The aapt2 daemon didn't start (it printed %s): aapt2 runs in a process per "
                            + "command.", first);
                    process.destroyForcibly();
                    return null;
                }
                // The commands may print on the standard output too: read it, so that the daemon never blocks
                StringBuffer stdout = new StringBuffer();
                Thread reader = new Thread(() -> {
                    try {
                        for (String line = out.readLine(); line != null; line = out.readLine()) {
                            stdout.append(line).append('\n');
                        }
                    } catch (IOException e) {
                        // The daemon stopped
                    }
                }, "aapt2-daemon-stdout");
                reader.setDaemon(true);
                reader.start();
                JkLog.verbose("Started aapt2 daemon %s (pid %s).", STARTED.incrementAndGet(), process.pid());
                return new Daemon(process, stdout);
            } catch (IOException e) {
                JkLog.verbose("Cannot start the aapt2 daemon (%s): aapt2 runs in a process per command.",
                        e.getMessage());
                process.destroyForcibly();
                return null;
            }
        }

        Result run(List<String> args) throws IOException {
            if (JkLog.isVerbose()) {
                JkLog.verbose("aapt2 daemon > aapt2 %s", String.join(" ", args));
            }
            StringBuilder command = new StringBuilder();
            args.forEach(arg -> command.append(arg).append('\n'));
            command.append('\n');
            input.write(command.toString());
            input.flush();
            List<String> messages = new ArrayList<>();
            boolean error = false;
            for (String line = errors.readLine(); ; line = errors.readLine()) {
                if (line == null) {
                    throw new IOException("its error stream closed, exit code "
                            + (process.isAlive() ? "unknown" : process.exitValue()));
                }
                if (line.equals("Done")) {
                    break;
                }
                if (line.equals("Error")) {
                    error = true;
                } else {
                    messages.add(line);
                }
            }
            String output = Tools.join(takeStdout(), String.join("\n", messages).trim());
            return new Result(!error, output);
        }

        private String takeStdout() {
            synchronized (stdout) {
                String result = stdout.toString().trim();
                stdout.setLength(0);
                return result;
            }
        }

        void stop() {
            try {
                input.write("quit\n\n");
                input.flush();
                input.close();
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (IOException e) {
                process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }

    }

}
