package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.file.JkZipTree;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.io.UncheckedIOException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * File operations throwing unchecked exceptions. JeKa 0.12 made its <code>JkUtils*</code> classes internal: plugins
 * can't use them anymore.
 */
final class AndroidFiles {

    private AndroidFiles() {
    }

    static void createDirectories(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void deleteIfExists(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Deletes the file, or the directory and its content, if it exists. Errors are ignored when
     * <code>ignoreDeleteError</code> is true.
     */
    static void deleteQuietly(Path path, boolean ignoreDeleteError) {
        try {
            if (Files.isDirectory(path)) {
                JkPathTree.of(path).deleteRoot();
            } else {
                Files.deleteIfExists(path);
            }
        } catch (IOException | RuntimeException e) {
            if (!ignoreDeleteError) {
                throw e instanceof IOException ? new UncheckedIOException((IOException) e) : (RuntimeException) e;
            }
        }
    }

    static void copy(Path source, Path target, CopyOption... options) {
        try {
            Files.copy(source, target, options);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Downloads the content of the URL into the file, following redirects and the proxy settings of the JVM. Fails
     * if the server doesn't answer 200. JeKa 0.12 made its HTTP client internal.
     */
    static void download(String url, Path file) {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(ProxySelector.getDefault())
                .build();
        try {
            HttpResponse<Path> response = client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                    HttpResponse.BodyHandlers.ofFile(file));
            if (response.statusCode() != 200) {
                throw new UncheckedIOException(new IOException("Can't download " + url + ": HTTP status "
                        + response.statusCode()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Can't download " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Download interrupted: " + url, e);
        }
    }

    static void unzip(Path zipFile, Path targetDir) {
        try (JkZipTree zipTree = JkZipTree.of(zipFile)) {
            zipTree.copyTo(targetDir);
        }
    }

}
