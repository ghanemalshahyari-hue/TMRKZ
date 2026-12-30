package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.SimpleBindRequest;
import com.unboundid.util.ssl.KeyStoreKeyManager;
import com.unboundid.util.ssl.SSLUtil;
import com.unboundid.util.ssl.TrustAllTrustManager;

import ae.mover.security.DirectoryAuthenticator;
import ae.mover.security.DirectoryAuthenticator.DirectoryException;
import ae.mover.security.DirectoryAuthenticator.Failure;
import ae.mover.security.LdapProperties;

/**
 * ADR-100 (owner, 24 Nov 2026: «it should allow anyone who has LDAP credentials … every time the app fails as it asks for bind»):
 * sign-in with no service account against a fictional directory that behaves as Active Directory does — it accepts a simple bind
 * as {@code user@dnsDomain}, its people are {@code user} objects with {@code sAMAccountName}, {@code userPrincipalName} and a
 * binary {@code objectGUID}, and they have neither {@code uid} nor {@code entryUUID}. No Spring context or database is needed.
 */
class ActiveDirectoryDirectBindTest {

    private static final String BASE = "dc=corp,dc=test";
    private static final String STAFF = "ou=Staff," + BASE;
    private static final String PASSWORD = "Ad#Direct-Pass-1";
    private static final byte[] GUID = HexFormat.of().parseHex("0f1e2d3c4b5a69788796a5b4c3d2e1f0");
    /** As AD: a bind name user@domain names the entry with that userPrincipalName (or sAMAccountName@dnsDomain). */
    private static final Map<String, String> UPN = new ConcurrentHashMap<>();
    private static InMemoryDirectoryServer ldap;
    private static Path caDir;

