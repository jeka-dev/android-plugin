package _dev.test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Against a local server that answers as the documentation of Firebase says: nothing is sent to Firebase. */
class AppDistributionTest {

    private static final String APP_ID = "1:1234567890:android:0a1b2c3d4e5f67890";

    private static final String APP = "projects/1234567890/apps/" + APP_ID;

    private static final String RELEASE = APP + "/releases/r1";

    private static final String OPERATION = APP + "/releases/-/operations/op1";

    private record Request(String method, String path, String body, Map<String, List<String>> headers) {

        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                    .map(e -> e.getValue().get(0)).findFirst().orElse(null);
        }
    }

    @TempDir
    Path tempDir;

    private final List<Request> requests = new ArrayList<>();

    private KeyPair keys;

    private HttpServer server;

    private String url;

    private Path credentials;

    private Path apk;

    // Answers of the server, changed by the tests
    private String result = "RELEASE_CREATED";

    private int pollsBeforeDone = 2;

    private int pollStatus = 200;

    private String operationError;

    private int uploadStatus = 200;

    private int distributeStatus = 200;

    private int polls;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        String pem = "-----BEGIN PRIVATE KEY-----\\n" + Base64.getMimeEncoder(64, "\n".getBytes())
                .encodeToString(keys.getPrivate().getEncoded()).replace("\n", "\\n") + "\\n-----END PRIVATE KEY-----\\n";
        credentials = Files.writeString(tempDir.resolve("key.json"), "{\"type\": \"service_account\", "
                + "\"private_key\": \"" + pem + "\", \"client_email\": \"ci@demo.iam.gserviceaccount.com\", "
                + "\"token_uri\": \"" + url + "/token\"}");
        apk = Files.writeString(tempDir.resolve("my app.apk"), "content of the apk");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private synchronized void answer(HttpExchange exchange) throws IOException {
        Request request = new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                Map.copyOf(exchange.getRequestHeaders()));
        requests.add(request);
        int status = 200;
        String body = "{}";
        if (request.path().equals("/token")) {
            body = "{\"access_token\": \"secret-token\", \"token_type\": \"Bearer\", \"expires_in\": 3599}";
        } else if (request.path().endsWith("/releases:upload")) {
            status = uploadStatus;
            body = "{\"name\": \"" + OPERATION + "\"}";
        } else if (request.path().endsWith("/operations/op1")) {
            polls++;
            status = polls == 1 ? pollStatus : 200;
            String done = operationError != null ? "\"error\": {\"code\": 3, \"message\": \"" + operationError + "\"}"
                    : "\"response\": {\"@type\": \"type.googleapis.com/x\", \"result\": \"" + result + "\", \"release\": {"
                    + "\"name\": \"" + RELEASE + "\", \"displayVersion\": \"1.2\", \"buildVersion\": \"3\", "
                    + "\"testingUri\": \"https://test\", \"firebaseConsoleUri\": \"https://console\"}}";
            body = polls < pollsBeforeDone ? "{\"name\": \"" + OPERATION + "\"}"
                    : "{\"name\": \"" + OPERATION + "\", \"done\": true, " + done + "}";
        } else if (request.path().endsWith(":distribute")) {
            status = distributeStatus;
        }
        if (status != 200) {
            body = "{\"error\": {\"code\": " + status + ", \"message\": \"Refused by the server\"}}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private Object distribute(String notes, List<String> testers, List<String> groups) throws Exception {
        return distribute(APP_ID, Duration.ofSeconds(20), notes, testers, groups);
    }

    private Object distribute(String appId, Duration timeout, String notes, List<String> testers,
                              List<String> groups) throws Exception {
        Constructor<?> constructor = Class.forName(Internals.PACKAGE + "AppDistribution").getDeclaredConstructor(
                String.class, Path.class, Duration.class, Duration.class);
        constructor.setAccessible(true);
        Object distribution = constructor.newInstance(url, credentials, Duration.ofMillis(10), timeout);
        return Internals.invoke(distribution, "distribute", appId, apk, notes, testers, groups);
    }

    private List<String> calls() {
        return requests.stream().map(r -> r.method() + " " + r.path()).toList();
    }

    private String failure(List<String> testers) {
        String message = assertThrows(IllegalStateException.class, () -> distribute(null, testers, List.of()))
                .getMessage();
        assertFalse(message.contains("secret-token"), message);
        return message;
    }

    @Test
    void distribute_uploads_waits_setsTheNotes_andGivesAccess() throws Exception {
        Object release = distribute("Line 1\n\"quoted\" é", List.of("a@x.com", "b@x.com"), List.of("qa"));

        assertEquals(List.of("POST /token", "POST /upload/v1/" + APP + "/releases:upload", "GET /v1/" + OPERATION,
                "GET /v1/" + OPERATION, "PATCH /v1/" + RELEASE + "?updateMask=releaseNotes.text",
                "POST /v1/" + RELEASE + ":distribute"), calls());
        Request upload = requests.get(1);
        assertEquals("content of the apk", upload.body());
        assertEquals("raw", upload.header("X-Goog-Upload-Protocol"));
        assertEquals("my_app.apk", upload.header("X-Goog-Upload-File-Name"));
        requests.subList(1, requests.size())
                .forEach(request -> assertEquals("Bearer secret-token", request.header("Authorization")));
        Map<?, ?> notes = (Map<?, ?>) json(requests.get(4).body()).get("releaseNotes");
        assertEquals("Line 1\n\"quoted\" é", notes.get("text"));
        assertEquals(Map.of("testerEmails", List.of("a@x.com", "b@x.com"), "groupAliases", List.of("qa")),
                json(requests.get(5).body()));
        assertEquals("https://test", Internals.invoke(release, "testingUri"));
        assertEquals(false, Internals.invoke(release, "unmodified"));
    }

    @Test
    void signIn_sendsAJwtSignedWithTheKey() throws Exception {
        distribute(null, List.of(), List.of());

        String body = URLDecoder.decode(requests.get(0).body(), StandardCharsets.UTF_8);
        assertTrue(body.startsWith("grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion="), body);
        String[] jwt = body.substring(body.lastIndexOf('=') + 1).split("\\.");
        Base64.Decoder decoder = Base64.getUrlDecoder();
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(keys.getPublic());
        signature.update((jwt[0] + "." + jwt[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(signature.verify(decoder.decode(jwt[2])));
        Map<String, Object> claims = json(new String(decoder.decode(jwt[1]), StandardCharsets.UTF_8));
        assertEquals("ci@demo.iam.gserviceaccount.com", claims.get("iss"));
        assertEquals(url + "/token", claims.get("aud"));
        assertEquals("https://www.googleapis.com/auth/cloud-platform", claims.get("scope"));
        assertEquals(3600.0, (Double) claims.get("exp") - (Double) claims.get("iat"));
    }

    @Test
    void withoutNotesNorTesters_onlyUploads() throws Exception {
        distribute(" ", List.of(), List.of());
        assertTrue(calls().stream().noneMatch(call -> call.contains("PATCH") || call.contains(":distribute")));
    }

    @Test
    void sameApk_keepsItsRelease_andGivesAccess() throws Exception {
        result = "RELEASE_UNMODIFIED";
        Object release = distribute(null, List.of("a@x.com"), List.of());
        assertEquals(true, Internals.invoke(release, "unmodified"));
        assertTrue(calls().contains("POST /v1/" + RELEASE + ":distribute"));
    }

    @Test
    void anErrorOfTheServerWhileWaiting_isTriedAgain() throws Exception {
        pollStatus = 503;
        distribute(null, List.of(), List.of());
        assertEquals(2, polls);
    }

    @Test
    void processingTooLong_fails() {
        pollsBeforeDone = Integer.MAX_VALUE;
        String message = assertThrows(IllegalStateException.class,
                () -> distribute(APP_ID, Duration.ofMillis(100), null, List.of(), List.of())).getMessage();
        assertTrue(message.contains("has not finished processing"), message);
    }

    @Test
    void refusals_failWithTheMessageOfFirebase() {
        operationError = "The APK is invalid";
        assertTrue(failure(List.of()).contains("The APK is invalid"));

        operationError = null;
        distributeStatus = 400;
        String message = failure(List.of("a@x.com"));
        assertTrue(message.contains("Giving access to the testers failed (HTTP 400): Refused by the server"), message);

        uploadStatus = 403;
        message = failure(List.of());
        assertTrue(message.contains("HTTP 403") && message.contains("Firebase App Distribution Admin"), message);
    }

    @Test
    void wrongAppIdOrKey_failBeforeAnyUpload() throws Exception {
        String message = assertThrows(IllegalStateException.class, () -> distribute("com.example.hello",
                Duration.ofSeconds(1), null, List.of(), List.of())).getMessage();
        assertTrue(message.contains("is not the id of an Android app"), message);

        Files.writeString(credentials, "{\"type\": \"service_account\", \"client_email\": \"a\", "
                + "\"private_key\": \"TOPSECRET!\"}");
        message = failure(List.of());
        assertTrue(message.contains("is not the JSON key of a service account"), message);
        assertFalse(message.contains("TOPSECRET"), message);
        assertEquals(List.of(), calls());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String text) throws Exception {
        return (Map<String, Object>) Internals.invokeStatic("JsonReader", "readObject", text);
    }

}
