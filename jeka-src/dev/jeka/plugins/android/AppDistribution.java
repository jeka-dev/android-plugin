package dev.jeka.plugins.android;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Sends an APK to testers with Firebase App Distribution, through its
 * <a href="https://firebase.google.com/docs/reference/app-distribution/rest">REST API</a>: no Firebase CLI needed.
 */
final class AppDistribution {

    static final String API_URL = "https://firebaseappdistribution.googleapis.com";

    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";

    private static final String SCOPE = "https://www.googleapis.com/auth/cloud-platform";

    // The app id holds the project number: 1:<project number>:android:<hash>
    private static final Pattern APP_ID = Pattern.compile("\\d+:(\\d+):android:[0-9a-f]+");

    private static final int MAX_POLL_FAILURES = 3;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();

    private final String apiUrl;

    private final Path credentialsFile;

    private final Duration pollInterval;

    private final Duration processingTimeout;

    private String token;

    AppDistribution(String apiUrl, Path credentialsFile, Duration pollInterval, Duration processingTimeout) {
        this.apiUrl = apiUrl;
        this.credentialsFile = credentialsFile;
        this.pollInterval = pollInterval;
        this.processingTimeout = processingTimeout;
    }

    static AppDistribution of(Path credentialsFile) {
        return new AppDistribution(API_URL, credentialsFile, Duration.ofSeconds(2), Duration.ofMinutes(10));
    }

    /**
     * A release in Firebase.
     *
     * @param unmodified   The same APK was already uploaded: Firebase kept its release.
     * @param testingUri   Where the testers who were given access install the release.
     */
    record Release(String name, boolean unmodified, String displayVersion, String buildVersion, String testingUri,
                   String consoleUri) {
    }