    @BeforeAll
    static void directory() throws Exception {
        Path dir = Files.createTempDirectory("tmrkz-ad");
        File keystore = dir.resolve("ad.p12").toFile();
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        DirectorySignInIT.run(keytool, "-genkeypair", "-alias", "ad", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2", "-keystore", keystore.getPath(),
                "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit");
        caDir = Files.createDirectories(dir.resolve("ca"));
        DirectorySignInIT.run(keytool, "-exportcert", "-rfc", "-alias", "ad", "-keystore", keystore.getPath(), "-storetype", "PKCS12",
                "-storepass", "changeit", "-file", caDir.resolve("ad-ca.pem").toString());

        InMemoryDirectoryServerConfig cfg = new InMemoryDirectoryServerConfig(BASE);
        cfg.setSchema(null); // AD's own attribute names, without loading AD's schema
        cfg.setGenerateOperationalAttributes(false); // AD has no entryUUID: only the objectGUID of each entry
        cfg.addInMemoryOperationInterceptor(new InMemoryOperationInterceptor() {
            @Override
            public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest request) {
                SimpleBindRequest r = request.getRequest();
                String name = r.getBindDN();
                if (name.indexOf('@') > 0 && name.indexOf('=') < 0) {
                    // an unknown account is AD's "invalid credentials" (49), as a wrong password is
                    String dn = UPN.getOrDefault(name.toLowerCase(Locale.ROOT), "cn=no such account," + BASE);
                    request.setRequest(new SimpleBindRequest(dn, r.getPassword().getValue()));
                }
            }
        });
        SSLUtil server = new SSLUtil(new KeyStoreKeyManager(keystore, "changeit".toCharArray(), "PKCS12", "ad"), new TrustAllTrustManager());
        cfg.setListenerConfigs(InMemoryListenerConfig.createLDAPConfig("ldap", InetAddress.getLoopbackAddress(), 0,
                server.createSSLSocketFactory()));
        ldap = new InMemoryDirectoryServer(cfg);
        ldap.add("dn: " + BASE, "objectClass: top", "objectClass: domain", "dc: corp");
        ldap.add("dn: " + STAFF, "objectClass: top", "objectClass: organizationalUnit", "ou: Staff");
        person("Jane Doe", "jdoe", "jdoe@corp.test", "5001", GUID);
        // a UPN prefix that differs from the account name: AD accepts sAMAccountName@dnsDomain as well
        person("Sam Other", "u12345", "sam.other@corp.test", "5002", HexFormat.of().parseHex("00112233445566778899aabbccddeeff"));
        // people sign in with their user number: as the account name itself, or as the UPN of an account named otherwise
        person("Number Account", "7001", "number.account@corp.test", "7001", HexFormat.of().parseHex("00000000000000000000000000007001"));
        person("Number Upn", "nupn", "7002@corp.test", "7002", HexFormat.of().parseHex("00000000000000000000000000007002"));
        // somebody whose number is another account's name
        person("Outside", "7003", "outside@corp.test", "9999", HexFormat.of().parseHex("00000000000000000000000000009999"));
        person("Victim", "victim", "victim@corp.test", "7003", HexFormat.of().parseHex("00000000000000000000000000007003"));
        ldap.startListening();
    }

    private static void person(String cn, String sam, String upn, String number, byte[] guid) throws Exception {
        String dn = "cn=" + cn + "," + STAFF;
        Entry e = new Entry(dn);
        e.addAttribute("objectClass", "top", "person", "organizationalPerson", "user");
        e.addAttribute("cn", cn);
        e.addAttribute("displayName", cn);
        e.addAttribute("employeeID", number);
        e.addAttribute("MilMainUnit", "77");
        e.addAttribute("MilCurrentUnitName", "Main unit 77");
        e.addAttribute("MilOriginalUnitName", "Sub unit");
        e.addAttribute("MilOccupation", "Position");
        e.addAttribute("sn", "Known as " + sam);
        e.addAttribute("MilRankName", "Rank of " + sam);
        e.addAttribute("sAMAccountName", sam);
        e.addAttribute("userPrincipalName", upn);
        e.addAttribute("objectGUID", guid);
        e.addAttribute("MilNumber", "M-" + sam);
        e.addAttribute("userPassword", PASSWORD);
        ldap.add(e);
        UPN.put(upn.toLowerCase(Locale.ROOT), dn);
        UPN.put((sam + "@corp.test").toLowerCase(Locale.ROOT), dn);
    }

    @AfterAll
    static void stop() {
        if (ldap != null) {
            ldap.shutDown(true);
        }
    }

    private static LdapProperties props(String bindDn, String bindPassword, String user, String uuid, String cls, String emp,
                                        String usersDn, String domain) {
        return new LdapProperties("ldap://localhost:" + ldap.getListenPort(), true, bindDn, bindPassword, usersDn, user, uuid, emp,
                cls, caDir.toString(), null, 3000, 5000, 0, 0, null, null, null, null, null, null, null, domain);
    }

    /** What a VM's .env still says after the standard directory: uid / entryUUID / inetOrgPerson, and no service account. */
    private static LdapProperties leftover() {
        return props(null, null, "uid", "entryUUID", "inetOrgPerson", "employeeNumber", BASE, null);
    }

    @Test
    @DisplayName("ADR-100: with no service account and no domain, people bind as user@<DC= parts of the base>; that is configured")
    void derivedDomain() {
        LdapProperties p = leftover();
        assertThat(p.configured()).isTrue();
        assertThat(p.direct()).isTrue();
        assertThat(p.upnSuffix()).isEqualTo("corp.test");
        assertThat(LdapProperties.domainOf("OU=Staff,DC=Corp,DC=Example,DC=com")).isEqualTo("Corp.Example.com");
        assertThat(LdapProperties.domainOf("ou=people,o=org")).isNull();
        // an explicit LDAP_DOMAIN wins; a complete service account keeps the search-first profile (ADR-016) unchanged
        assertThat(props(null, null, "uid", "entryUUID", "inetOrgPerson", "employeeNumber", BASE, "corp.example").upnSuffix())
                .isEqualTo("corp.example");
        LdapProperties service = props("cn=svc," + BASE, "secret", "uid", "entryUUID", "inetOrgPerson", "employeeNumber", BASE, null);
        assertThat(service.direct()).isFalse();
        assertThat(service.configured()).isTrue();
        assertThatThrownBy(() -> props(null, null, "uid", "entryUUID", "inetOrgPerson", "employeeNumber", BASE, "bad domain!"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("ADR-100: AD signs in with its own names even when the settings still name uid/entryUUID/inetOrgPerson")
    void leftoverStandardNames() throws Exception {
        DirectoryAuthenticator auth = new DirectoryAuthenticator(leftover());
        DirectoryAuthenticator.DirectoryUser u = auth.authenticate("jdoe", PASSWORD);
        assertThat(u.uuid()).isEqualTo(HexFormat.of().formatHex(GUID));
        assertThat(u.username()).isEqualTo("jdoe");
        assertThat(u.displayName()).isEqualTo("Known as jdoe");
        assertThat(u.employeeNumber()).as("employeeNumber is not on the entry: MilNumber").isEqualTo("M-jdoe");
        // saved while MilCurrentUnitName was taken for the person's own unit: it is the main unit's name
        LdapProperties before = new LdapProperties("ldaps://x", false, null, null, STAFF, "sAMAccountName", "objectGUID", "MilNumber", "user", null,
                null, 0, 0, 0, 0, null, "MilCurrentUnitName", null, null, null, null, null, "corp.test");
        assertThat(before.unitNameAttribute()).isEqualTo("MilOriginalUnitName");
        assertThat(before.mainUnitNameAttribute()).isEqualTo("MilCurrentUnitName");
        // the forms people type: the NetBIOS-prefixed login and user@domain are the same person
        assertThat(auth.authenticate("CORP\\jdoe", PASSWORD).uuid()).isEqualTo(u.uuid());
        assertThat(auth.authenticate("jdoe@corp.test", PASSWORD).uuid()).isEqualTo(u.uuid());
        assertThat(auth.authenticate("jdoe@CORP.TEST", PASSWORD).uuid()).isEqualTo(u.uuid());
        // an account whose UPN prefix differs from its sAMAccountName
        assertThat(auth.authenticate("u12345", PASSWORD).username()).isEqualTo("u12345");
        // step-up: the same bind again, and the entry must carry the linked identifier
        assertThat(auth.reauthenticate(u.uuid(), "jdoe", PASSWORD).uuid()).isEqualTo(u.uuid());
        assertThatThrownBy(() -> auth.reauthenticate("00112233445566778899aabbccddeeff", "jdoe", PASSWORD))
                .isInstanceOfSatisfying(DirectoryException.class, e -> assertThat(e.failure()).isEqualTo(Failure.INVALID_CREDENTIALS));
    }

    @Test
    @DisplayName("ADR-100: a wrong password, an unknown login, another domain and an empty password get the one refusal")
    void refusals() {
        DirectoryAuthenticator auth = new DirectoryAuthenticator(leftover());
        for (String[] c : new String[][]{{"jdoe", "wrong"}, {"nobody", PASSWORD}, {"jdoe@other.test", PASSWORD}, {"jdoe", ""},
                {"jd)(uid=*", PASSWORD}}) {
            assertThatThrownBy(() -> auth.authenticate(c[0], c[1]))
                    .isInstanceOfSatisfying(DirectoryException.class, e -> assertThat(e.failure()).isEqualTo(Failure.INVALID_CREDENTIALS));
        }
    }

    @Test
    @DisplayName("ADR-100: the Active Directory preset (sAMAccountName / objectGUID / user, MilNumber) with no service account")
    void adPreset() throws Exception {
        DirectoryAuthenticator auth = new DirectoryAuthenticator(
                props(null, null, "sAMAccountName", "objectGUID", "user", "MilNumber", STAFF, "corp.test"));
        DirectoryAuthenticator.DirectoryUser u = auth.authenticate("jdoe", PASSWORD);
        assertThat(u.uuid()).isEqualTo(HexFormat.of().formatHex(GUID));
        assertThat(u.employeeNumber()).isEqualTo("M-jdoe");
        assertThat(auth.reauthenticate(u.uuid(), "jdoe", PASSWORD).username()).isEqualTo("jdoe");
    }

    @Test
    @DisplayName("ADR-152: people sign in with employeeID, and the login kept is that number; it never leads to another account")
    void userNumber() throws Exception {
        for (String attribute : new String[]{"employeeID", "sAMAccountName", "uid"}) {
            DirectoryAuthenticator auth = new DirectoryAuthenticator(props(null, null, attribute, "objectGUID", "user", "MilNumber", STAFF, "corp.test"));
            assertThat(auth.authenticate("7001", PASSWORD).username()).isEqualTo("7001");
            DirectoryAuthenticator.DirectoryUser byUpn = auth.authenticate("7002", PASSWORD);
            assertThat(byUpn.username()).isEqualTo("7002");
            assertThat(auth.reauthenticate(byUpn.uuid(), byUpn.username(), PASSWORD).uuid()).isEqualTo(byUpn.uuid());
            assertThat(auth.authenticate("jdoe", PASSWORD).username()).isEqualTo("jdoe");
            // 7003 signs in as the account of that name, not as the person whose number it is
            assertThat(auth.authenticate("7003", PASSWORD).dn()).startsWith("cn=Outside");
        }
        // a service account finds the entry by the number, whatever the account is called
        DirectoryAuthenticator service = new DirectoryAuthenticator(
                props("cn=Jane Doe," + STAFF, PASSWORD, "employeeID", "objectGUID", "user", "MilNumber", STAFF, null));
        assertThat(service.authenticate("5002", PASSWORD).username()).isEqualTo("5002");
    }

    private static List<String> values(DirectoryAuthenticator.InspectResult r, String name) {
        return r.attributes().stream().filter(x -> x.name().equalsIgnoreCase(name)).findFirst().orElseThrow().values();
    }

    @Test
    @DisplayName("ADR-152: every variable of the test user is shown, and a wrong field name is found out instead of hiding the entry")
    void inspection() {
        DirectoryAuthenticator auth = new DirectoryAuthenticator(leftover());
        DirectoryAuthenticator.InspectResult r = auth.inspect(leftover(), "jdoe", PASSWORD);
        assertThat(r.ok()).isTrue();
        assertThat(r.step()).isEqualTo("USER_BIND");
        assertThat(values(r, "MilNumber")).containsExactly("M-jdoe");
        assertThat(r.attributes()).noneMatch(x -> x.name().equalsIgnoreCase("userPassword"));
        assertThat(values(r, "objectGUID")).containsExactly(HexFormat.of().formatHex(GUID));

        // a service account, and a login attribute this directory does not have: a sign-in finds nobody, the inspection does
        LdapProperties wrong = props("cn=Jane Doe," + STAFF, PASSWORD, "uid", "entryUUID", "inetOrgPerson", "employeeNumber", STAFF, null);
        r = auth.inspect(wrong, "u12345", null);
        assertThat(r.ok()).isTrue();
        assertThat(r.step()).isEqualTo("FOUND_OTHERWISE");
        assertThat(values(r, "sAMAccountName")).containsExactly("u12345");
        assertThat(values(r, "objectGUID")).containsExactly("00112233445566778899aabbccddeeff");

        assertThat(auth.inspect(leftover(), "jdoe", "wrong").step()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(auth.inspect(wrong, "nobody", null).step()).isEqualTo("NO_ENTRY");
    }

    @Test
    @DisplayName("ADR-152: the attribute chosen for the name is the name that is read; one the entry lacks falls back to displayName; none chosen: sn, and the rank from MilRankName")
    void chosenName() throws Exception {
        for (String[] c : new String[][]{{"MilNumber", "M-jdoe"}, {"NoSuchName", "Jane Doe"}, {null, "Known as jdoe"}, {"displayName", "Jane Doe"}}) {
            LdapProperties p = new LdapProperties("ldap://localhost:" + ldap.getListenPort(), true, null, null, STAFF, "sAMAccountName", "objectGUID",
                    "MilNumber", "user", caDir.toString(), null, 3000, 5000, 0, 0, null, null, null, null, null, null, null, "corp.test", c[0], null);
            DirectoryAuthenticator.DirectoryUser u = new DirectoryAuthenticator(p).authenticate("jdoe", PASSWORD);
            assertThat(u.displayName()).isEqualTo(c[1]);
            assertThat(u.profile().rank()).isEqualTo("Rank of jdoe");
            assertThat(u.profile().mainUnitId()).isEqualTo("77");
            assertThat(u.profile().mainUnitName()).isEqualTo("Main unit 77");
            assertThat(u.profile().unitName()).isEqualTo("Sub unit");
            assertThat(u.profile().position()).isEqualTo("Position");
            assertThat(u.profile().unitId()).isNull();
        }
    }

    @Test
    @DisplayName("ADR-159: with no service account, one person's own bind reads everyone registered again; whoever does not match is told why")
    void readEveryoneAgain() throws Exception {
        DirectoryAuthenticator auth = new DirectoryAuthenticator(props(null, null, "employeeID", "objectGUID", "user", "MilNumber", STAFF, "corp.test"));
        Map<String, String> got = new java.util.LinkedHashMap<>();
        List<DirectoryAuthenticator.Target> people = List.of(new DirectoryAuthenticator.Target(null, "u12345", null),
                new DirectoryAuthenticator.Target(null, "5002", "00112233445566778899aabbccddeeff"), new DirectoryAuthenticator.Target(null, "nobody", null),
                new DirectoryAuthenticator.Target(null, "jdoe", "00112233445566778899aabbccddeeff"), new DirectoryAuthenticator.Target(null, "7003", null));
        DirectoryAuthenticator.EachRead keep = (t, u, why) -> got.put(t.login(), u == null ? why : u.profile().rank() + "/" + u.profile().position() + "/" + u.employeeNumber());
        auth.readEach("jdoe", PASSWORD, people, java.time.Duration.ofSeconds(20), keep);
        assertThat(got).containsEntry("u12345", "Rank of u12345/Position/M-u12345").containsEntry("5002", "Rank of u12345/Position/M-u12345")
                .containsEntry("nobody", "NOT_FOUND").containsEntry("jdoe", "OTHER_ENTRY").containsEntry("7003", "AMBIGUOUS");
        assertThatThrownBy(() -> auth.readEach("jdoe", "wrong", people, java.time.Duration.ofSeconds(20), keep))
                .isInstanceOfSatisfying(DirectoryException.class, e -> assertThat(e.failure()).isEqualTo(Failure.INVALID_CREDENTIALS));
        assertThatThrownBy(() -> auth.readEach(null, null, people, java.time.Duration.ofSeconds(20), keep))
                .isInstanceOfSatisfying(DirectoryException.class, e -> assertThat(e.failure()).isEqualTo(Failure.NOT_CONFIGURED));
    }
}
