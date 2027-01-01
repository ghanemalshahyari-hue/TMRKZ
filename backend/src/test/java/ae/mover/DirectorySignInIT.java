package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.util.ssl.KeyStoreKeyManager;
import com.unboundid.util.ssl.SSLUtil;
import com.unboundid.util.ssl.TrustAllTrustManager;

/**
 * Manual sign-in with the directory username and password (the second path of the TNQL sign-in page): a StartTLS directory
 * whose certificate is trusted through the CA folder, exactly as in production. Also the step-up before approval for such
 * a session, throttling, refusal of an untrusted certificate, and the first administrator of an empty installation.
 */
class DirectorySignInIT extends IntegrationTest {

    static final String BASE = "dc=tmrkz,dc=test";
    static final String PEOPLE = "ou=people," + BASE;
    static final String PASSWORD_OK = "Directory#Pass-1";
    static final InMemoryDirectoryServer LDAP;
    static final Path CA_DIR;
    static final Path CA_FILE;

    static {
        try {
            Path dir = Files.createTempDirectory("tmrkz-ldap");
            File keystore = dir.resolve("ldap.p12").toFile();
            String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
            run(keytool, "-genkeypair", "-alias", "ldap", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost",
                    "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2", "-keystore", keystore.getPath(),
                    "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit");
            CA_DIR = Files.createDirectories(dir.resolve("ca"));
            CA_FILE = CA_DIR.resolve("directory-ca.pem");
            run(keytool, "-exportcert", "-rfc", "-alias", "ldap", "-keystore", keystore.getPath(), "-storetype", "PKCS12",
                    "-storepass", "changeit", "-file", CA_FILE.toString());
            InMemoryDirectoryServerConfig cfg = new InMemoryDirectoryServerConfig(BASE);
            cfg.addAdditionalBindCredentials("cn=service," + BASE, "service-secret");
            SSLUtil server = new SSLUtil(new KeyStoreKeyManager(keystore, "changeit".toCharArray(), "PKCS12", "ldap"), new TrustAllTrustManager());
            cfg.setListenerConfigs(InMemoryListenerConfig.createLDAPConfig("ldap", InetAddress.getLoopbackAddress(), 0,
                    server.createSSLSocketFactory()));
            LDAP = new InMemoryDirectoryServer(cfg);
            LDAP.add("dn: " + BASE, "objectClass: domain", "dc: tmrkz");
            LDAP.add("dn: " + PEOPLE, "objectClass: organizationalUnit", "ou: people");
            LDAP.add("dn: ou=other," + BASE, "objectClass: organizationalUnit", "ou: other");
            // as Active Directory searched from its domain root (MOVER's LDAP_BASE_DN): a continuation reference to another
            // partition comes back with the entries; every sign-in below searches through it (ADR-079)
            LDAP.add("dn: ou=DomainDnsZones," + BASE, "objectClass: referral", "objectClass: extensibleObject", "ou: DomainDnsZones",
                    "ref: ldap://dns-zones.directory.invalid/DC=DomainDnsZones,DC=tmrkz,DC=local");
            LDAP.startListening();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) {
            throw new IllegalStateException("command failed: " + out);
        }
    }

    @DynamicPropertySource
    static void directory(DynamicPropertyRegistry r) {
        r.add("tmrkz.ldap.url", () -> "ldap://localhost:" + LDAP.getListenPort());
        r.add("tmrkz.ldap.start-tls", () -> "true");
        r.add("tmrkz.ldap.bind-dn", () -> "cn=service," + BASE);
        r.add("tmrkz.ldap.bind-credential", () -> "service-secret");
        r.add("tmrkz.ldap.users-dn", () -> BASE);
        r.add("tmrkz.ldap.ca-dir", CA_DIR::toString);
        // ADR-068: this directory's names for the employment attributes (standard inetOrgPerson attributes, fictional values)
        r.add("tmrkz.ldap.unit-id-attribute", () -> "departmentNumber");
        r.add("tmrkz.ldap.unit-name-attribute", () -> "ou");
        r.add("tmrkz.ldap.main-unit-id-attribute", () -> "businessCategory");
        r.add("tmrkz.ldap.main-unit-name-attribute", () -> "physicalDeliveryOfficeName");
        r.add("tmrkz.ldap.rank-attribute", () -> "employeeType");
        r.add("tmrkz.ldap.position-attribute", () -> "title");
    }

    @org.springframework.beans.factory.annotation.Autowired
    ae.mover.security.EmploymentContextResolver resolver;
    UUID org;
    UUID snapshot;

    @BeforeEach
    void mirror() {
        jdbc.sql("delete from hr_sync_issue").update();
        jdbc.sql("delete from hr_unit").update();
        jdbc.sql("delete from hr_person").update();
        jdbc.sql("delete from hr_snapshot").update();
        jdbc.sql("delete from hr_sync_run").update();
        jdbc.sql("delete from hr_mapping_version").update();
        jdbc.sql("delete from hr_source").update();
        UUID source = UUID.randomUUID();
        UUID mapping = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        snapshot = UUID.randomUUID();
        jdbc.sql("insert into hr_source(id, name, last_success_at) values (:id, 'مصدر اختبار', now())").param("id", source).update();
        jdbc.sql("insert into hr_mapping_version(id, source_id, version, status, fields, active_rules) values (:id, :s, 1, 'PUBLISHED', '[]', '{}')")
                .param("id", mapping).param("s", source).update();
        jdbc.sql("insert into hr_sync_run(id, source_id, mapping_version_id, trigger, status, started_at) values (:id, :s, :m, 'SCHEDULED', 'SUCCEEDED', now())")
                .param("id", runId).param("s", source).param("m", mapping).update();
        jdbc.sql("insert into hr_snapshot(id, run_id, mapping_version_id, status, published_at) values (:id, :r, :m, 'PUBLISHED', now())")
                .param("id", snapshot).param("r", runId).param("m", mapping).update();
        org = org("ORG", null);
    }

    private String uid(String name) {
        return name + "." + sfx;
    }

    private void directoryUser(String name, String ou) throws Exception {
        LDAP.add("dn: uid=" + uid(name) + "," + ou, "objectClass: inetOrgPerson", "uid: " + uid(name), "cn: Test " + name,
                "sn: " + name, "employeeNumber: E-" + uid(name), "userPassword: " + PASSWORD_OK);
    }

    /** A fictional employee whose entry states their unit (Unit ID and name), main unit, rank and position (ADR-068). */
    private void employee(String name, String unitId, String unitName, String mainUnitId) throws Exception {
        LDAP.add(new com.unboundid.ldap.sdk.Entry("uid=" + uid(name) + "," + PEOPLE,
                new com.unboundid.ldap.sdk.Attribute("objectClass", "inetOrgPerson"), new com.unboundid.ldap.sdk.Attribute("uid", uid(name)),
                new com.unboundid.ldap.sdk.Attribute("cn", "Test " + name), new com.unboundid.ldap.sdk.Attribute("sn", name),
                new com.unboundid.ldap.sdk.Attribute("displayName", "موظف " + name),
                new com.unboundid.ldap.sdk.Attribute("employeeNumber", "E-" + uid(name)),
                new com.unboundid.ldap.sdk.Attribute("userPassword", PASSWORD_OK),
                new com.unboundid.ldap.sdk.Attribute("departmentNumber", unitId), new com.unboundid.ldap.sdk.Attribute("ou", unitName),
                new com.unboundid.ldap.sdk.Attribute("businessCategory", mainUnitId),
                new com.unboundid.ldap.sdk.Attribute("employeeType", "نقيب"), new com.unboundid.ldap.sdk.Attribute("title", "ضابط عمليات")));
    }

    /** A unit TMRKZ already holds, carrying its Unit ID (the join with the directory and, later, Oracle). */
    private UUID unitWithId(String code, UUID parent, String unitId) {
        UUID id = org(code, parent);
        jdbc.sql("update organization set source_external_id = :x where id = :id").param("x", unitId).param("id", id).update();
        return id;
    }

    private long count(String sql, Object param) {
        return jdbc.sql(sql).param("p", param).query(Long.class).single();
    }

