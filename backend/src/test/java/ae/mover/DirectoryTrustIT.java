package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.security.CertificateInspector;

/** ADR-144: the environment's directory, explained and trusted from the screen when its issuer is not in the trust folder. */
class DirectoryTrustIT extends IntegrationTest {

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry r) throws Exception {
        String stage = Files.createTempDirectory("tmrkz-trust-it").toString();
        r.add("tmrkz.update.dir", () -> stage);
        DirectorySignInIT.directory(r);
    }

    UUID root;
    Api admin;

    @BeforeEach
    void fixtures() throws Exception {
        root = org("ROOT", null);
        person("admin", "SYSTEM_ADMIN", root);
        admin = login("admin");
        admin.delete("/settings/integration/directory");
    }

    private static Map<String, Object> file(String name, String text) {
        return Map.of("name", name, "contentBase64", Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.US_ASCII)));
    }

    private static String status(JsonNode view, String code) {
        for (JsonNode c : view.path("checks")) {
            if (code.equals(c.path("code").asText())) {
                return c.path("status").asText();
            }
        }
        return null;
    }

    /**
     * The owner's «تعذر تأمين الاتصال»: the directory of .env, no section saved, and its issuer not in the trust folder.
     */
    @Test
    @DisplayName("CRT-03 the refused directory says why, and trusting the shown certificate opens the manual sign-in with no saved section")
    void environmentDirectoryTrust() throws Exception {
        person("cfg2", role("CFG2", "ORGANIZATION", "VIEW", "CONFIGURE"), root);
        assertThat(login("cfg2").post("/settings/certificates/directory/probe", Map.of()).status()).isEqualTo(403);
        JsonNode fine = admin.post("/settings/certificates/directory/probe", Map.of()).body();
        assertThat(fine.path("ok").asBoolean()).as(fine.toString()).isTrue();
        assertThat(fine.has("offer")).isFalse();

        Path aside = DirectorySignInIT.CA_FILE.resolveSibling("directory-ca.pem.probe");
        Files.move(DirectorySignInIT.CA_FILE, aside);
        try {
            JsonNode refused = admin.post("/settings/certificates/directory/probe", Map.of()).body();
            assertThat(refused.path("ok").asBoolean()).isFalse();
            assertThat(refused.path("addresses").get(0).path("reason").asText()).as(refused.toString()).isIn("UNTRUSTED", "UNREACHABLE");
            String pem = refused.path("offer").path("pem").asText();
            assertThat(CertificateInspector.certificates(pem)).hasSize(1);

            Res check = admin.post("/settings/certificates/check", Map.of("target", "DIRECTORY", "mode", "ADD", "files", List.of(file("d.pem", pem))));
            String id = check.body().path("id").asText();
            assertThat(check.body().path("state").asText()).as(check.toString()).isEqualTo("CHECKED");
            assertThat(status(check.body(), "LIVE_TLS")).isEqualTo("PASS");
            Res applied = admin.post("/settings/certificates/sessions/" + id + "/apply", Map.of("reason", "الوثوق بجهة الإصدار"));
            assertThat(applied.body().path("state").asText()).as(applied.toString()).isEqualTo("APPLIED");
            assertThat(admin.post("/settings/certificates/directory/probe", Map.of()).body().path("ok").asBoolean()).isTrue();
            assertThat(admin.get("/settings/integration/directory").body().path("source").asText()).as("no section was saved").isEqualTo("ENV");

            admin.post("/settings/certificates/sessions/" + id + "/restore", Map.of("reason", "الرجوع للسابق"));
            assertThat(admin.post("/settings/certificates/directory/probe", Map.of()).body().path("ok").asBoolean()).isFalse();
        } finally {
            Files.move(aside, DirectorySignInIT.CA_FILE);
        }
    }
}
