package _dev.test;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

// A fake aapt2, a shell script speaking the protocol of 'aapt2 daemon': no download, no Android SDK
@DisabledOnOs(OS.WINDOWS)
class Aapt2DaemonTest {

    // Prints Ready, then for each command (one argument per line, ended by an empty line) appends it to the log
    // file, and fails if an argument contains 'bad', writing the messages to stderr, then Error, then Done
    private static final String FAKE_AAPT2 = """
            #!/bin/sh
            [ "$1" = daemon ] || exit 3
            echo Ready
            log="$(dirname "$0")/commands.log"
            while true; do
              args=""
              while IFS= read -r line; do
                [ -z "$line" ] && break
                args="$args $line"
              done || exit 0
              [ -z "$args" ] && continue
              case "$args" in
                " quit") echo "Exiting daemon"; exit 0 ;;
              esac
              sleep 0.2
              echo "$$:$args" >> "$log"
              case "$args" in
                *bad*) echo "res/values/bad.xml: error: xml parser error." >&2; echo Error >&2 ;;
              esac
              echo Done >&2
            done
            """;

    @TempDir
    Path tempDir;

    @AfterEach
    void stopDaemons() throws Exception {
        Internals.invokeStatic("Aapt2Daemons", "stopAll");
    }

    @Test
    void run_sequentialCommands_shareOneDaemon() throws Exception {
        Path aapt2 = fakeAapt2(FAKE_AAPT2);

        assertTrue(run(aapt2, "compile", "--dir", "res", "-o", "a.zip"));
        assertTrue(run(aapt2, "link", "-o", "b.ap_"));

        List<String> commands = Files.readAllLines(tempDir.resolve("commands.log"));
        assertEquals(2, commands.size(), commands.toString());
        assertTrue(commands.get(0).endsWith(" compile --dir res -o a.zip"), commands.get(0));
        assertEquals(pid(commands.get(0)), pid(commands.get(1)), "one daemon");
    }

    @Test
    void run_failingCommand_throwsWithTheMessagesOfAapt2_andTheDaemonServesTheNextOne() throws Exception {
        Path aapt2 = fakeAapt2(FAKE_AAPT2);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> run(aapt2, "compile", "--dir", "bad-res", "-o", "a.zip"));
        assertEquals("aapt2 compile failed:\nres/values/bad.xml: error: xml parser error.", error.getMessage());
        assertTrue(run(aapt2, "compile", "--dir", "res", "-o", "a.zip"));
    }

    @Test
    void run_concurrentCommands_runInSeveralDaemons_andAllSucceed() throws Exception {
        Path aapt2 = fakeAapt2(FAKE_AAPT2);
        int threads = 4;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads * 2; i++) {
                String output = "out-" + i + ".zip";
                results.add(executor.submit(() -> {
                    start.await();
                    return run(aapt2, "compile", "--dir", "res", "-o", output);
                }));
            }
            start.countDown();
            for (Future<Boolean> result : results) {
                assertTrue(result.get(60, TimeUnit.SECONDS));
            }
        } finally {
            executor.shutdownNow();
        }
        List<String> commands = Files.readAllLines(tempDir.resolve("commands.log"));
        assertEquals(threads * 2, commands.size());
        long daemons = commands.stream().map(Aapt2DaemonTest::pid).distinct().count();
        assertTrue(daemons > 1 && daemons <= threads, "daemons: " + daemons);
    }

    @Test
    void run_noDaemon_returnsFalse_forTheCallerToRunAProcess() throws Exception {
        Path aapt2 = fakeAapt2("#!/bin/sh\necho 'Unknown command daemon' >&2\nexit 1\n");

        assertFalse(run(aapt2, "compile", "--dir", "res", "-o", "a.zip"));
        assertFalse(run(aapt2, "link", "-o", "b.ap_"));  // no new attempt
    }

    @Test
    void stopAll_leavesNoDaemonRunning() throws Exception {
        Path aapt2 = fakeAapt2(FAKE_AAPT2);
        assertTrue(run(aapt2, "compile", "--dir", "res", "-o", "a.zip"));
        long pid = Long.parseLong(pid(Files.readAllLines(tempDir.resolve("commands.log")).get(0)));
        assertTrue(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));

        Internals.invokeStatic("Aapt2Daemons", "stopAll");

        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    private Path fakeAapt2(String script) throws Exception {
        Path file = Files.writeString(tempDir.resolve("aapt2"), script);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        return file;
    }

    private static boolean run(Path aapt2, String... args) throws Exception {
        return (Boolean) Internals.invokeStatic("Aapt2Daemons", "run", aapt2, List.of(args), "aapt2 " + args[0]);
    }

    private static String pid(String logLine) {
        return logLine.substring(0, logLine.indexOf(':'));
    }

}