    /**
     * Uploads the APK, waits until Firebase has processed it, sets its release notes if any, and gives access to
     * the testers and groups, which Firebase notifies.
     */
    Release distribute(String appId, Path apk, String releaseNotes, List<String> testers, List<String> groups) {
        Matcher matcher = APP_ID.matcher(appId);
        if (!matcher.matches()) {
            throw new IllegalStateException("'" + appId + "' is not the id of an Android app in Firebase: it looks "
                    + "like 1:1234567890:android:0a1b2c3d4e5f67890, and is shown in the settings of the Firebase "
                    + "project.");
        }
        token = fetchToken();
        Release release = upload("projects/" + matcher.group(1) + "/apps/" + appId, apk);
        if (releaseNotes != null && !releaseNotes.isBlank()) {
            String body = "{\"name\": " + JsonReader.quote(release.name()) + ", \"releaseNotes\": {\"text\": "
                    + JsonReader.quote(releaseNotes) + "}}";
            send("Setting the release notes", json("/v1/" + release.name() + "?updateMask=releaseNotes.text")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(body)));
        }
        if (!testers.isEmpty() || !groups.isEmpty()) {
            String body = "{\"testerEmails\": " + array(testers) + ", \"groupAliases\": " + array(groups) + "}";
            send("Giving access to the testers", json("/v1/" + release.name() + ":distribute")
                    .POST(HttpRequest.BodyPublishers.ofString(body)));
        }
        return release;
    }

    private Release upload(String app, Path apk) {
        HttpRequest.Builder request;
        try {
            request = request("/upload/v1/" + app + "/releases:upload")
                    .timeout(Duration.ofMinutes(30))
                    .header("Content-Type", "application/octet-stream")
                    .header("X-Goog-Upload-Protocol", "raw")
                    .header("X-Goog-Upload-File-Name",
                            apk.getFileName().toString().replaceAll("[^\\w.-]", "_"))
                    .POST(HttpRequest.BodyPublishers.ofFile(apk));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Object> operation = send("Uploading " + apk.getFileName(), request);
        Instant end = Instant.now().plus(processingTimeout);
        int failures = 0;
        while (!Boolean.TRUE.equals(operation.get("done"))) {
            if (Instant.now().isAfter(end)) {
                throw new IllegalStateException("Firebase has not finished processing " + apk.getFileName()
                        + " after " + processingTimeout.toSeconds() + " seconds. Run the command again: the same "
                        + "APK gives the same release.");
            }
            sleep(pollInterval);
            try {
                operation = send("Waiting for the processing of " + apk.getFileName(),
                        request("/v1/" + text(operation, "name")).GET());
                failures = 0;
            } catch (TransientException e) {
                if (++failures >= MAX_POLL_FAILURES) {
                    throw e;
                }
            }
        }
        if (operation.get("error") instanceof Map<?, ?> error) {
            throw new IllegalStateException("Firebase rejected " + apk.getFileName() + ": " + error.get("message"));
        }
        if (!(operation.get("response") instanceof Map<?, ?> response)
                || !(response.get("release") instanceof Map<?, ?> release)) {
            throw new IllegalStateException("Unexpected answer of Firebase: no release for " + apk.getFileName());
        }
        return new Release(text(release, "name"), "RELEASE_UNMODIFIED".equals(response.get("result")),
                (String) release.get("displayVersion"), (String) release.get("buildVersion"),
                (String) release.get("testingUri"), (String) release.get("firebaseConsoleUri"));
    }

    // ------------------------------------ Authentication ------------------------------------------

    // See https://developers.google.com/identity/protocols/oauth2/service-account (HTTP/REST)
    private String fetchToken() {
        String email;
        String tokenUrl;
        String assertion;
        try {
            Map<String, Object> key = JsonReader.readObject(Files.readString(credentialsFile));
            if (!"service_account".equals(key.get("type"))) {
                throw new IllegalArgumentException("its type is not 'service_account'");
            }
            email = text(key, "client_email");
            tokenUrl = key.get("token_uri") instanceof String uri ? uri : TOKEN_URL;
            long now = Instant.now().getEpochSecond();
            String unsigned = base64("{\"alg\":\"RS256\",\"typ\":\"JWT\"}") + "." + base64("{\"iss\":"
                    + JsonReader.quote(email) + ",\"scope\":\"" + SCOPE + "\",\"aud\":" + JsonReader.quote(tokenUrl)
                    + ",\"iat\":" + now + ",\"exp\":" + (now + 3600) + "}");
            assertion = unsigned + "." + sign(unsigned, text(key, "private_key"));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the service account key " + credentialsFile, e);
        } catch (IllegalArgumentException | IllegalStateException | GeneralSecurityException e) {
            throw new IllegalStateException(credentialsFile + " is not the JSON key of a service account: "
                    + e.getMessage(), e);
        }
        String body = "grant_type=" + encode("urn:ietf:params:oauth:grant-type:jwt-bearer") + "&assertion="
                + encode(assertion);
        Map<String, Object> answer = send("Signing in as " + email, HttpRequest.newBuilder(URI.create(tokenUrl))
                .timeout(Duration.ofMinutes(1))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
        return text(answer, "access_token");
    }

    private static String sign(String text, String pem) throws GeneralSecurityException {
        String base64 = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64))));
        signature.update(text.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
    }

    private static String base64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    // ---------------------------------------- HTTP ------------------------------------------------

    /** A network failure or an error of the server: worth trying again. */
    private static final class TransientException extends IllegalStateException {

        TransientException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(apiUrl + path))
                .timeout(Duration.ofMinutes(1))
                .header("Authorization", "Bearer " + token);
    }

    private HttpRequest.Builder json(String path) {
        return request(path).header("Content-Type", "application/json");
    }

    // The action, as 'Uploading app.apk', starts the message of the exceptions
    private Map<String, Object> send(String action, HttpRequest.Builder request) {
        HttpResponse<String> response;
        try {
            response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new TransientException(action + " failed: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(action + " was interrupted", e);
        }
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return response.body().isBlank() ? Map.of() : JsonReader.readObject(response.body());
        }
        String message = action + " failed (HTTP " + status + "): " + errorMessage(response.body()) + hint(status);
        if (status >= 500 || status == 429) {
            throw new TransientException(message, null);
        }
        throw new IllegalStateException(message);
    }

    // {"error": {"message": ...}} for the API, {"error": ..., "error_description": ...} for the sign-in
    private static String errorMessage(String body) {
        try {
            Map<String, Object> answer = JsonReader.readObject(body);
            if (answer.get("error") instanceof Map<?, ?> error && error.get("message") instanceof String message) {
                return message;
            }
            if (answer.get("error_description") instanceof String description) {
                return description;
            }
        } catch (IllegalArgumentException e) {
            // Not JSON, as an HTML page of a proxy
        }
        return body.length() > 300 ? body.substring(0, 300) + "..." : body;
    }

    private static String hint(int status) {
        return switch (status) {
            case 403 -> "\nCheck that the service account has the role 'Firebase App Distribution Admin' in this "
                    + "Firebase project.";
            case 404 -> "\nCheck the app id, the aliases of the groups, and that App Distribution has been opened "
                    + "once for this app in the Firebase console.";
            default -> "";
        };
    }

    // --------------------------------------- Helpers ----------------------------------------------

    private static String text(Map<?, ?> map, String key) {
        if (map.get(key) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new IllegalStateException("'" + key + "' is missing");
    }

    private static String array(List<String> items) {
        return items.stream().map(JsonReader::quote).collect(Collectors.joining(", ", "[", "]"));
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }

}