    /** HR person (in the published snapshot) whose domain account is the directory login. */
    private UUID hrPerson(String name) {
        UUID id = UUID.randomUUID();
        String ext = "X-" + uid(name);
        jdbc.sql("insert into hr_person(snapshot_id, external_id, employee_number, domain_account, full_name, active) values (:s, :x, :n, :a, :f, true)")
                .param("s", snapshot).param("x", ext).param("n", "N-" + uid(name)).param("a", uid(name)).param("f", "موظف " + name).update();
        jdbc.sql("insert into person(id, employee_no, display_name, status, source, source_external_id) values (:id, :n, :f, 'ACTIVE', 'HR', :x)")
                .param("id", id).param("n", "N-" + uid(name)).param("f", "موظف " + name).param("x", ext).update();
        membership(id, "REQUESTER", org, null);
        return id;
    }

    record Signed(int status, JsonNode body, String cookie) {
    }

    private Signed signIn(String user, String password) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/directory/login"))
                .header("Content-Type", "application/json").header("X-Requested-With", "mover")
                .POST(HttpRequest.BodyPublishers.ofString(write(Map.of("username", user, "password", password)))).build(), HttpResponse.BodyHandlers.ofString());
        String cookie = r.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("MOVER_SESSION=")).map(c -> c.split(";")[0]).findFirst().orElse(null);
        return new Signed(r.statusCode(), r.body().isEmpty() ? null : JSON.readTree(r.body()), cookie);
    }

    private HttpResponse<String> call(String cookie, String method, String path, Object body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
                .header("Content-Type", "application/json").header("X-Requested-With", "mover").header("Cookie", cookie)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(write(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    // ---- tests ----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("Manual sign-in: the directory verifies the password over StartTLS; wrong, unknown and empty passwords get one answer")
    void manualSignIn() throws Exception {
        directoryUser("alice", PEOPLE);
        UUID person = hrPerson("alice");
        Signed ok = signIn(uid("alice"), PASSWORD_OK);
        assertThat(ok.status()).as(String.valueOf(ok.body())).isEqualTo(200);
        assertThat(ok.cookie()).isNotNull();
        JsonNode me = JSON.readTree(call(ok.cookie(), "GET", "/me", null).body());
        assertThat(me.path("id").asText()).isEqualTo(person.toString());
        assertThat(me.path("signInMethod").asText()).isEqualTo("DIRECTORY");
        Map<String, Object> link = jdbc.sql("select issuer, subject, method from identity_link where person_id = :p").param("p", person).query().singleRow();
        assertThat(link.get("issuer")).isEqualTo("urn:tmrkz:directory");
        assertThat((String) link.get("subject")).hasSize(36); // the directory's entryUUID, not the login name
        assertThat(JSON.readTree(call(ok.cookie(), "POST", "/auth/logout", Map.of()).body()).path("redirect").asText()).isEqualTo("/?signed-out=1");

        Signed wrong = signIn(uid("alice"), "not-the-password");
        Signed unknown = signIn(uid("nobody"), "whatever-1");
        Signed empty = signIn(uid("alice"), "");
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(empty.status()).isEqualTo(401);
        assertThat(wrong.body().path("message").asText()).isEqualTo(unknown.body().path("message").asText());
        assertThat(wrong.cookie()).isNull();
        assertThat(JSON.readTree(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/status")).build(),
                HttpResponse.BodyHandlers.ofString()).body()).path("manual").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Manual sign-in: repeated failures lock the login name; several directory entries for one login are never linked")
    void throttlingAndAmbiguity() throws Exception {
        directoryUser("bob", PEOPLE);
        hrPerson("bob");
        for (int i = 0; i < 5; i++) {
            assertThat(signIn(uid("bob"), "wrong-" + i).status()).isEqualTo(401);
        }
        Signed locked = signIn(uid("bob"), PASSWORD_OK);
        assertThat(locked.status()).isEqualTo(429);
        assertThat(locked.body().path("code").asText()).isEqualTo("SIGN_IN_THROTTLED");

        directoryUser("twin", PEOPLE);
        directoryUser("twin", "ou=other," + BASE);
        hrPerson("twin");
        Signed twin = signIn(uid("twin"), PASSWORD_OK);
        assertThat(twin.status()).isEqualTo(403);
        assertThat(twin.body().path("details").path("reason").asText()).isEqualTo("AMBIGUOUS");
    }

    @Test
    @DisplayName("Manual sign-in: a directory certificate outside the trusted CAs is refused before any credential is sent")
    void untrustedDirectory() throws Exception {
        directoryUser("carol", PEOPLE);
        hrPerson("carol");
        Path aside = CA_DIR.resolveSibling("directory-ca.pem.aside");
        Files.move(CA_FILE, aside, StandardCopyOption.REPLACE_EXISTING);
        try {
            Signed refused = signIn(uid("carol"), PASSWORD_OK);
            assertThat(refused.status()).isEqualTo(503);
            assertThat(refused.body().path("code").asText()).isEqualTo("DIRECTORY_TLS_FAILED");
            assertThat(refused.cookie()).isNull();
        } finally {
            Files.move(aside, CA_FILE, StandardCopyOption.REPLACE_EXISTING);
        }
        assertThat(signIn(uid("carol"), PASSWORD_OK).status()).isEqualTo(200);
    }

    /** The manual authenticator for another directory: service search, or the direct bind of ADR-070. */
    private static ae.mover.security.DirectoryAuthenticator authenticator(String url, Path caDir, boolean direct) {
        return new ae.mover.security.DirectoryAuthenticator(new ae.mover.security.LdapProperties(url, true, "cn=service," + BASE,
                "service-secret", BASE, "uid", "entryUUID", "employeeNumber", "inetOrgPerson", caDir.toString(), null, 3000, 5000, 0, 0,
                null, null, null, null, null, direct ? "uid={username}," + PEOPLE : null, null, null));
    }

    @Test
    @DisplayName("ADR-070: a trusted directory certificate issued for another host name is refused over StartTLS and LDAPS, before any bind")
    void wrongHostname() throws Exception {
        // A second fictional directory whose certificate (trusted through its CA folder) names directory.elsewhere.test and
        // 127.0.0.1 only: dialled as "localhost" the name does not match; dialled as 127.0.0.1 it does (the control).
        Path dir = Files.createTempDirectory("tmrkz-ldap-host");
        File keystore = dir.resolve("other.p12").toFile();
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(keytool, "-genkeypair", "-alias", "other", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=directory.elsewhere.test",
                "-ext", "SAN=dns:directory.elsewhere.test,ip:127.0.0.1", "-validity", "2", "-keystore", keystore.getPath(),
                "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit");
        Path ca = Files.createDirectories(dir.resolve("ca"));
        run(keytool, "-exportcert", "-rfc", "-alias", "other", "-keystore", keystore.getPath(), "-storetype", "PKCS12",
                "-storepass", "changeit", "-file", ca.resolve("other-ca.pem").toString());
        List<String> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        InMemoryDirectoryServerConfig cfg = new InMemoryDirectoryServerConfig(BASE);
        cfg.addAdditionalBindCredentials("cn=service," + BASE, "service-secret");
        SSLUtil server = new SSLUtil(new KeyStoreKeyManager(keystore, "changeit".toCharArray(), "PKCS12", "other"), new TrustAllTrustManager());
        cfg.setListenerConfigs(
                InMemoryListenerConfig.createLDAPConfig("starttls", InetAddress.getLoopbackAddress(), 0, server.createSSLSocketFactory()),
                InMemoryListenerConfig.createLDAPSConfig("ldaps", InetAddress.getLoopbackAddress(), 0, server.createSSLServerSocketFactory(),
                        new SSLUtil(new TrustAllTrustManager()).createSSLSocketFactory()));
        cfg.setAccessLogHandler(new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                requests.add(String.valueOf(record.getMessage()));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        InMemoryDirectoryServer other = new InMemoryDirectoryServer(cfg);
        other.add("dn: " + BASE, "objectClass: domain", "dc: tmrkz");
        other.add("dn: " + PEOPLE, "objectClass: organizationalUnit", "ou: people");
        other.add("dn: uid=hostcheck," + PEOPLE, "objectClass: inetOrgPerson", "uid: hostcheck", "cn: Host check", "sn: check",
                "employeeNumber: E-hostcheck", "userPassword: " + PASSWORD_OK);
        other.startListening();
        try {
            int startTls = other.getListenPort("starttls");
            int ldaps = other.getListenPort("ldaps");
            for (String url : List.of("ldap://localhost:" + startTls, "ldaps://localhost:" + ldaps)) {
                for (boolean direct : List.of(false, true)) {
                    ae.mover.security.DirectoryAuthenticator wrongHost = authenticator(url, ca, direct);
                    assertThatThrownBy(() -> wrongHost.authenticate("hostcheck", PASSWORD_OK))
                            .as(url + (direct ? " direct" : " service"))
                            .isInstanceOfSatisfying(ae.mover.security.DirectoryAuthenticator.DirectoryException.class,
                                    e -> assertThat(e.failure()).isEqualTo(ae.mover.security.DirectoryAuthenticator.Failure.TLS));
                }
            }
            assertThat(requests).as("no credential reached a directory whose name did not match").noneMatch(m -> m.contains("BIND"));

            // the control: the same certificate and trust, dialled by a name it carries, binds and finds the person
            for (String url : List.of("ldap://127.0.0.1:" + startTls, "ldaps://127.0.0.1:" + ldaps)) {
                for (boolean direct : List.of(false, true)) {
                    assertThat(authenticator(url, ca, direct).authenticate("hostcheck", PASSWORD_OK).username())
                            .as(url + (direct ? " direct" : " service")).isEqualTo("hostcheck");
                }
            }
            assertThat(requests).anyMatch(m -> m.contains("BIND"));
        } finally {
            other.shutDown(true);
        }
    }

    @Test
    @DisplayName("Approval after manual sign-in needs the directory password again when the sign-in is older than five minutes")
    void stepUpWithDirectoryPassword() throws Exception {
        directoryUser("dave", PEOPLE);
        UUID approver = hrPerson("dave");
        membership(approver, "APPROVER", org, null);
        UUID siteId = site("S", null, org);
        UUID res = resource("R", siteId, null, 0);
        person("req", "REQUESTER", org);
        String type = requestType("NEW_RESERVATION", finalOnly(), null);
        UUID request = login("req").submitted(type, org, List.of(res), day("2029-04-01"), day("2029-04-02"));
        String cookie = signIn(uid("dave"), PASSWORD_OK).cookie();
        jdbc.sql("update user_session set authenticated_at = now() - interval '1 hour' where person_id = :p").param("p", approver).update();
        String task = jdbc.sql("select id::text from task_assignment where request_id = :r").param("r", request).query(String.class).single();
        Map<String, Object> decision = Map.of("decision", "APPROVE", "expectedRevision", 1, "signature", Map.of("confirm", true));
        HttpResponse<String> stale = call(cookie, "POST", "/tasks/" + task + "/decision", decision);
        assertThat(stale.statusCode()).isEqualTo(403);
        assertThat(JSON.readTree(stale.body()).path("code").asText()).isEqualTo("REAUTHENTICATION_REQUIRED");
        assertThat(call(cookie, "POST", "/auth/directory/reauth", Map.of("password", "wrong-password")).statusCode()).isEqualTo(403);
        assertThat(call(cookie, "POST", "/tasks/" + task + "/decision", decision).statusCode()).isEqualTo(403);
        assertThat(call(cookie, "POST", "/auth/directory/reauth", Map.of("password", PASSWORD_OK)).statusCode()).isEqualTo(204);
        HttpResponse<String> ok = call(cookie, "POST", "/tasks/" + task + "/decision", decision);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(activeReservations(res)).isEqualTo(1);
    }

    @Test
    @DisplayName("Empty installation: one registered login becomes a temporary administrator, then moves to its HR record")
    void bootstrapAdministrator() throws Exception {
        // An empty installation has no active system administrator (earlier fixtures' grants are ended for this test).
        jdbc.sql("update membership set valid_to = now() where role_code = 'SYSTEM_ADMIN' and (valid_to is null or valid_to > now())").update();
        directoryUser("first", PEOPLE);
        jdbc.sql("delete from hr_person").update(); // the HR mirror does not contain the person yet
        // Before Oracle is in force (ADR-068) a login nobody registered signs in holding nothing, like anyone the directory knows.
        Signed before = signIn(uid("first"), PASSWORD_OK);
        assertThat(before.status()).as(String.valueOf(before.body())).isEqualTo(200);
        JsonNode plain = JSON.readTree(call(before.cookie(), "GET", "/me", null).body());
        assertThat(plain.path("permissions").size()).isZero();
        UUID directoryPerson = UUID.fromString(plain.path("id").asText());
        jdbc.sql("insert into bootstrap_admin(login, expires_at) values (:l, now() + interval '24 hours')").param("l", uid("first")).update();
        Signed boot = signIn(uid("first"), PASSWORD_OK);
        assertThat(boot.status()).as(String.valueOf(boot.body())).isEqualTo(200);
        JsonNode me = JSON.readTree(call(boot.cookie(), "GET", "/me", null).body());
        assertThat(me.path("permissions").toString()).contains("CONFIGURE", "MANAGE_ACCESS").doesNotContain("\"VIEW\"");
        UUID bootPerson = UUID.fromString(me.path("id").asText());
        assertThat(resolver.of(bootPerson).employeeNo()).as("ADR-159: the first administrator's data is kept too").isEqualTo("E-" + uid("first"));
        assertThat(bootPerson).isNotEqualTo(directoryPerson);
        assertThat(jdbc.sql("select valid_to - valid_from from membership where person_id = :p").param("p", bootPerson).query(String.class).single())
                .isEqualTo("3 days");
        // the identity moved to the temporary administrator; the record the first sign-in made holds nothing and links nobody
        assertThat(count("select count(*) from identity_link where person_id = :p", directoryPerson)).isZero();
        assertThat(count("select count(*) from membership where person_id = :p", directoryPerson)).isZero();
        // The request is single use and is refused while an administrator exists: that login holds nothing.
        jdbc.sql("insert into bootstrap_admin(login, expires_at) values (:l, now() + interval '24 hours')").param("l", uid("second")).update();
        directoryUser("second", PEOPLE);
        Signed second = signIn(uid("second"), PASSWORD_OK);
        assertThat(second.status()).isEqualTo(200);
        assertThat(JSON.readTree(call(second.cookie(), "GET", "/me", null).body()).path("permissions").size()).isZero();
        assertThat(jdbc.sql("select used_at is null from bootstrap_admin where login = :l").param("l", uid("second")).query(Boolean.class).single())
                .isTrue();

        // The HR mirror now has the person: the next sign-in moves to the HR record and ends the temporary grant.
        UUID hr = hrPerson("first");
        Signed later = signIn(uid("first"), PASSWORD_OK);
        assertThat(JSON.readTree(call(later.cookie(), "GET", "/me", null).body()).path("id").asText()).isEqualTo(hr.toString());
        assertThat(jdbc.sql("select status from person where id = :p").param("p", bootPerson).query(String.class).single()).isEqualTo("DISABLED");
        assertThat(jdbc.sql("select count(*) from audit_event where action = 'BOOTSTRAP_ADMIN_REPLACED' and entity_id = :p").param("p", hr.toString())
                .query(Long.class).single()).isEqualTo(1);
    }

    // ---- LDAP first login before Oracle (ADR-068; LDAP specification §1-8, §41) -------------------------------------

    @Test
    @DisplayName("AUTH-01, SOURCE-01: before Oracle, a directory user nobody added signs in as a zero-access person placed by the directory's Unit ID")
    void firstSignInBeforeOracle() throws Exception {
        UUID main = unitWithId("MAIN", null, "M-" + sfx);
        unitWithId("UNIT", main, "U-" + sfx);
        employee("new1", "U-" + sfx, "اسم الوحدة كما في الدليل", "M-" + sfx);
        assertThat(count("select count(*) from person where lower(username) = :p", uid("new1"))).as("nobody added them").isZero();

        Signed s = signIn(uid("new1"), PASSWORD_OK);
        assertThat(s.status()).as(String.valueOf(s.body())).isEqualTo(200);
        JsonNode me = JSON.readTree(call(s.cookie(), "GET", "/me", null).body());
        UUID person = UUID.fromString(me.path("id").asText());
        assertThat(me.path("permissions").size()).as("authentication is not authorization").isZero();
        assertThat(me.path("grants").size()).isZero();
        Map<String, Object> p = jdbc.sql("select source, employee_no, username, display_name, password_hash from person where id = :p")
                .param("p", person).query().singleRow();
        assertThat(p).containsEntry("source", "LOCAL").containsEntry("employee_no", "E-" + uid("new1"))
                .containsEntry("username", uid("new1")).containsEntry("display_name", "موظف new1");
        assertThat(p.get("password_hash")).as("no local usable password").isNull();
        assertThat(jdbc.sql("select method from identity_link where person_id = :p").param("p", person).query(String.class).single())
                .isEqualTo("DIRECTORY");
        assertThat(count("select count(*) from membership where person_id = :p", person)).as("no grant").isZero();
        assertThat(count("select count(*) from unit_member where person_id = :p", person)).as("no unit entry").isZero();
        assertThat(count("select count(*) from affiliation where person_id = :p", person)).isZero();
        assertThat(count("select count(*) from audit_event where action = 'IDENTITY_PROVISIONED_FROM_DIRECTORY' and entity_id = :p",
                person.toString())).isEqualTo(1);
        // what the directory stated is kept — never a password
        Map<String, Object> d = jdbc.sql("select * from person_directory_profile where person_id = :p").param("p", person).query().singleRow();
        assertThat(d).containsEntry("unit_external_id", "U-" + sfx).containsEntry("unit_name", "اسم الوحدة كما في الدليل")
                .containsEntry("main_unit_external_id", "M-" + sfx).containsEntry("rank", "نقيب").containsEntry("position", "ضابط عمليات");
        assertThat(d.toString()).doesNotContain(PASSWORD_OK);

        // the identity card: the unit joined by its Unit ID (TMRKZ's unit, not the directory's text), its main unit, source LDAP
        JsonNode mine = JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body());
        JsonNode who = mine.path("identity");
        assertThat(who.path("sourceCode").asText()).isEqualTo("LDAP");
        assertThat(who.path("unit").asText()).isEqualTo("جهة UNIT");
        assertThat(who.path("mainUnit").asText()).isEqualTo("جهة MAIN");
        assertThat(who.path("unitConfigured").asBoolean()).isTrue();
        assertThat(who.path("rank").asText()).isEqualTo("نقيب");
        assertThat(who.path("position").asText()).isEqualTo("ضابط عمليات");
        assertThat(who.path("employeeNo").asText()).isEqualTo("E-" + uid("new1"));
        assertThat(who.path("name").asText()).isEqualTo("موظف new1");
        assertThat(mine.path("unit").asText()).isEqualTo("جهة UNIT");
        assertThat(mine.path("overall").path("text").asText()).isEqualTo("لم تقدم طلب صلاحية");

        // the next sign-in is the same person: no second record, no second audit
        Signed again = signIn(uid("new1"), PASSWORD_OK);
        assertThat(JSON.readTree(call(again.cookie(), "GET", "/me", null).body()).path("id").asText()).isEqualTo(person.toString());
        assertThat(count("select count(*) from person where lower(username) = :p", uid("new1"))).isEqualTo(1);
        assertThat(count("select count(*) from audit_event where action = 'IDENTITY_PROVISIONED_FROM_DIRECTORY' and entity_id = :p",
                person.toString())).isEqualTo(1);
    }

    @Test
    @DisplayName("§23 before Oracle: the directory reports another Unit ID — as an HR transfer: seats released to the unit, grants that follow the posting end, an explicit one stays; a user of the new unit")
    void directoryMoveReleasesSeats() throws Exception {
        UUID main = unitWithId("MAINM", null, "MM-" + sfx);
        UUID unitA = unitWithId("UNITA", main, "UA-" + sfx);
        unitWithId("UNITB", main, "UB-" + sfx);
        UUID unitB = jdbc.sql("select id from organization where source_external_id = :x").param("x", "UB-" + sfx).query(UUID.class).single();
        employee("mover", "UA-" + sfx, "الوحدة أ", "MM-" + sfx);
        Signed s = signIn(uid("mover"), PASSWORD_OK);
        assertThat(s.status()).as(String.valueOf(s.body())).isEqualTo(200);
        UUID person = UUID.fromString(JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("id").asText());
        // later granted at unit A: a seat of the unit and a personal permission; a user of unit A
        UUID seat = membership(person, role("DSEAT", "ORGANIZATION", "VIEW", "DECIDE_UNIT_OPERATIONS"), unitA, null);
        UUID own = membership(person, role("DPOST", "ORGANIZATION", "VIEW_OPERATIONAL_POSTURE"), unitA, null);
        UUID explicit = membership(person, role("DXPL", "ORGANIZATION", "VIEW_OPERATIONAL_POSTURE"), unitA, null);
        jdbc.sql("update membership set follows_affiliation = false where id = :m").param("m", explicit).update();
        jdbc.sql("insert into unit_member(id, person_id, organization_id, acting, added_by, added_at) values (gen_random_uuid(), :p, :o, false, :p, now())")
                .param("p", person).param("o", unitA).update();

        // the directory now places the person in unit B
        LDAP.modify("uid=" + uid("mover") + "," + PEOPLE, new com.unboundid.ldap.sdk.Modification(
                com.unboundid.ldap.sdk.ModificationType.REPLACE, "departmentNumber", "UB-" + sfx));
        Signed again = signIn(uid("mover"), PASSWORD_OK);
        assertThat(again.status()).as(String.valueOf(again.body())).isEqualTo(200);
        assertThat(jdbc.sql("select ended_reason from membership where id = :m").param("m", seat).query(String.class).single())
                .as("the seat stays with unit A").isEqualTo("SEAT_UNIT_LEFT");
        assertThat(jdbc.sql("select ended_reason from membership where id = :m").param("m", own).query(String.class).single())
                .as("a personal permission follows its policy: it follows the posting").isEqualTo("DIRECTORY_UNIT_CHANGED");
        assertThat(jdbc.sql("select valid_to is null from membership where id = :m").param("m", explicit).query(Boolean.class).single())
                .as("an explicit grant that does not follow the posting stays").isTrue();
        assertThat(count("select count(*) from unit_member where person_id = :p and organization_id = '" + unitA + "' and ended_at is null", person)).isZero();
        assertThat(count("select count(*) from unit_member where person_id = :p and organization_id = '" + unitB + "' and ended_at is null", person)).isEqualTo(1);
        assertThat(count("select count(*) from audit_event where action = 'IDENTITY_UNIT_CHANGED' and entity_id = :p", person.toString())).isEqualTo(1);
        assertThat(count("select count(*) from audit_event where action = 'UNIT_SEAT_RELEASED' and entity_id = :p", person.toString())).isEqualTo(1);
        assertThat(JSON.readTree(call(again.cookie(), "GET", "/access-requests/mine", null).body()).path("identity").path("unit").asText())
                .isEqualTo("جهة UNITB");
        // a third sign-in at the same unit changes nothing more
        signIn(uid("mover"), PASSWORD_OK);
        assertThat(count("select count(*) from audit_event where action = 'IDENTITY_UNIT_CHANGED' and entity_id = :p", person.toString())).isEqualTo(1);
    }

    @Test
    @DisplayName("ADR-152: a directory that states only the main unit's number places the person there, or in the one unit of the stated name inside it; an unknown number is named")
    void mainUnitOnly() throws Exception {
        UUID main = unitWithId("MO", null, "MO-" + sfx);
        UUID sub = org("MOSUB", main);
        employee("monly", "x", "اسم الوحدة الرئيسية", "MO-" + sfx);
        LDAP.modify("dn: uid=" + uid("monly") + "," + PEOPLE, "changetype: modify", "delete: departmentNumber");
        Signed s = signIn(uid("monly"), PASSWORD_OK);
        assertThat(s.status()).as(String.valueOf(s.body())).isEqualTo(200);
        JsonNode who = JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body()).path("identity");
        assertThat(who.path("unit").asText()).isEqualTo("جهة MO");
        assertThat(who.path("mainUnit").asText()).isEqualTo("جهة MO");
        assertThat(who.path("unitConfigured").asBoolean()).isTrue();
        JsonNode me = JSON.readTree(call(s.cookie(), "GET", "/me", null).body());
        assertThat(me.path("permissions").size()).as("a unit is never a permission").isZero();

        // a manager's nearer unit counts before the main unit
        UUID person = UUID.fromString(me.path("id").asText());
        jdbc.sql("insert into unit_member(id, organization_id, person_id, added_by, added_at) values (:i, :o, :p, :p, now())")
                .param("i", UUID.randomUUID()).param("o", sub).param("p", person).update();
        who = JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body()).path("identity");
        assertThat(who.path("unit").asText()).isEqualTo("جهة MOSUB");
        assertThat(who.path("mainUnit").asText()).isEqualTo("جهة MO");

        // the person's own unit by its name, only inside that main unit (ADR-152); the directory counts before the manager's unit
        UUID elsewhere = unitWithId("MOTHER", null, "MOTHER-" + sfx);
        UUID own = org("MOOWN", main);
        UUID twin = org("MOTWIN", elsewhere);
        jdbc.sql("update organization set name = 'الوحدة الفرعيّة الأولى' where id in (:a, :b)").param("a", own).param("b", twin).update();
        LDAP.modify("dn: uid=" + uid("monly") + "," + PEOPLE, "changetype: modify", "replace: ou", "ou: الوحدة الفرعية الاولى");
        s = signIn(uid("monly"), PASSWORD_OK);
        assertThat(resolver.unitOf(person)).isEqualTo(own);
        // the name no longer matches: a farther answer, not a move
        jdbc.sql("update unit_member set ended_at = now(), ended_by = :p where person_id = :p").param("p", person).update();
        LDAP.modify("dn: uid=" + uid("monly") + "," + PEOPLE, "changetype: modify", "replace: ou", "ou: اسم آخر");
        signIn(uid("monly"), PASSWORD_OK);
        assertThat(resolver.unitOf(person)).isEqualTo(main);
        assertThat(count("select count(*) from audit_event where action = 'IDENTITY_UNIT_CHANGED' and entity_id = :p", person.toString())).isZero();
        // another main unit is a move
        LDAP.modify("dn: uid=" + uid("monly") + "," + PEOPLE, "changetype: modify", "replace: businessCategory", "businessCategory: MOTHER-" + sfx,
                "-", "replace: ou", "ou: الوحدة الفرعية الأولى");
        signIn(uid("monly"), PASSWORD_OK);
        assertThat(resolver.unitOf(person)).isEqualTo(twin);
        assertThat(count("select count(*) from audit_event where action = 'IDENTITY_UNIT_CHANGED' and entity_id = :p", person.toString())).isEqualTo(1);

        employee("munknown", "x", "رئيسية غير مسجلة", "MO-NONE-" + sfx);
        LDAP.modify("dn: uid=" + uid("munknown") + "," + PEOPLE, "changetype: modify", "delete: departmentNumber");
        s = signIn(uid("munknown"), PASSWORD_OK);
        who = JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body()).path("identity");
        assertThat(who.path("unitConfigured").asBoolean()).isFalse();
        assertThat(who.path("statedUnitId").asText()).isEqualTo("MO-NONE-" + sfx);
        assertThat(who.path("statedUnitName").asText()).isEqualTo("رئيسية غير مسجلة");
        // both names stated, neither held here: each is said as the directory states it (ADR-175)
        LDAP.modify("dn: uid=" + uid("munknown") + "," + PEOPLE, "changetype: modify", "replace: ou", "ou: فرعية غير مسجلة", "-",
                "replace: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: رئيسية غير مسجلة");
        s = signIn(uid("munknown"), PASSWORD_OK);
        who = JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body()).path("identity");
        assertThat(who.path("unitConfigured").asBoolean()).isFalse();
        assertThat(who.path("statedUnitName").asText()).isEqualTo("فرعية غير مسجلة");
        assertThat(who.path("mainUnit").asText()).isEqualTo("رئيسية غير مسجلة");
        assertThat(JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("who").path("unit").asText()).isEqualTo("فرعية غير مسجلة");
    }

    @Test
    @DisplayName("MAIN-DIR without HR (ADR-163): the unit the directory states as the main unit is a main unit from the first sign-in, marked by nobody")
    void mainUnitFromTheDirectory() throws Exception {
        UUID top = org("MDTOP", null);
        person("mdAdmin", role("MDALL", "ALL", "MANAGE_ACCESS", "CONFIGURE", "VIEW"), top);
        Api admin = login("mdAdmin");
        UUID main = UUID.fromString(admin.post("/organizations", Map.of("name", "مديرية معروفة " + sfx, "parentId", top.toString())).body().path("id").asText());
        UUID sub = UUID.fromString(admin.post("/organizations", Map.of("name", "قسم معروف", "parentId", main.toString())).body().path("id").asText());
        String marks = "select count(*) from main_unit where organization_id = cast(:p as uuid)";
        assertThat(count(marks, main.toString())).isZero();
        // the values of the directory explained before anyone signs in (ADR-164): the same answer, and nothing written
        Map<String, Object> stated = new java.util.HashMap<>(Map.of("unitName", "قسم معروف", "mainUnitName", "مديرية معروفة " + sfx, "mainUnitId", "no-such"));
        JsonNode said = admin.post("/settings/integration/directory/placement", stated).body();
        assertThat(said.path("placed").asText()).as(said.toString()).isEqualTo(sub.toString());
        assertThat(said.path("main").path("by").asText()).isEqualTo("NAME");
        assertThat(said.path("line").get(1).path("main").asBoolean()).isTrue();
        assertThat(count(marks, main.toString())).isZero();
        stated.put("mainUnitName", "اسم لا وجود له");
        assertThat(admin.post("/settings/integration/directory/placement", stated).body().path("placed").isNull()).isTrue();
        employee("md1", "x", "قسم معروف", "NM-" + sfx);
        LDAP.modify("dn: uid=" + uid("md1") + "," + PEOPLE, "changetype: modify", "delete: departmentNumber", "-",
                "add: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: مديرية معروفة " + sfx);
        UUID who = UUID.fromString(JSON.readTree(call(signIn(uid("md1"), PASSWORD_OK).cookie(), "GET", "/me", null).body()).path("id").asText());
        assertThat(count(marks, main.toString())).as("known by itself").isEqualTo(1);
        assertThat(count(marks, sub.toString())).isZero();
        assertThat(count(marks, top.toString())).isZero();
        assertThat(resolver.unitOf(who)).isEqualTo(sub);
        JsonNode card = admin.get("/organizations/" + main + "/main-unit").body();
        assertThat(card.path("kind").asText()).as(card.toString()).isEqualTo("MAIN");
        assertThat(card.path("title").asText()).contains("بيانات الدخول");
        assertThat(admin.get("/organizations/" + sub + "/main-unit").body().path("main").path("id").asText()).isEqualTo(main.toString());
    }

    @Test
    @DisplayName("ACTING-1 without HR (ADR-160): the directory's main unit and sub-unit are compared by name with the units made by hand, no number typed; added elsewhere is «بالإنابة» from the first sign-in; the request goes to the own unit, then the system administrator; a move keeps the acting permission")
    void addedWithoutHr() throws Exception {
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, sort_order, grantable_roles)
                values ('UNIT_ACCESS_MANAGER', 'مدير صلاحيات الوحدة', array['MANAGE_ACCESS','REVIEW'], 'ORGANIZATION', false, 980, array['STATIONING_REQUESTER','POSTURE_VIEWER','FYI_RECEIVER'])
                on conflict (code) do update set permissions = excluded.permissions, grantable_roles = excluded.grantable_roles""").update();
        UUID top = org("ACTTOP", null);
        // made on the screen: a name and a place, no number, nothing from HR
        person("actAdmin", role("ACTALL", "ALL", "MANAGE_ACCESS", "CONFIGURE", "VIEW"), top);
        Api admin = login("actAdmin");
        UUID mainA = UUID.fromString(admin.post("/organizations", Map.of("name", "رئيسيّة أ", "parentId", top.toString(), "main", true)).body().path("id").asText());
        UUID mainB = UUID.fromString(admin.post("/organizations", Map.of("name", "رئيسية ب", "parentId", top.toString(), "main", true)).body().path("id").asText());
        UUID subA = UUID.fromString(admin.post("/organizations", Map.of("name", "فرع أ", "parentId", mainA.toString())).body().path("id").asText());
        UUID subB = UUID.fromString(admin.post("/organizations", Map.of("name", "فرع أ", "parentId", mainB.toString())).body().path("id").asText());

        assertThat(count("select count(*) from main_unit where organization_id = cast(:p as uuid)", mainA.toString())).isEqualTo(1);
        // an ordinary unit of the main unit's name elsewhere, and another main unit inside it with a sub-unit of the same name: neither confuses it
        admin.post("/organizations", Map.of("name", "رئيسية أ", "parentId", mainB.toString()));
        UUID inner = UUID.fromString(admin.post("/organizations", Map.of("name", "رئيسية داخلها", "parentId", mainA.toString(), "main", true)).body().path("id").asText());
        admin.post("/organizations", Map.of("name", "فرع أ", "parentId", inner.toString()));

        // two people added by user number before they ever signed in: one to their own unit, one elsewhere
        for (String n : List.of("own1", "act1")) {
            employee(n, "x", "فرع أ", "NA-" + sfx);
            LDAP.modify("dn: uid=" + uid(n) + "," + PEOPLE, "changetype: modify", "delete: departmentNumber", "-",
                    "add: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: رئيسية أ");
        }
        String own = admin.post("/access/unit-members", Map.of("organizationId", subA.toString(), "userId", uid("own1"))).body().path("personId").asText();
        String act = admin.post("/access/unit-members", Map.of("organizationId", mainB.toString(), "userId", uid("act1"))).body().path("personId").asText();
        assertThat(listed(admin, mainB, act).path("acting").asBoolean()).as("not said before it is known").isFalse();
        UUID held = membership(UUID.fromString(act), role("ACTPOST", "ORGANIZATION", "VIEW_OPERATIONAL_POSTURE"), mainB, null);
        Signed s1 = signIn(uid("own1"), PASSWORD_OK);
        Signed s2 = signIn(uid("act1"), PASSWORD_OK);
        assertThat(JSON.readTree(call(s1.cookie(), "GET", "/me", null).body()).path("id").asText()).as("the same account").isEqualTo(own);
        assertThat(JSON.readTree(call(s2.cookie(), "GET", "/me", null).body()).path("id").asText()).isEqualTo(act);
        assertThat(listed(admin, subA, own).path("acting").asBoolean()).isFalse();
        assertThat(listed(admin, mainB, act).path("acting").asBoolean()).as("added away from their own unit").isTrue();
        assertThat(listed(admin, mainB, act).path("rank").asText()).isEqualTo("نقيب");
        assertThat(resolver.unitOf(UUID.fromString(own))).isEqualTo(subA);
        assertThat(resolver.unitOf(UUID.fromString(act))).as("their own unit, not the one they act in").isEqualTo(subA);

        // their main unit is theirs too, a sub-unit of the same name under another main unit is not
        admin.post("/access/unit-members", Map.of("organizationId", mainA.toString(), "personId", own));
        admin.post("/access/unit-members", Map.of("organizationId", subB.toString(), "personId", own));
        assertThat(listed(admin, mainA, own).path("acting").asBoolean()).isFalse();
        assertThat(listed(admin, subB, own).path("acting").asBoolean()).isTrue();
        assertThat(resolver.unitOf(UUID.fromString(own))).isEqualTo(subA);

        // a slip in the directory's writing is still their units, said to the reviewer, and ends nothing
        UUID mainD = UUID.fromString(admin.post("/organizations", Map.of("name", "مديرية الخدمات العامة", "parentId", top.toString(), "main", true)).body().path("id").asText());
        UUID subD = UUID.fromString(admin.post("/organizations", Map.of("name", "قسم الإمداد والتموين", "parentId", mainD.toString())).body().path("id").asText());
        employee("near1", "x", "قسم الامداد والتمون", "ND-" + sfx);
        LDAP.modify("dn: uid=" + uid("near1") + "," + PEOPLE, "changetype: modify", "delete: departmentNumber", "-",
                "add: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: مديرية الخدامت العامة");
        UUID near = UUID.fromString(JSON.readTree(call(signIn(uid("near1"), PASSWORD_OK).cookie(), "GET", "/me", null).body()).path("id").asText());
        assertThat(resolver.unitOf(near)).isEqualTo(subD);
        assertThat(resolver.nearNames(near)).isEqualTo("مديرية الخدامت العامة — قسم الامداد والتمون");
        assertThat(resolver.nearNames(UUID.fromString(own))).isNull();
        UUID nearHeld = membership(near, role("NEARPOST", "ORGANIZATION", "VIEW_OPERATIONAL_POSTURE"), subD, null);
        LDAP.modify("dn: uid=" + uid("near1") + "," + PEOPLE, "changetype: modify", "replace: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: رئيسية ب");
        signIn(uid("near1"), PASSWORD_OK);
        assertThat(jdbc.sql("select valid_to is null from membership where id = :m").param("m", nearHeld).query(Boolean.class).single()).isTrue();

        // the sub-unit's name matches nothing: the main unit is theirs, and outside it is still acting
        LDAP.modify("dn: uid=" + uid("act1") + "," + PEOPLE, "changetype: modify", "replace: ou", "ou: اسم غير مسجل");
        signIn(uid("act1"), PASSWORD_OK);
        assertThat(resolver.unitOf(UUID.fromString(act))).isEqualTo(mainA);
        assertThat(listed(admin, mainB, act).path("acting").asBoolean()).isTrue();

        admin.post("/access/unit-members", Map.of("organizationId", inner.toString(), "personId", act));
        assertThat(listed(admin, inner, act).path("acting").asBoolean()).as("another main unit inside theirs is not theirs").isTrue();

        // someone known before being added is said to be acting at once
        employee("act2", "NB-" + sfx, "رئيسية ب", "NB-" + sfx);
        LDAP.modify("dn: uid=" + uid("act2") + "," + PEOPLE, "changetype: modify", "add: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: رئيسية ب");
        String late = JSON.readTree(call(signIn(uid("act2"), PASSWORD_OK).cookie(), "GET", "/me", null).body()).path("id").asText();
        admin.post("/access/unit-members", Map.of("organizationId", subA.toString(), "personId", late));
        assertThat(listed(admin, subA, late).path("acting").asBoolean()).isTrue();

        // their own unit changes: what they hold where they act stays, and a system administrator is not stopped
        UUID mainC = UUID.fromString(admin.post("/organizations", Map.of("name", "رئيسية ج", "parentId", top.toString())).body().path("id").asText());
        UUID left = membership(UUID.fromString(act), role("ACTOWN", "ORGANIZATION", "VIEW_OPERATIONAL_POSTURE"), mainA, null);
        LDAP.modify("dn: uid=" + uid("act1") + "," + PEOPLE, "changetype: modify", "replace: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: رئيسية ج");
        signIn(uid("act1"), PASSWORD_OK);
        assertThat(resolver.unitOf(UUID.fromString(act))).isEqualTo(mainC);
        assertThat(jdbc.sql("select valid_to is null from membership where id = :m").param("m", held).query(Boolean.class).single()).as("held where they act").isTrue();
        assertThat(jdbc.sql("select valid_to is not null from membership where id = :m").param("m", left).query(Boolean.class).single()).as("held for the unit they left").isTrue();
        assertThat(listed(admin, mainB, act).path("acting").asBoolean()).isTrue();
        // moved to the unit they were acting in: it is theirs now
        LDAP.modify("dn: uid=" + uid("act1") + "," + PEOPLE, "changetype: modify", "replace: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: رئيسية ب");
        signIn(uid("act1"), PASSWORD_OK);
        assertThat(listed(admin, mainB, act).path("acting").asBoolean()).isFalse();
        // a main unit TMRKZ does not hold is not the one they were added to
        LDAP.modify("dn: uid=" + uid("act1") + "," + PEOPLE, "changetype: modify", "replace: physicalDeliveryOfficeName", "physicalDeliveryOfficeName: رئيسية غير موجودة");
        signIn(uid("act1"), PASSWORD_OK);
        assertThat(listed(admin, mainB, act).path("acting").asBoolean()).isTrue();
    }

    private JsonNode listed(Api manager, UUID unit, String person) {
        for (JsonNode r : manager.get("/access/workspace/units/" + unit + "/matrix").body().path("people")) {
            if (r.path("id").asText().equals(person)) {
                return r;
            }
        }
        return null;
    }

    @Test
    @DisplayName("SEEN-1 whoever signs in is seen in their own unit by its access manager only, holding nothing; without a unit, by the general manager (ADR-153)")
    void seenFromTheFirstSignIn() throws Exception {
        UUID top = org("SEENTOP", null);
        UUID main = unitWithId("SEEN", top, "SEEN-" + sfx);
        UUID other = org("SEENOTHER", top);
        // the role is data of an installation, not of a migration
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, sort_order, grantable_roles)
                values ('UNIT_ACCESS_MANAGER', 'مدير صلاحيات الوحدة', array['MANAGE_ACCESS','REVIEW'], 'ORGANIZATION', false, 980, array['STATIONING_REQUESTER','POSTURE_VIEWER','FYI_RECEIVER'])
                on conflict (code) do update set permissions = excluded.permissions, grantable_roles = excluded.grantable_roles""").update();
        person("seenMgr", "UNIT_ACCESS_MANAGER", main);
        person("seenOther", "UNIT_ACCESS_MANAGER", other);
        String everywhere = role("SEENALL", "ALL", "MANAGE_ACCESS", "VIEW");
        person("seenAll", everywhere, top);
        employee("seen1", "SEEN-" + sfx, "وحدة", "SEEN-" + sfx);
        Api mgr = login("seenMgr");
        Api outsider = login("seenOther");
        assertThat(mgr.get("/access/new-user/search?q=" + uid("seen1")).body().path("people")).as("not before they sign in").isEmpty();

        Signed s = signIn(uid("seen1"), PASSWORD_OK);
        assertThat(s.status()).as(String.valueOf(s.body())).isEqualTo(200);
        String id = JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("id").asText();
        JsonNode row = listed(mgr, main, id);
        assertThat(row).as("in the unit's list at once").isNotNull();
        assertThat(row.path("signedIn").asBoolean()).isTrue();
        assertThat(row.path("added").asBoolean()).isFalse();
        assertThat(row.path("effective").asInt()).isZero();
        assertThat(row.path("asking").isNull()).isTrue();
        assertThat(mgr.get("/access/new-user/search?q=" + uid("seen1")).body().path("people")).hasSize(1);
        assertThat(mgr.get("/access/workspace/people/" + id).status()).isEqualTo(200);
        assertThat(JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("permissions").size()).as("seen, and given nothing").isZero();

        // another unit's manager is told nothing, in the list, the search or the card; and never of those without a unit
        assertThat(outsider.get("/access/new-user/search?q=" + uid("seen1")).body().path("people")).isEmpty();
        assertThat(outsider.get("/access/workspace/people/" + id).status()).isIn(403, 404);
        assertThat(mgr.get("/access/workspace/without-unit").status()).isEqualTo(403);

        // taken out of the unit by its manager: gone until the next sign-in
        assertThat(mgr.post("/access/unit-members", Map.of("organizationId", main.toString(), "personId", id)).status()).isEqualTo(200);
        assertThat(mgr.post("/access/unit-members/" + id + "/end", Map.of("organizationId", main.toString(), "reason", "لم يعد يعمل معنا")).status()).isLessThan(300);
        assertThat(listed(mgr, main, id)).isNull();
        signIn(uid("seen1"), PASSWORD_OK);
        assertThat(listed(mgr, main, id)).isNotNull();

        // no unit here: the general manager sees them with what the directory states, until the unit exists
        employee("seen2", "SEEN-NONE-" + sfx, "وحدة غير مسجلة", "SEEN-NONE-" + sfx);
        s = signIn(uid("seen2"), PASSWORD_OK);
        String lost = JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("id").asText();
        Api all = login("seenAll");
        JsonNode none = all.get("/access/workspace/without-unit").body();
        assertThat(none.findValuesAsText("id")).contains(lost).doesNotContain(id);
        assertThat(none.findValuesAsText("statedUnitId")).contains("SEEN-NONE-" + sfx);
        UUID late = unitWithId("SEENLATE", top, "SEEN-NONE-" + sfx);
        assertThat(all.get("/access/workspace/without-unit").body().findValuesAsText("id")).doesNotContain(lost);
        assertThat(listed(all, late, lost)).isNotNull();
    }

    @Test
    @DisplayName("REFRESH-1 whoever is registered already gets the directory's data without signing in; no permission, no move; the first administrator too (ADR-159)")
    void registeredPeopleReadAgain() throws Exception {
        UUID top = org("RFTOP", null);
        UUID main = unitWithId("RF", top, "RF-" + sfx);
        person("rfAdmin", role("RFALL", "ALL", "MANAGE_ACCESS", "CONFIGURE", "VIEW"), top);
        person("rfMgr", role("RFMGR", "ORGANIZATION", "MANAGE_ACCESS", "CONFIGURE", "VIEW"), main);
        Api admin = login("rfAdmin");
        // added by their user number, never signed in: no number, rank or position, as in the owner's table
        employee("rf1", "RF-" + sfx, "وحدة", "RF-" + sfx);
        UUID added = UUID.randomUUID();
        jdbc.sql("insert into person(id, employee_no, display_name, username, status, source) values (:id, :e, :l, :l, 'ACTIVE', 'LOCAL')")
                .param("id", added).param("e", "USER-" + uid("rf1")).param("l", uid("rf1")).update();
        membership(added, "REQUESTER", main, null);
        // the first administrator: linked by the first sign-in, whose data was never kept
        employee("rf2", "RF-" + sfx, "وحدة", "RF-" + sfx);
        UUID boot = UUID.randomUUID();
        jdbc.sql("insert into person(id, employee_no, display_name, status, source, bootstrap) values (:id, :e, 'مدير أول', 'ACTIVE', 'LOCAL', true)")
                .param("id", boot).param("e", "BOOTSTRAP-" + uid("rf2")).update();
        membership(boot, "REQUESTER", main, null);
        // registered, and the directory does not know them
        UUID gone = UUID.randomUUID();
        jdbc.sql("insert into person(id, employee_no, display_name, username, status, source) values (:id, :e, :l, :l, 'ACTIVE', 'LOCAL')")
                .param("id", gone).param("e", "USER-" + uid("rfgone")).param("l", uid("rfgone")).update();
        JsonNode before = listed(admin, main, added.toString());
        assertThat(before.path("withoutHr").asBoolean()).isTrue();
        assertThat(before.path("rank").isNull()).isTrue();
        long grants = count("select count(*) from membership where person_id = :p", added);

        assertThat(login("rfMgr").post("/settings/integration/directory/refresh", Map.of()).status()).as("one unit's manager may not").isEqualTo(403);
        Res r = admin.post("/settings/integration/directory/refresh", Map.of());
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(200);
        assertThat(r.body().path("updated").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(r.body().path("left").asInt()).isZero();
        assertThat(r.body().path("skippedCount").asInt()).isPositive();

        for (UUID p : java.util.List.of(added, boot)) {
            JsonNode row = listed(admin, main, p.toString());
            assertThat(row.path("rank").asText()).as(row.toString()).isEqualTo("نقيب");
            assertThat(row.path("position").asText()).isEqualTo("ضابط عمليات");
            assertThat(row.path("employeeNo").asText()).isEqualTo("E-" + uid(p.equals(added) ? "rf1" : "rf2"));
            assertThat(row.path("withoutHr").asBoolean()).isFalse();
            assertThat(row.path("signedIn").asBoolean()).as("read, not signed in").isFalse();
        }
        assertThat(listed(admin, main, added.toString()).path("displayName").asText()).isEqualTo("موظف rf1");
        assertThat(count("select count(*) from membership where person_id = :p", added)).isEqualTo(grants);

        // the unit in the directory changes: the refresh leaves it to their own sign-in
        UUID next = unitWithId("RFNEXT", top, "RFNEXT-" + sfx);
        Signed s = signIn(uid("rf1"), PASSWORD_OK);
        assertThat(s.status()).as(String.valueOf(s.body())).isEqualTo(200);
        assertThat(resolver.unitOf(added)).isEqualTo(main);
        LDAP.modify("dn: uid=" + uid("rf1") + "," + PEOPLE, "changetype: modify", "replace: departmentNumber", "departmentNumber: RFNEXT-" + sfx, "-",
                "replace: employeeType", "employeeType: رائد");
        assertThat(admin.post("/settings/integration/directory/refresh", Map.of()).status()).isEqualTo(200);
        assertThat(resolver.of(added).rank()).isEqualTo("رائد");
        assertThat(resolver.unitOf(added)).isEqualTo(main);
        signIn(uid("rf1"), PASSWORD_OK);
        assertThat(resolver.unitOf(added)).isEqualTo(next);
    }

    @Test
    @DisplayName("REFRESH-2 with HR in force, a person HR has no record of still shows the directory's rank and position (ADR-159)")
    void directoryDataWhileHrIsInForce() throws Exception {
        employee("rf3", "RFX-" + sfx, "وحدة", "RFX-" + sfx);
        Signed s = signIn(uid("rf3"), PASSWORD_OK);
        UUID id = UUID.fromString(JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("id").asText());
        jdbc.sql("update hr_source set enabled = true").update();
        assertThat(resolver.mode()).isEqualTo(ae.mover.security.EmploymentContextResolver.Source.ORACLE);
        assertThat(resolver.of(id).rank()).isEqualTo("نقيب");
        assertThat(resolver.of(id).position()).isEqualTo("ضابط عمليات");
        jdbc.sql("update hr_source set enabled = false").update();
    }

    @Test
    @DisplayName("AUTH-02: a Unit ID TMRKZ does not hold signs the person in with nothing; no unit is created; the request waits for the unit")
    void unknownUnit() throws Exception {
        String unknown = "U-NONE-" + sfx;
        employee("new2", unknown, "وحدة غير مهيأة " + sfx, "M-NONE-" + sfx);
        long units = jdbc.sql("select count(*) from organization").query(Long.class).single();
        Signed s = signIn(uid("new2"), PASSWORD_OK);
        assertThat(s.status()).as(String.valueOf(s.body())).isEqualTo(200);
        assertThat(jdbc.sql("select count(*) from organization").query(Long.class).single()).as("the directory never creates a unit").isEqualTo(units);
        assertThat(count("select count(*) from organization where source_external_id = :p", unknown)).isZero();
        assertThat(count("select count(*) from organization where name = :p", "وحدة غير مهيأة " + sfx)).isZero();
        assertThat(JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("permissions").size()).isZero();

        JsonNode mine = JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body());
        JsonNode who = mine.path("identity");
        assertThat(who.path("unitConfigured").asBoolean()).isFalse();
        assertThat(who.path("statedUnitId").asText()).isEqualTo(unknown);
        assertThat(who.path("statedUnitName").asText()).isEqualTo("وحدة غير مهيأة " + sfx);
        assertThat(who.path("unit").isNull()).isTrue();
        assertThat(mine.path("unit").isNull()).isTrue();

        // the access request is refused until the unit exists in TMRKZ's tree
        jdbc.sql("update request_type set active = false where kind = 'ACCESS'").update();
        String type = requestType("ACCESS", finalOnly(), null);
        try {
            HttpResponse<String> refused = call(s.cookie(), "POST", "/access-requests",
                    Map.of("roles", List.of("REQUESTER"), "reason", "أحتاج صلاحية لعملي في الوحدة"));
            assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
            JsonNode body = JSON.readTree(refused.body());
            assertThat(body.path("details").path("reason").asText()).isEqualTo("UNIT_NOT_CONFIGURED");
            assertThat(body.path("message").asText()).contains("تم التحقق من هويتك، لكن وحدتك التنظيمية غير مهيأة في النظام");
            assertThat(count("select count(*) from access_request where person_id = :p",
                    UUID.fromString(JSON.readTree(call(s.cookie(), "GET", "/me", null).body()).path("id").asText()))).isZero();

            // an administrator registers the unit under that Unit ID: what the directory stated now resolves, by ID only
            unitWithId("LATE", null, unknown);
            JsonNode now = JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body());
            assertThat(now.path("identity").path("unitConfigured").asBoolean()).isTrue();
            assertThat(now.path("identity").path("unit").asText()).isEqualTo("جهة LATE");
            assertThat(now.path("identity").path("statedUnitId").isNull()).isTrue();
        } finally {
            jdbc.sql("update request_type set active = false where code = :c").param("c", type).update();
        }
    }

    @Test
    @DisplayName("AUTH-03, AUTH-04: a zero-access person reaches no application API; being placed in a unit (even one holding a unit grant) gives nothing")
    void zeroAccessReachesNothing() throws Exception {
        UUID unit = unitWithId("ZA", null, "Z-" + sfx);
        UUID granter = person("granter", "SYSTEM_ADMIN", unit);
        // «موروثة من الوحدة» reaches only the users added to the unit (ADR-066), never someone the directory places there
        jdbc.sql("insert into unit_grant(id, organization_id, role_code, valid_from, granted_by) values (:id, :o, 'REQUESTER', now(), :by)")
                .param("id", UUID.randomUUID()).param("o", unit).param("by", granter).update();
        employee("new3", "Z-" + sfx, "وحدة", "Z-" + sfx);
        Signed s = signIn(uid("new3"), PASSWORD_OK);
        assertThat(s.status()).as(String.valueOf(s.body())).isEqualTo(200);
        JsonNode me = JSON.readTree(call(s.cookie(), "GET", "/me", null).body());
        assertThat(me.path("permissions").size()).isZero();
        assertThat(me.path("grants").size()).isZero();
        assertThat(JSON.readTree(call(s.cookie(), "GET", "/access-requests/mine", null).body()).path("identity").path("unit").asText())
                .as("placed in the unit, for structure only").isEqualTo("جهة ZA");
        for (String path : List.of("/sites", "/requests", "/tasks", "/hr/status", "/identity-issues", "/stationing/current", "/organizations")) {
            HttpResponse<String> r = call(s.cookie(), "GET", path, null);
            assertThat(r.statusCode()).as(path).isEqualTo(403);
            assertThat(JSON.readTree(r.body()).path("code").asText()).as(path).isEqualTo("NO_EFFECTIVE_ACCESS");
        }
        assertThat(call(s.cookie(), "POST", "/sites", Map.of("name", "موقع")).statusCode()).isEqualTo(403);
        // their own notifications can be read and removed (ADR-175)
        assertThat(call(s.cookie(), "POST", "/notifications/read-all", Map.of()).statusCode()).isEqualTo(204);
        assertThat(call(s.cookie(), "POST", "/notifications/read-link", Map.of("link", "#requestAccess")).statusCode()).isEqualTo(204);
        assertThat(call(s.cookie(), "DELETE", "/notifications", null).statusCode()).isEqualTo(204);
        // only who they are, the access-request page and signing out
        assertThat(call(s.cookie(), "GET", "/access-requests/mine", null).statusCode()).isEqualTo(200);
        assertThat(call(s.cookie(), "GET", "/me", null).statusCode()).isEqualTo(200);
        assertThat(call(s.cookie(), "POST", "/auth/logout", Map.of()).statusCode()).isEqualTo(200);
    }
}
