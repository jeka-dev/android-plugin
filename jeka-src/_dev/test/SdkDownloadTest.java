package _dev.test;

import com.sun.net.httpserver.HttpServer;
import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.plugins.android.JkAndroidSdk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class SdkDownloadTest {

    private static final String PACKAGE = "platforms;android-99";

    @TempDir
    Path tempDir;

    // The modules of a parallel build ask for the same package at the same time, on an empty cache
    @Test
    void downloadPackage_concurrently_downloadsOnce_andAllSucceed() throws Exception {
        byte[] zip = zip("android-99/android.jar", "fake android.jar");
        Path zipFile = Files.write(tempDir.resolve("package.zip"), zip);
        String sha1 = JkPathFile.of(zipFile).getChecksum("SHA-1");
        String index = "<repository><remotePackage path=\"" + PACKAGE + "\"><channelRef ref=\"channel-0\"/>"
                + "<archives><archive><complete><size>" + zip.length + "</size><checksum>" + sha1
                + "</checksum><url>package.zip</url></complete></archive></archives></remotePackage></repository>";
        AtomicInteger packageDownloads = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.createContext("/index.xml", exchange -> respond(exchange, index.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/package.zip", exchange -> {
            packageDownloads.incrementAndGet();
            sleep(300);  // widens the window where the other threads would download it too
            respond(exchange, zip);
        });
        server.start();
        String indexUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/index.xml";
        // In the cache, as the package extracted there is moved atomically to the target: same file system
        Path testDir = JkAndroidSdk.getCacheDir().resolve("test-" + System.nanoTime());
        Path target = testDir.resolve("platforms/android-99");
        JkAndroidSdk sdk = JkAndroidSdk.ofDownloaded(true);
        int threads = 6;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    Internals.invoke(sdk, "downloadPackage", indexUrl, PACKAGE, "android.jar", target);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(60, TimeUnit.SECONDS);  // rethrows the failure of a thread
            }
        } finally {
            executor.shutdownNow();
            server.stop(0);
            ((ExecutorService) server.getExecutor()).shutdownNow();
        }
        try {
            assertEquals("fake android.jar", Files.readString(target.resolve("android.jar")));
            assertEquals(1, packageDownloads.get());
        } finally {
            JkPathTree.of(testDir).deleteRoot();
            JkPathTree.of(JkAndroidSdk.getCacheDir().resolve(".locks")).andMatching("android-99-*.lock").deleteContent();
        }
    }

    private static byte[] zip(String entry, String content) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(entry));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, byte[] body) throws java.io.IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

}
