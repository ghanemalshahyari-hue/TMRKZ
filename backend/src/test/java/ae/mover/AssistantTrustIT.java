package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import ae.mover.assistant.AssistantService;

/** ADR-174: a model server signed by the organisation's own authority («PKIX path building failed»). */
class AssistantTrustIT extends IntegrationTest {

    static String stage;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry r) throws Exception {
        stage = Files.createTempDirectory("tmrkz-ai-trust-it").toString();
        r.add("tmrkz.update.dir", () -> stage);
        DirectorySignInIT.directory(r);
    }

    @Autowired
    AssistantService assistant;

    Api admin;
    HttpsServer server;
    String pem;
    final AtomicInteger asked = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        UUID root = org("ROOT", null);
        person("admin", "SYSTEM_ADMIN", root);
        person("cfg2", role("CFG2", "ORGANIZATION", "VIEW", "CONFIGURE"), root);
        admin = login("admin");
        Path dir = Files.createTempDirectory("tmrkz-ai-tls");
        String store = dir.resolve("ai.p12").toString();
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        DirectorySignInIT.run(keytool, "-genkeypair", "-alias", "ai", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost", "-ext",
                "SAN=dns:localhost", "-ext", "bc:critical=ca:true", "-validity", "30", "-keystore", store, "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit");
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(Path.of(store))) {
            ks.load(in, "changeit".toCharArray());
        }
        pem = "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(ks.getCertificate("ai").getEncoded())
                + "\n-----END CERTIFICATE-----\n";
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ctx));
        server.createContext("/v1/models", ex -> {
            asked.incrementAndGet();
            byte[] b = "{\"data\":[{\"id\":\"m1\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.createContext("/v1/chat/completions", ex -> {
            asked.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            byte[] b = "{\"choices\":[{\"message\":{\"content\":\"ready\"}}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        jdbc.sql("delete from integration_setting where kind in ('ASSISTANT_CA', 'ASSISTANT', 'DIRECTORY', 'DIRECTORY_CA')").update();
        assertThat(admin.put("/settings/integration/assistant", form("localhost")).status()).isEqualTo(200);
    }

    @AfterEach
    void stop() {
        server.stop(0);
        admin.delete("/settings/integration/assistant");
    }

    private String url(String host) {
        return "https://" + host + ":" + server.getAddress().getPort() + "/v1";
    }

    private Map<String, Object> form(String host) {
        return Map.of("enabled", true, "baseUrl", url(host), "model", "m1", "apiKey", "k", "timeoutSeconds", 5);
    }

    private JsonNode test(String host) {
        return admin.post("/settings/integration/assistant/test", form(host)).body();
    }

    @Test
    @DisplayName("AI-T1 the refusal is said in Arabic, the certificate is offered, trusted in one step, and restored; another name stays refused")
    void trustedFromTheScreen() {
        JsonNode refused = test("localhost");
        assertThat(refused.path("ok").asBoolean()).isFalse();
        assertThat(refused.path("step").asText()).isEqualTo("CERTIFICATE");
        assertThat(refused.path("message").asText()).doesNotContain("PKIX");
        assertThat(asked.get()).as("nothing was sent over an untrusted connection").isZero();
        assertThat(assistant.status()).containsEntry("reachable", false);

        assertThat(login("cfg2").post("/settings/certificates/assistant/probe", Map.of("baseUrl", url("localhost"))).status()).isEqualTo(403);
        assertThat(admin.post("/settings/certificates/assistant/probe", Map.of("baseUrl", "http://localhost/v1")).status()).isEqualTo(400);
        JsonNode probe = admin.post("/settings/certificates/assistant/probe", Map.of("baseUrl", url("localhost"))).body();
        assertThat(probe.path("ok").asBoolean()).isFalse();
        assertThat(probe.path("addresses").toString()).contains("UNTRUSTED");
        String offered = probe.path("offer").path("pem").asText();
        assertThat(offered).isNotBlank();

        JsonNode check = admin.post("/settings/certificates/check", Map.of("target", "ASSISTANT", "mode", "ADD", "files", List.of(Map.of("name", "s.pem",
                "contentBase64", Base64.getEncoder().encodeToString(offered.getBytes(StandardCharsets.US_ASCII)))))).body();
        assertThat(check.path("state").asText()).as(check.toString()).isEqualTo("CHECKED");
        String id = check.path("id").asText();
        JsonNode applied = admin.post("/settings/certificates/sessions/" + id + "/apply", Map.of("reason", "الوثوق بجهة الإصدار")).body();
        assertThat(applied.path("state").asText()).as(applied.toString()).isEqualTo("APPLIED");
        JsonNode now = test("localhost");
        assertThat(now.path("ok").asBoolean()).as(now.toString()).isTrue();
        assertThat(now.path("knownModel").asBoolean()).isTrue();

        // trusted, but not for another name
        assertThat(test("127.0.0.1").path("step").asText()).isEqualTo("CERTIFICATE");
        assertThat(admin.post("/settings/certificates/assistant/probe", Map.of("baseUrl", url("127.0.0.1"))).body().path("addresses").toString())
                .contains("NAME_MISMATCH");

        admin.post("/settings/certificates/sessions/" + id + "/restore", Map.of("reason", "الرجوع للسابق"));
        assertThat(test("localhost").path("ok").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("AI-T2 an authority already trusted for the directory serves the model server with nothing more to do")
    void theDirectorysAuthorityIsEnough() {
        assertThat(test("localhost").path("ok").asBoolean()).isFalse();
        JsonNode check = admin.post("/settings/certificates/check", Map.of("target", "DIRECTORY", "mode", "ADD", "files", List.of(Map.of("name", "o.pem",
                "contentBase64", Base64.getEncoder().encodeToString(pem.getBytes(StandardCharsets.US_ASCII)))))).body();
        String id = check.path("id").asText();
        assertThat(admin.post("/settings/certificates/sessions/" + id + "/apply", Map.of("reason", "الوثوق بجهة الإصدار")).body().path("state").asText())
                .as(check.toString()).isEqualTo("APPLIED");
        assertThat(test("localhost").path("ok").asBoolean()).isTrue();
        assertThat(admin.post("/settings/certificates/assistant/probe", Map.of("baseUrl", url("localhost"))).body().path("ok").asBoolean()).isTrue();
        admin.post("/settings/certificates/sessions/" + id + "/restore", Map.of("reason", "الرجوع للسابق"));
    }

    @Test
    @DisplayName("AI-T3 an authority that came with the https certificate installed on the machine is used by itself: address, key and model are enough")
    void theInstalledAuthorityIsEnough() throws Exception {
        assertThat(test("localhost").path("ok").asBoolean()).isFalse();
        Path list = Path.of(stage).resolve("certificate-inventory.json");
        com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
        try {
            Files.writeString(list, m.writeValueAsString(Map.of("stores", List.of(Map.of("id", "HTTPS", "files",
                    List.of(Map.of("name", "server.crt", "pem", pem), Map.of("name", "bad.crt", "pem", "-----BEGIN CERTIFICATE-----\nx\n")))))));
            assertThat(test("localhost").path("ok").asBoolean()).isTrue();
            assertThat(test("127.0.0.1").path("step").asText()).as("another name stays refused").isEqualTo("CERTIFICATE");
            Files.writeString(list, "{\"stores\":[]}");
            Files.setLastModifiedTime(list, java.nio.file.attribute.FileTime.from(java.time.Instant.now().plusSeconds(5)));
            assertThat(test("localhost").path("ok").asBoolean()).as("removed from the machine, no longer trusted").isFalse();
        } finally {
            Files.writeString(list, "{\"stores\":[]}");
        }
    }
}
