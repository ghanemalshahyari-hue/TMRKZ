package ae.mover.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Json;
import ae.mover.hr.HrSettingsCipher;

/**
 * «إعدادات التكامل» (owner, 20 Nov 2026; ADR-092), as MOVER's integration settings page: the enterprise directory of the
 * manual sign-in and the Keycloak of the automatic button, entered by whoever configures the system, kept in the database
 * (secrets encrypted with TMRKZ's own key) and applied at once — no restart, no edit of {@code .env}. Nothing saved, or a
 * saved section switched off: the {@code .env} values apply as before, so an installation that was configured through
 * {@code .env} keeps working. The platform accounts' local Keycloak and the HR source are not here.
 *
 * <p>The directory is described as MOVER describes it — server, port, LDAPS or StartTLS, the sign-in domain (each person
 * binds as {@code user@domain}), the search base, the CA certificate — and turned into TMRKZ's {@link LdapProperties}
 * (a direct-bind pattern {@code {username}@domain}; or, with no domain, a read-only service account that finds the entry
 * first). Keycloak is described as MOVER describes it — server address, realm, client, secret, internal address, issuer,
 * return address, CA — and turned into the automatic provider of {@link OidcProperties}.
 */
@Service
public class IntegrationSettingsService {

    private static final Logger log = LoggerFactory.getLogger(IntegrationSettingsService.class);
    private static final Pattern HOST = Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9.-]{0,252}[A-Za-z0-9])?$");
    private static final Pattern DOMAIN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9.-]{0,252}$");
    private static final Pattern REALM = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$");
    private static final Pattern CLAIM = Pattern.compile("^[A-Za-z][A-Za-z0-9_.-]{0,63}$");
    private static final Set<String> MODES = Set.of("ldaps", "starttls");

    /** The directory section as the screen shows it; {@code bindPassword} is write-only (null keeps the stored one). */
    public record Directory(Boolean enabled, String server, Integer port, String securityMode, String domain, String baseDn,
                            String bindDn, String bindPassword, String usernameAttribute, String uuidAttribute,
                            String employeeNumberAttribute, String userObjectClass, String rankAttribute, String positionAttribute,
                            String unitIdAttribute, String unitNameAttribute, String mainUnitIdAttribute, String caCertificatesPem,
                            Integer timeoutSeconds, String displayNameAttribute, String mainUnitNameAttribute) {

        @Override
        public String toString() {
            return "Directory[" + server + ":" + port + " " + securityMode + "]"; // never the password
        }
    }

    /**
     * The Keycloak section as the screen shows it, with MOVER's fields; {@code clientSecret} is write-only (null keeps the stored
     * one; none at all is a public client). {@code allowHttp} is null only on a section saved before the switch existed: its
     * address keeps working, and the next save asks for the switch.
     */
    public record Oidc(Boolean enabled, String serverUrl, String realm, String clientId, String clientSecret, String internalUrl,
                       String issuer, String redirectUri, String caCertificatesPem, String label, String usernameClaim, String scope,
                       Integer timeoutSeconds, Boolean allowHttp) {

        static Oidc empty() {
            return new Oidc(true, null, null, null, null, null, null, null, null, null, null, null, null, null);
        }

        /** What is kept as plain settings: everything but the secret. */
        Oidc withoutSecret() {
            return new Oidc(enabled, serverUrl, realm, clientId, null, internalUrl, issuer, redirectUri, caCertificatesPem, label, usernameClaim,
                    scope, timeoutSeconds, allowHttp);
        }

        Oidc withCa(String pem) {
            return new Oidc(enabled, serverUrl, realm, clientId, clientSecret, internalUrl, issuer, redirectUri, pem, label, usernameClaim, scope,
                    timeoutSeconds, allowHttp);
        }

        @Override
        public String toString() {
            return "Oidc[" + serverUrl + " " + realm + " " + clientId + "]"; // never the secret
        }
    }

    /**
     * «المساعد الذكي» (ADR-056, owner 20 Nov 2026): the model server the assistant asks (any kind, ADR-176), replacing the
     * {@code TMRKZ_AI_*} environment values without a restart. {@code apiKey} is write-only (null keeps the stored one);
     * the saved {@code enabled} wins over the environment. {@code readFiles}: whether «قراءة الملفات» may send files to this server (on unless switched off, ADR-147).
     */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Assistant(Boolean enabled, String baseUrl, String model, String apiKey, Integer timeoutSeconds, Boolean readFiles) {

        public Assistant(Boolean enabled, String baseUrl, String model, String apiKey, Integer timeoutSeconds) {
            this(enabled, baseUrl, model, apiKey, timeoutSeconds, null);
        }

        @Override
        public String toString() {
            return "Assistant[" + baseUrl + " " + model + "]"; // never the api key
        }
    }

    /** The issuing certificates trusted for the environment's directory (ADR-144); a saved section keeps its own list. */
    private record DirectoryCa(String caCertificatesPem) {
    }

    /** The issuing certificates trusted for the model server alone (ADR-174), kept apart from its section: both survive the other's removal. */
    private record AssistantCa(String caCertificatesPem) {
    }

    private record Stored<T>(T form, String secret, UUID updatedBy, java.time.Instant updatedAt, String secretError) {
    }

    private record Effective(long version, LdapProperties ldap, OidcProperties oidc, String oidcLabel, SSLContext ssl, HttpClient http,
                             HttpClient modelHttp) {
    }

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final AuditService audit;
    private final HrSettingsCipher cipher;
    private final LdapProperties envLdap;
    private final OidcProperties envOidc;
    private final AssistantEnv envAssistant;
    private final AtomicLong version = new AtomicLong(1);
    private volatile Effective effective;
    private final Path inventory;
    private volatile String installed = "";
    private volatile java.nio.file.attribute.FileTime installedAt;

    public IntegrationSettingsService(JdbcClient jdbc, Json json, Clock clock, AuditService audit, HrSettingsCipher cipher,
                                      LdapProperties envLdap, OidcProperties envOidc, AssistantEnv envAssistant,
                                      @Value("${tmrkz.update.dir:/update}") String updateDir) {
        this.inventory = Path.of(updateDir).resolve("certificate-inventory.json");
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.cipher = cipher;
        this.envLdap = envLdap;
        this.envOidc = envOidc;
        this.envAssistant = envAssistant;
    }

    /**
     * The {@code TMRKZ_AI_*} environment values, read once at startup; the saved assistant settings sit in front of them
     * (owner, 20 Nov 2026). Defined as a bean so tests can rebind it; the default reads the usual property names.
     */
    @org.springframework.stereotype.Component
    public static class AssistantEnv {
        private final boolean enabled;
        private final String baseUrl;
        private final String model;
        private final String apiKey;
        private final int timeoutSeconds;

        public AssistantEnv(@Value("${TMRKZ_AI_ENABLED:false}") boolean enabled,
                            @Value("${TMRKZ_AI_BASE_URL:http://host.docker.internal:11434/v1}") String baseUrl,
                            @Value("${TMRKZ_AI_MODEL:qwen2.5:7b}") String model,
                            @Value("${TMRKZ_AI_API_KEY:}") String apiKey,
                            @Value("${TMRKZ_AI_TIMEOUT_SECONDS:60}") int timeoutSeconds) {
            this.enabled = enabled;
            this.baseUrl = baseUrl == null ? null : (baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl);
            this.model = model;
            this.apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
            this.timeoutSeconds = Math.max(5, Math.min(300, timeoutSeconds));
        }

        public boolean enabled() { return enabled; }
        public String baseUrl() { return baseUrl; }
        public String model() { return model; }
        public String apiKey() { return apiKey; }
        public int timeoutSeconds() { return timeoutSeconds; }
    }

    // ---- what the application uses -------------------------------------------------------------------------------

    /** The directory of the manual sign-in: the saved and enabled section, else the environment. */
    public LdapProperties ldap() {
        return current().ldap();
    }

    /** The providers of the automatic sign-in and the platform accounts: the saved and enabled Keycloak, else the environment. */
    public OidcProperties oidc() {
        return current().oidc();
    }

    /** The words on the automatic sign-in button, when the saved Keycloak names them; null = the page's own. */
    public String oidcLabel() {
        return current().oidcLabel();
    }

    /** The HTTP client of the Keycloak back channel, trusting the runtime's CAs, the CA folder and the pasted certificates. */
    public HttpClient http() {
        return current().http();
    }

    public SSLContext ssl() {
        return current().ssl();
    }

    /**
     * The HTTP client of the model server (ADR-174). An organisation's own authority signs its model server as it signs its directory
     * and its Keycloak: what is trusted for those is trusted here too, with what was trusted for the model server alone. The chain
     * and the host name are always checked.
     */
    public HttpClient modelHttp() {
        installedAuthorities();
        return current().modelHttp();
    }

    /**
     * The authorities that came with the certificates installed on this machine (the https certificate's own chain, the certs/
     * folder), as the maintenance worker lists them. Only issuing certificates: a server's own is not an authority. Read again
     * when the list changes; a change renews the clients.
     */
    private String installedAuthorities() {
        java.nio.file.attribute.FileTime at;
        try {
            at = java.nio.file.Files.getLastModifiedTime(inventory);
        } catch (java.io.IOException e) {
            return installed; // no worker, or the list is being replaced: what was read last stays
        }
        if (at.equals(installedAt)) {
            return installed;
        }
        synchronized (this) {
            try {
                java.util.TreeSet<String> found = new java.util.TreeSet<>();
                com.fasterxml.jackson.databind.JsonNode list = json.read(java.nio.file.Files.readString(inventory), com.fasterxml.jackson.databind.JsonNode.class);
                for (com.fasterxml.jackson.databind.JsonNode store : list.path("stores")) {
                    for (com.fasterxml.jackson.databind.JsonNode file : store.path("files")) {
                        String pem = file.path("pem").asText("");
                        if (!pem.contains("BEGIN CERTIFICATE")) {
                            continue;
                        }
                        try {
                            for (java.security.cert.X509Certificate c : Trust.parse(pem)) {
                                if (c.getBasicConstraints() >= 0) {
                                    found.add(CertificateInspector.pem(c));
                                }
                            }
                        } catch (IllegalArgumentException e) {
                            log.debug("a listed certificate file could not be read: {}", e.getMessage());
                        }
                    }
                }
                String now = String.join("\n", found);
                installedAt = at;
                if (!now.equals(installed)) {
                    installed = now;
                    version.incrementAndGet();
                }
            } catch (java.io.IOException | RuntimeException e) {
                log.debug("the list of installed certificates could not be read: {}", e.getMessage());
            }
        }
        return installed;
    }

    /** Changes with every save: a cache keyed on it is renewed. */
    public long version() {
        return version.get();
    }

    private Effective current() {
        Effective e = effective;
        long v = version.get();
        if (e == null || e.version() != v) {
            synchronized (this) {
                e = effective;
                if (e == null || e.version() != v) {
                    e = build(v);
                    effective = e;
                }
            }
        }
        return e;
    }

    private Effective build(long v) {
        LdapProperties ldap = envLdap;
        OidcProperties oidc = envOidc;
        String pem = null;
        String label = null;
        String directoryPem = null;
        try {
            Stored<Directory> d = stored("DIRECTORY", Directory.class);
            if (d != null && Boolean.TRUE.equals(d.form().enabled())) {
                ldap = toLdap(d.form(), d.secret());
                directoryPem = d.form().caCertificatesPem();
            } else if (envLdap.configured()) {
                directoryPem = both(environmentCa(), d == null ? null : d.form().caCertificatesPem());
                ldap = envLdap.withCa(directoryPem);
            }
        } catch (RuntimeException e) {
            log.warn("Saved directory settings not applied; the environment's apply: {}", e.getMessage());
        }
        try {
            Stored<Oidc> o = stored("OIDC", Oidc.class);
            if (o != null && Boolean.TRUE.equals(o.form().enabled())) {
                oidc = toOidc(o.form(), o.secret());
                pem = o.form().caCertificatesPem();
                label = text(o.form().label());
            }
        } catch (RuntimeException e) {
            log.warn("Saved Keycloak settings not applied; the environment's apply: {}", e.getMessage());
        }
        SSLContext ssl;
        try {
            ssl = Trust.withDefaults(Path.of(envLdap.caDir()), both(directoryPem, pem));
        } catch (Exception e) {
            log.warn("Keycloak trust could not include the CA folder or the pasted certificates: {}", e.getMessage());
            try {
                ssl = SSLContext.getDefault();
            } catch (java.security.NoSuchAlgorithmException x) {
                throw new IllegalStateException(x);
            }
        }
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(oidc.httpTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER).sslContext(ssl).build();
        SSLContext modelSsl = ssl;
        try {
            String own = both(assistantCa(), installed);
            if (text(own) != null) {
                modelSsl = Trust.withDefaults(Path.of(envLdap.caDir()), both(both(directoryPem, pem), own));
            }
        } catch (Exception e) {
            log.warn("The certificates trusted for the model server could not be used: {}", e.getMessage());
        }
        HttpClient modelHttp = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER)
                .sslContext(modelSsl).build();
        return new Effective(v, ldap, oidc, label, ssl, http, modelHttp);
    }

    /**
     * Keycloak's certificate usually comes from the same organisation's authority as the directory's: the directory's CA is
     * trusted for it too, as MOVER, so nobody pastes the same certificate twice. Verification stays on.
     */
    private static String both(String directoryPem, String pem) {
        return text(directoryPem) == null ? pem : text(pem) == null ? directoryPem : directoryPem + "\n" + pem;
    }

    /**
     * Renewed at once — so the saving transaction's own view shows what it wrote — and again after the commit, so a build
     * another thread made in between from the committed state is replaced.
     */
    private void renew() {
        version.incrementAndGet();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    version.incrementAndGet();
                }
            });
        }
    }

    // ---- storage ---------------------------------------------------------------------------------------------------

    private String environmentCa() {
        Stored<DirectoryCa> c = stored("DIRECTORY_CA", DirectoryCa.class);
        return c == null ? null : c.form().caCertificatesPem();
    }

    private String assistantCa() {
        Stored<AssistantCa> c = stored("ASSISTANT_CA", AssistantCa.class);
        return c == null ? null : c.form().caCertificatesPem();
    }

    /** The certificates the model server is checked against, with {@code own} in the place of those trusted for it alone. */
    private String modelPem(String own) {
        Stored<Oidc> o = stored("OIDC", Oidc.class);
        boolean oidcOn = o != null && Boolean.TRUE.equals(o.form().enabled());
        return both(both(ldap().caCertificatesPem(), oidcOn ? o.form().caCertificatesPem() : null), both(own, installedAuthorities()));
    }

    /** What a protected connection to {@code baseUrl} meets, address by address (ADR-174); {@code own} null = what is trusted now. */
    java.util.List<DirectoryProbe.Address> probeModel(String baseUrl, String own) {
        URI u = URI.create(baseUrl.trim());
        return DirectoryProbe.https(u.getHost(), u.getPort() > 0 ? u.getPort() : 443, Path.of(envLdap.caDir()),
                modelPem(own == null ? assistantCa() : own), 6000);
    }

    private <T> Stored<T> stored(String kind, Class<T> type) {
        Map<String, Object> row = jdbc.sql("select settings::text as s, secret_ciphertext, secret_key_id, updated_by, updated_at from integration_setting where kind = :k")
                .param("k", kind).query().listOfRows().stream().findFirst().orElse(null);
        if (row == null) {
            return null;
        }
        T form = json.read((String) row.get("s"), type);
        String secret = null;
        String error = null;
        if (row.get("secret_ciphertext") != null) {
            try {
                secret = cipher.decrypt((String) row.get("secret_ciphertext"), (String) row.get("secret_key_id"));
            } catch (ApiException e) {
                error = e.getMessage();
            }
        }
        Object by = row.get("updated_by");
        Object at = row.get("updated_at");
        return new Stored<>(form, secret, by == null ? null : UUID.fromString(by.toString()),
                at instanceof java.sql.Timestamp t ? t.toInstant() : at instanceof java.time.OffsetDateTime o ? o.toInstant() : null, error);
    }

    private void write(String kind, Object form, String secret, UUID by) {
        String cipherText = secret == null ? null : cipher.encrypt(secret);
        jdbc.sql("""
                insert into integration_setting(kind, settings, secret_ciphertext, secret_key_id, updated_by, updated_at)
                values (:k, cast(:s as jsonb), :c, :kid, :by, :now)
                on conflict (kind) do update set settings = excluded.settings, secret_ciphertext = excluded.secret_ciphertext,
                  secret_key_id = excluded.secret_key_id, updated_by = excluded.updated_by, updated_at = excluded.updated_at""")
                .param("k", kind).param("s", json.write(form)).param("c", cipherText)
                .param("kid", cipherText == null ? null : cipher.keyId()).param("by", by).param("now", Db.ts(clock.instant())).update();
        renew();
    }

    // ---- the directory ---------------------------------------------------------------------------------------------

    /** The directory section for the screen: what is saved (no secret), what {@code .env} holds, and what is in force. */
    public Map<String, Object> directoryView(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        Stored<Directory> d = null;
        String error = null;
        try {
            d = stored("DIRECTORY", Directory.class);
        } catch (RuntimeException e) {
            error = "تعذرت قراءة الإعدادات المحفوظة: " + e.getMessage();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("keyConfigured", cipher.configured());
        out.put("source", d != null && Boolean.TRUE.equals(d.form().enabled()) ? "SAVED" : envLdap.configured() ? "ENV" : "NONE");
        out.put("saved", d == null ? null : namesInForce(d.form(), withoutSecret(d.form(), d.secret() != null)));
        if (d != null) {
            out.put("updatedAt", d.updatedAt() == null ? null : d.updatedAt().toString());
            out.put("updatedBy", d.updatedBy() == null ? null : d.updatedBy().toString());
            if (d.secretError() != null) {
                out.put("secretError", d.secretError());
            }
        }
        if (error != null) {
            out.put("error", error);
        }
        out.put("env", envDirectory());
        LdapProperties l = ldap();
        Map<String, Object> eff = new LinkedHashMap<>();
        eff.put("configured", l.configured());
        eff.put("url", l.url());
        eff.put("direct", l.direct());
        eff.put("domain", l.upnSuffix());
        eff.put("usersDn", l.usersDn());
        eff.put("caDir", l.caDir());
        out.put("effective", eff);
        return out;
    }

    /** A name left empty is shown as the one that is read (ADR-152: an Active Directory's sn and MilRankName). */
    private Map<String, Object> namesInForce(Directory form, Map<String, Object> view) {
        try {
            LdapProperties l = toLdap(form, null);
            view.put("displayNameAttribute", l.displayNameAttribute());
            view.put("rankAttribute", l.rankAttribute());
            view.put("mainUnitIdAttribute", l.mainUnitIdAttribute());
            view.put("unitNameAttribute", l.unitNameAttribute());
            view.put("mainUnitNameAttribute", l.mainUnitNameAttribute());
            view.put("positionAttribute", l.positionAttribute());
        } catch (RuntimeException e) {
            log.debug("Saved directory settings shown as stored: {}", e.getClass().getSimpleName());
        }
        return view;
    }

    /** MOVER's shape of the environment's directory, for the screen's «from .env» column. */
    private Map<String, Object> envDirectory() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (envLdap.url() == null) {
            return m;
        }
        URI u = URI.create(envLdap.url());
        boolean ldaps = "ldaps".equalsIgnoreCase(u.getScheme());
        m.put("server", u.getHost());
        m.put("port", u.getPort() > 0 ? u.getPort() : ldaps ? 636 : 389);
        m.put("securityMode", ldaps ? "ldaps" : "starttls");
        String p = envLdap.directBindPattern();
        m.put("domain", p != null && p.startsWith(LdapProperties.USERNAME_MARKER + "@") ? p.substring(LdapProperties.USERNAME_MARKER.length() + 1) : null);
        m.put("directBindPattern", p);
        m.put("baseDn", envLdap.usersDn());
        m.put("bindDn", envLdap.bindDn());
        m.put("bindPasswordSet", envLdap.bindCredential() != null);
        m.put("usernameAttribute", envLdap.usernameAttribute());
        m.put("uuidAttribute", envLdap.uuidAttribute());
        m.put("employeeNumberAttribute", envLdap.employeeNumberAttribute());
        m.put("userObjectClass", envLdap.userObjectClass());
        m.put("rankAttribute", envLdap.rankAttribute());
        m.put("positionAttribute", envLdap.positionAttribute());
        m.put("unitIdAttribute", envLdap.unitIdAttribute());
        m.put("unitNameAttribute", envLdap.unitNameAttribute());
        m.put("mainUnitIdAttribute", envLdap.mainUnitIdAttribute());
        m.put("displayNameAttribute", envLdap.displayNameAttribute());
        m.put("mainUnitNameAttribute", envLdap.mainUnitNameAttribute());
        m.put("caDir", envLdap.caDir());
        m.put("configured", envLdap.configured());
        return m;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object form) {
        return json.read(json.write(form), LinkedHashMap.class);
    }

    private Map<String, Object> withoutSecret(Directory d, boolean passwordSet) {
        Map<String, Object> m = asMap(d);
        m.remove("bindPassword");
        m.put("bindPasswordSet", passwordSet);
        return m;
    }

    /** The complete directory the form describes, with the stored password when the form leaves it blank; validated. */
    public LdapProperties toLdap(Directory in, String storedPassword) {
        Directory d = normalise(in);
        String password = d.bindPassword() != null ? d.bindPassword() : storedPassword;
        if (d.server() == null) {
            throw ApiException.validation("اكتب اسم خادم الدليل (الاسم الذي صدرت له الشهادة).");
        }
        if (!HOST.matcher(d.server()).matches()) {
            throw ApiException.validation("اسم الخادم ليس اسم مضيف صالحاً.");
        }
        if (!MODES.contains(d.securityMode())) {
            throw ApiException.validation("وضع التأمين إما LDAPS أو StartTLS.");
        }
        if (d.port() < 1 || d.port() > 65535) {
            throw ApiException.validation("المنفذ بين 1 و65535.");
        }
        if (d.baseDn() == null) {
            throw ApiException.validation("اكتب قاعدة البحث (Base DN)، مثل DC=example,DC=local.");
        }
        if (d.domain() != null && !DOMAIN.matcher(d.domain()).matches()) {
            throw ApiException.validation("نطاق الدخول ليس اسم نطاق صالحاً.");
        }
        // ADR-100: no service account is required; without a domain, each person binds as {username}@<the DC= parts of the base DN>
        if (d.domain() == null && d.bindDn() != null && password == null) {
            throw ApiException.validation("اكتب كلمة مرور حساب الخدمة، أو امسح اسمه ليدخل كل شخص بحسابه.");
        }
        if (d.domain() == null && d.bindDn() == null && LdapProperties.domainOf(d.baseDn()) == null) {
            throw ApiException.validation("اكتب نطاق الدخول (مثل corp.example): قاعدة البحث لا تحوي DC=… يُستنتج منها.");
        }
        if (d.timeoutSeconds() < 1 || d.timeoutSeconds() > 120) {
            throw ApiException.validation("المهلة بين 1 و120 ثانية.");
        }
        try {
            Trust.parse(d.caCertificatesPem());
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("شهادة الجهة المصدرة: " + e.getMessage());
        }
        boolean ldaps = "ldaps".equals(d.securityMode());
        String url = (ldaps ? "ldaps://" : "ldap://") + d.server().toLowerCase(Locale.ROOT) + ":" + d.port();
        try {
            return new LdapProperties(url, !ldaps, d.bindDn(), password, d.baseDn(), d.usernameAttribute(), d.uuidAttribute(),
                    d.employeeNumberAttribute(), d.userObjectClass(), envLdap.caDir(), envLdap.issuer(), d.timeoutSeconds() * 1000,
                    d.timeoutSeconds() * 1000, envLdap.maxFailures(), envLdap.lockMinutes(), d.unitIdAttribute(), d.unitNameAttribute(),
                    d.mainUnitIdAttribute(), d.rankAttribute(), d.positionAttribute(), null, d.caCertificatesPem(),
                    d.domain(), d.displayNameAttribute(), d.mainUnitNameAttribute());
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("أسماء السمات: " + e.getMessage());
        }
    }

    private static Directory normalise(Directory in) {
        if (in == null) {
            throw ApiException.validation("لا إعدادات.");
        }
        String mode = text(in.securityMode()) == null ? "ldaps" : in.securityMode().trim().toLowerCase(Locale.ROOT);
        int port = in.port() == null ? ("ldaps".equals(mode) ? 636 : 389) : in.port();
        return new Directory(in.enabled() == null ? Boolean.TRUE : in.enabled(), text(in.server()), port, mode, text(in.domain()),
                text(in.baseDn()), text(in.bindDn()), in.bindPassword() == null || in.bindPassword().isEmpty() ? null : in.bindPassword(),
                text(in.usernameAttribute()), text(in.uuidAttribute()), text(in.employeeNumberAttribute()), text(in.userObjectClass()),
                text(in.rankAttribute()), text(in.positionAttribute()), text(in.unitIdAttribute()), text(in.unitNameAttribute()),
                text(in.mainUnitIdAttribute()), text(in.caCertificatesPem()), in.timeoutSeconds() == null ? 10 : in.timeoutSeconds(),
                text(in.displayNameAttribute()), text(in.mainUnitNameAttribute()));
    }

    /**
     * The service account's password the server already holds, for a test or a save that leaves the field blank: the saved one; with
     * nothing saved, the environment's, and only for the very server and account it belongs to (ADR-152).
     */
    public String storedDirectoryPassword(Directory form) {
        Stored<Directory> d = stored("DIRECTORY", Directory.class);
        if (d != null) {
            return d.secret();
        }
        Directory env = envDirectoryForm();
        Directory f = form == null || env == null ? null : normalise(form);
        return f != null && f.bindDn() != null && f.bindDn().equalsIgnoreCase(env.bindDn()) && env.server().equalsIgnoreCase(f.server())
                && env.port().equals(f.port()) ? envLdap.bindCredential() : null;
    }

    @Transactional
    public Map<String, Object> saveDirectory(AccessContext ctx, Directory in) {
        ctx.require(Permission.CONFIGURE);
        Directory d = normalise(in);
        String stored = storedDirectoryPassword(d);
        toLdap(d, stored); // validated as a whole; the password kept when the field is blank
        String password = d.bindPassword() != null ? d.bindPassword() : d.bindDn() == null ? null : stored;
        Directory kept = new Directory(d.enabled(), d.server(), d.port(), d.securityMode(), d.domain(), d.baseDn(), d.bindDn(), null,
                d.usernameAttribute(), d.uuidAttribute(), d.employeeNumberAttribute(), d.userObjectClass(), d.rankAttribute(),
                d.positionAttribute(), d.unitIdAttribute(), d.unitNameAttribute(), d.mainUnitIdAttribute(), d.caCertificatesPem(),
                d.timeoutSeconds(), d.displayNameAttribute(), d.mainUnitNameAttribute());
        write("DIRECTORY", kept, password, ctx.personId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("enabled", d.enabled());
        detail.put("server", d.server());
        detail.put("port", d.port());
        detail.put("securityMode", d.securityMode());
        detail.put("domain", d.domain());
        detail.put("baseDn", d.baseDn());
        detail.put("serviceAccount", d.bindDn() != null);
        detail.put("caCertificates", Trust.parse(d.caCertificatesPem()).size());
        audit.recordAs(ctx.actor(), "INTEGRATION_DIRECTORY_SAVED", "SETTINGS", "integration/directory", "إعدادات التكامل — الدليل المؤسسي",
                detail, "حفظ إعدادات الدليل المؤسسي");
        return directoryView(ctx);
    }

    /** Back to the environment's values: the saved section is removed. */
    @Transactional
    public Map<String, Object> clearDirectory(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        jdbc.sql("delete from integration_setting where kind = 'DIRECTORY'").update();
        renew();
        audit.recordAs(ctx.actor(), "INTEGRATION_DIRECTORY_CLEARED", "SETTINGS", "integration/directory", "إعدادات التكامل — الدليل المؤسسي",
                Map.of(), "العودة إلى إعدادات ملف البيئة");
        return directoryView(ctx);
    }

    // ---- Keycloak ----------------------------------------------------------------------------------------------------

    public Map<String, Object> oidcView(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        Stored<Oidc> o = null;
        String error = null;
        try {
            o = stored("OIDC", Oidc.class);
        } catch (RuntimeException e) {
            error = "تعذرت قراءة الإعدادات المحفوظة: " + e.getMessage();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("keyConfigured", cipher.configured());
        out.put("source", o != null && Boolean.TRUE.equals(o.form().enabled()) ? "SAVED" : envOidc.configured() ? "ENV" : "NONE");
        if (o != null) {
            Map<String, Object> m = asMap(o.form());
            m.remove("clientSecret");
            m.put("clientSecretSet", o.secret() != null);
            out.put("saved", m);
            out.put("updatedAt", o.updatedAt() == null ? null : o.updatedAt().toString());
            out.put("updatedBy", o.updatedBy() == null ? null : o.updatedBy().toString());
            if (o.secretError() != null) {
                out.put("secretError", o.secretError());
            }
        } else {
            out.put("saved", null);
        }
        if (error != null) {
            out.put("error", error);
        }
        Map<String, Object> env = new LinkedHashMap<>();
        OidcProperties.Provider a = envOidc.automatic();
        env.put("issuer", a.issuer());
        env.put("internalUrl", a.internalBaseUrl());
        env.put("clientId", a.clientId());
        env.put("clientSecretSet", a.clientSecret() != null);
        env.put("redirectUri", a.redirectUri());
        env.put("configured", a.configured());
        env.put("local", envOidc.localIssuer() != null && envOidc.localIssuer().equals(a.issuer()));
        out.put("env", env);
        OidcProperties.Provider e = oidc().automatic();
        Map<String, Object> eff = new LinkedHashMap<>();
        eff.put("configured", e.configured());
        eff.put("issuer", e.issuer());
        eff.put("internalUrl", e.internalBaseUrl());
        eff.put("clientId", e.clientId());
        eff.put("redirectUri", e.redirectUri());
        eff.put("platformIssuer", oidc().platformIssuer());
        out.put("effective", eff);
        return out;
    }

    /** The automatic provider the form describes, over the environment's other values; validated. */
    public OidcProperties toOidc(Oidc in, String storedSecret) {
        Oidc o = normaliseOidc(in);
        String secret = o.clientSecret() != null ? o.clientSecret() : storedSecret;
        // every empty field at once, as MOVER names them
        java.util.List<String> empty = new java.util.ArrayList<>();
        if (o.serverUrl() == null) {
            empty.add("«عنوان خادم Keycloak»");
        }
        if (o.realm() == null) {
            empty.add("«المجال (Realm)»");
        }
        if (o.clientId() == null) {
            empty.add("«معرّف العميل (Client ID)»");
        }
        if (!empty.isEmpty()) {
            throw ApiException.validation("الإعداد غير مكتمل. الحقول الفارغة: " + String.join("، ", empty) + ".");
        }
        if (!REALM.matcher(o.realm()).matches() || o.clientId().length() > 255 || o.clientId().contains(" ")) {
            throw ApiException.validation("يُكتب في «المجال (Realm)» و«معرّف العميل (Client ID)» الاسم وحده (مثال: master)، لا رابط ولا مسافات.");
        }
        address("عنوان خادم Keycloak", o.serverUrl(), o.allowHttp());
        if (o.internalUrl() != null) {
            address("العنوان الداخلي", o.internalUrl(), o.allowHttp());
        }
        if (o.redirectUri() != null && !(o.redirectUri().startsWith("https://") || o.redirectUri().startsWith("http://"))) {
            throw ApiException.validation("عنوان العودة يبدأ بـ http:// أو https://.");
        }
        if (o.usernameClaim() != null && !CLAIM.matcher(o.usernameClaim()).matches()) {
            throw ApiException.validation("يُكتب في «حقل رقم الـــــU» اسم الحقل وحده (مثال: preferred_username).");
        }
        if (o.label() != null && o.label().length() > 60) {
            throw ApiException.validation("نص زر الدخول لا يتجاوز 60 حرفاً.");
        }
        if (o.timeoutSeconds() != null && (o.timeoutSeconds() < 1 || o.timeoutSeconds() > 30)) {
            throw ApiException.validation("مهلة Keycloak بين 1 و30 ثانية.");
        }
        try {
            Trust.parse(o.caCertificatesPem());
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("شهادة الجهة المصدرة: " + e.getMessage());
        }
        String issuer = o.issuer() != null ? o.issuer() : o.serverUrl() + "/realms/" + o.realm();
        // the back channel (token, keys, discovery) is the internal address when given, else the server address — as MOVER;
        // the issuer is only what every token must state
        String internal = (o.internalUrl() != null ? o.internalUrl() : o.serverUrl()) + "/realms/" + o.realm();
        String redirect = o.redirectUri() != null ? o.redirectUri() : envOidc.redirectUri();
        if (redirect == null) {
            throw ApiException.validation("عنوان العودة غير معروف: اكتبه، أو اضبط TMRKZ_PUBLIC_URL في ملف البيئة.");
        }
        return envOidc.withAutomatic(issuer, internal, o.clientId(), secret, redirect, envOidc.postLogoutRedirectUri(), o.usernameClaim(), o.scope(),
                o.timeoutSeconds() == null ? envOidc.httpTimeoutMs() : o.timeoutSeconds() * 1000);
    }

    /** A bare server address: no credentials, query or fragment in it; plain http only by the switch. */
    private static void address(String field, String url, Boolean allowHttp) {
        URI u;
        try {
            u = URI.create(url);
        } catch (IllegalArgumentException e) {
            u = URI.create("");
        }
        boolean http = "http".equalsIgnoreCase(u.getScheme());
        if (!http && !"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null || u.getRawUserInfo() != null || u.getRawQuery() != null
                || u.getRawFragment() != null) {
            throw ApiException.validation("العنوان في «" + field + "» غير صحيح. يُكتب عنوان الخادم وحده، مثال: https://sso.example.local");
        }
        if (http && Boolean.FALSE.equals(allowHttp)) {
            throw ApiException.validation("العنوان في «" + field + "» يبدأ بـ http:// وهو غير محمي. اكتب العنوان الذي يبدأ بـ https://، أو فعّل «السماح بـ http (تطوير فقط)».");
        }
    }

    private static Oidc normaliseOidc(Oidc in) {
        if (in == null) {
            throw ApiException.validation("لا إعدادات.");
        }
        String realm = text(in.realm());
        return new Oidc(in.enabled() == null ? Boolean.TRUE : in.enabled(), bare(strip(text(in.serverUrl())), realm), realm, text(in.clientId()),
                in.clientSecret() == null || in.clientSecret().isEmpty() ? null : in.clientSecret(), bare(strip(text(in.internalUrl())), realm),
                strip(text(in.issuer())), text(in.redirectUri()), text(in.caCertificatesPem()), text(in.label()), text(in.usernameClaim()),
                text(in.scope()), in.timeoutSeconds(), in.allowHttp());
    }

    /**
     * Keycloak teams often hand over the realm's own address, or its discovery link, as «the address»: both name this realm, so
     * they are reduced to the server's address, as MOVER. One that names another realm is left as it is, and fails visibly.
     */
    private static String bare(String url, String realm) {
        if (url == null || realm == null) {
            return url;
        }
        String u = url;
        for (String end : new String[] {"/.well-known/openid-configuration", "/realms/" + realm}) {
            u = u.endsWith(end) ? strip(u.substring(0, u.length() - end.length())) : u;
        }
        return u;
    }

    public String storedClientSecret() {
        Stored<Oidc> o = stored("OIDC", Oidc.class);
        return o == null ? null : o.secret();
    }

    @Transactional
    public Map<String, Object> saveOidc(AccessContext ctx, Oidc in) {
        ctx.require(Permission.CONFIGURE);
        Oidc o = normaliseOidc(in);
        String stored = storedClientSecret();
        toOidc(o, stored);
        String secret = o.clientSecret() != null ? o.clientSecret() : stored;
        write("OIDC", o.withoutSecret(), secret, ctx.personId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("enabled", o.enabled());
        detail.put("serverUrl", o.serverUrl());
        detail.put("realm", o.realm());
        detail.put("clientId", o.clientId());
        detail.put("internalUrl", o.internalUrl());
        detail.put("issuer", o.issuer());
        detail.put("redirectUri", o.redirectUri());
        detail.put("label", o.label());
        detail.put("usernameClaim", o.usernameClaim());
        detail.put("scope", o.scope());
        detail.put("timeoutSeconds", o.timeoutSeconds());
        detail.put("allowHttp", o.allowHttp());
        detail.put("caCertificates", Trust.parse(o.caCertificatesPem()).size());
        audit.recordAs(ctx.actor(), "INTEGRATION_OIDC_SAVED", "SETTINGS", "integration/oidc", "إعدادات التكامل — Keycloak", detail,
                "حفظ إعدادات الدخول الآلي");
        return oidcView(ctx);
    }

    @Transactional
    public Map<String, Object> clearOidc(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        jdbc.sql("delete from integration_setting where kind = 'OIDC'").update();
        renew();
        audit.recordAs(ctx.actor(), "INTEGRATION_OIDC_CLEARED", "SETTINGS", "integration/oidc", "إعدادات التكامل — Keycloak", Map.of(),
                "العودة إلى إعدادات ملف البيئة");
        return oidcView(ctx);
    }

    // ---- certificates of a saved section (ADR-105) ---------------------------------------------------------------------

    /** Whether the section ("DIRECTORY" or "OIDC") is saved here; only a saved section holds its own CA certificates. */
    boolean sectionSaved(String kind) {
        return switch (kind) {
            case "DIRECTORY" -> stored("DIRECTORY", Directory.class) != null;
            case "OIDC" -> stored("OIDC", Oidc.class) != null;
            default -> false;
        };
    }

    /** Whether CA certificates can be kept for the service: its saved section, or the directory of the environment (ADR-144). */
    boolean holdsTrust(String kind) {
        return sectionSaved(kind) || "DIRECTORY".equals(kind) && envLdap.configured() || "ASSISTANT".equals(kind);
    }

    /** The CA certificates the saved section holds now (PEM; null or blank when none). */
    String savedCaPem(String kind) {
        return switch (kind) {
            case "DIRECTORY" -> {
                Stored<Directory> d = stored("DIRECTORY", Directory.class);
                yield d == null ? environmentCa() : d.form().caCertificatesPem();
            }
            case "OIDC" -> {
                Stored<Oidc> o = stored("OIDC", Oidc.class);
                yield o == null ? null : o.form().caCertificatesPem();
            }
            case "ASSISTANT" -> assistantCa();
            default -> null;
        };
    }

    /** The saved directory as it would connect with other CA certificates (its other values and stored password unchanged). */
    LdapProperties savedDirectoryWith(String pem) {
        Stored<Directory> d = stored("DIRECTORY", Directory.class);
        if (d == null) {
            return envLdap.configured() ? envLdap.withCa(pem) : null;
        }
        Directory f = d.form();
        return toLdap(new Directory(f.enabled(), f.server(), f.port(), f.securityMode(), f.domain(), f.baseDn(), f.bindDn(), null,
                f.usernameAttribute(), f.uuidAttribute(), f.employeeNumberAttribute(), f.userObjectClass(), f.rankAttribute(),
                f.positionAttribute(), f.unitIdAttribute(), f.unitNameAttribute(), f.mainUnitIdAttribute(), pem, f.timeoutSeconds(),
                f.displayNameAttribute(), f.mainUnitNameAttribute()), d.secret());
    }

    /** The saved Keycloak's automatic provider (null when not saved). */
    OidcProperties.Provider savedOidcProvider() {
        Stored<Oidc> o = stored("OIDC", Oidc.class);
        return o == null ? null : toOidc(o.form(), o.secret()).automatic();
    }

    /** The saved section's server name, as the screen shows it (the directory server, or the Keycloak address). */
    String savedServer(String kind) {
        return switch (kind) {
            case "DIRECTORY" -> {
                Stored<Directory> d = stored("DIRECTORY", Directory.class);
                yield d != null ? d.form().server() : envLdap.configured() ? URI.create(envLdap.url()).getHost() : null;
            }
            case "OIDC" -> {
                Stored<Oidc> o = stored("OIDC", Oidc.class);
                yield o == null ? null : o.form().serverUrl();
            }
            case "ASSISTANT" -> assistant().baseUrl();
            default -> null;
        };
    }

    /**
     * Replaces only the CA certificates of a saved section; every other value and its encrypted secret stay as they are. The
     * caller (the certificate screen) validates, audits and keeps the previous certificates for a restore.
     */
    void replaceCaPem(String kind, String pem, UUID by) {
        Trust.parse(pem); // certificates only; a key is refused here too
        switch (kind) {
            case "DIRECTORY" -> {
                Stored<Directory> d = stored("DIRECTORY", Directory.class);
                if (d == null && envLdap.configured()) {
                    write("DIRECTORY_CA", new DirectoryCa(text(pem)), null, by);
                    return;
                }
                if (d == null) {
                    throw ApiException.validation("قسم الدليل غير محفوظ في «إعدادات التكامل».");
                }
                Directory f = d.form();
                write("DIRECTORY", new Directory(f.enabled(), f.server(), f.port(), f.securityMode(), f.domain(), f.baseDn(), f.bindDn(), null,
                        f.usernameAttribute(), f.uuidAttribute(), f.employeeNumberAttribute(), f.userObjectClass(), f.rankAttribute(),
                        f.positionAttribute(), f.unitIdAttribute(), f.unitNameAttribute(), f.mainUnitIdAttribute(), pem, f.timeoutSeconds(),
                        f.displayNameAttribute(), f.mainUnitNameAttribute()), d.secret(), by);
            }
            case "OIDC" -> {
                Stored<Oidc> o = stored("OIDC", Oidc.class);
                if (o == null) {
                    throw ApiException.validation("قسم Keycloak غير محفوظ في «إعدادات التكامل».");
                }
                write("OIDC", o.form().withoutSecret().withCa(pem), o.secret(), by);
            }
            case "ASSISTANT" -> write("ASSISTANT_CA", new AssistantCa(text(pem)), null, by);
            default -> throw ApiException.validation("قسم غير معروف: " + kind);
        }
    }

    // ---- the forms in force, for an import from a configuration file (ADR-105) -----------------------------------------

    /** The saved directory form (its password is not in the form: {@link #storedDirectoryPassword}); null when not saved. */
    Directory savedDirectoryForm() {
        Stored<Directory> d = stored("DIRECTORY", Directory.class);
        return d == null ? null : d.form();
    }

    Oidc savedOidcForm() {
        Stored<Oidc> o = stored("OIDC", Oidc.class);
        return o == null ? null : o.form();
    }

    Assistant savedAssistantForm() {
        Stored<Assistant> a = stored("ASSISTANT", Assistant.class);
        return a == null ? null : a.form();
    }

    /** The directory .env describes, as a form (null when .env names none); its password is {@link #envDirectoryPassword}. */
    Directory envDirectoryForm() {
        if (!envLdap.configured()) {
            return null;
        }
        URI u = URI.create(envLdap.url());
        boolean ldaps = "ldaps".equalsIgnoreCase(u.getScheme());
        String p = envLdap.directBindPattern();
        String domain = p != null && p.startsWith(LdapProperties.USERNAME_MARKER + "@") ? p.substring(LdapProperties.USERNAME_MARKER.length() + 1) : null;
        return new Directory(true, u.getHost(), u.getPort() > 0 ? u.getPort() : ldaps ? 636 : 389, ldaps ? "ldaps" : "starttls", domain,
                envLdap.usersDn(), envLdap.bindDn(), null, envLdap.usernameAttribute(), envLdap.uuidAttribute(), envLdap.employeeNumberAttribute(),
                envLdap.userObjectClass(), envLdap.rankAttribute(), envLdap.positionAttribute(), envLdap.unitIdAttribute(),
                envLdap.unitNameAttribute(), envLdap.mainUnitIdAttribute(), null, Math.max(1, envLdap.connectTimeoutMs() / 1000),
                envLdap.displayNameAttribute(), envLdap.mainUnitNameAttribute());
    }

    String envDirectoryPassword() {
        return envLdap.bindCredential();
    }

    /** The enterprise Keycloak .env describes, as a form (null when none; never the local platform provider). */
    Oidc envOidcForm() {
        OidcProperties.Provider a = envOidc.automatic();
        if (!a.configured() || envOidc.localIssuer() != null && envOidc.localIssuer().equals(a.issuer())) {
            return null;
        }
        String issuer = a.issuer();
        int at = issuer.indexOf("/realms/");
        String server = at > 0 ? issuer.substring(0, at) : issuer;
        String realm = at > 0 ? issuer.substring(at + "/realms/".length()) : null;
        String internal = a.internalBaseUrl();
        int ia = internal == null ? -1 : internal.indexOf("/realms/");
        return new Oidc(true, server, realm, a.clientId(), null, ia > 0 ? internal.substring(0, ia) : internal, issuer, null, null, null, null, null,
                null, null);
    }

    String envClientSecret() {
        return envOidc.automatic().clientSecret();
    }

    Assistant envAssistantForm() {
        return new Assistant(envAssistant.enabled(), envAssistant.baseUrl(), envAssistant.model(), null, envAssistant.timeoutSeconds());
    }

    String envAssistantKey() {
        return envAssistant.apiKey();
    }

    /** The CA folder every directory and Keycloak connection trusts in addition (TMRKZ_TRUSTSTORE_DIR, mounted read-only). */
    String caDir() {
        return envLdap.caDir();
    }

    /** A trust for a test of unsaved Keycloak values. */
    SSLContext sslFor(String pem) {
        try {
            Stored<Directory> d = stored("DIRECTORY", Directory.class);
            return Trust.withDefaults(Path.of(envLdap.caDir()), both(d == null || !Boolean.TRUE.equals(d.form().enabled()) ? null
                    : d.form().caCertificatesPem(), pem));
        } catch (Exception e) {
            throw ApiException.validation("شهادة الجهة المصدرة: " + e.getMessage());
        }
    }

    /** The audit detail of a test: which endpoint, never a credential. */
    void audited(AccessContext ctx, String what, Map<String, Object> detail) {
        audit.recordAs(ctx.actor(), what, "SETTINGS", "integration", "إعدادات التكامل", detail, "اختبار اتصال");
    }

    private static String text(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    // ---- the assistant (ADR-056) -------------------------------------------------------------------------------------

    /** The saved AI settings — switched off there is off, whatever the environment says — otherwise the environment's. */
    public Assistant assistant() {
        try {
            Stored<Assistant> s = stored("ASSISTANT", Assistant.class);
            if (s != null) {
                return new Assistant(Boolean.TRUE.equals(s.form().enabled()), s.form().baseUrl(), s.form().model(),
                        s.secret() == null ? envAssistant.apiKey() : s.secret(),
                        s.form().timeoutSeconds() == null ? envAssistant.timeoutSeconds() : s.form().timeoutSeconds(),
                        s.form().readFiles());
            }
        } catch (RuntimeException ignore) {
            // the environment answers below
        }
        return new Assistant(envAssistant.enabled(), envAssistant.baseUrl(), envAssistant.model(),
                envAssistant.apiKey(), envAssistant.timeoutSeconds());
    }

    public Map<String, Object> assistantView(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        Stored<Assistant> a = null;
        String error = null;
        try {
            a = stored("ASSISTANT", Assistant.class);
        } catch (RuntimeException e) {
            error = "تعذرت قراءة الإعدادات المحفوظة: " + e.getMessage();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("keyConfigured", cipher.configured());
        out.put("source", a != null ? "SAVED" : envAssistant.enabled() ? "ENV" : "NONE");
        if (a != null) {
            Map<String, Object> saved = new LinkedHashMap<>();
            saved.put("enabled", a.form().enabled());
            saved.put("baseUrl", a.form().baseUrl());
            saved.put("model", a.form().model());
            saved.put("timeoutSeconds", a.form().timeoutSeconds());
            saved.put("readFiles", !Boolean.FALSE.equals(a.form().readFiles()));
            saved.put("apiKeySet", a.secret() != null);
            out.put("saved", saved);
            out.put("updatedAt", a.updatedAt() == null ? null : a.updatedAt().toString());
            out.put("updatedBy", a.updatedBy() == null ? null : a.updatedBy().toString());
            if (a.secretError() != null) {
                out.put("secretError", a.secretError());
            }
        } else {
            out.put("saved", null);
        }
        if (error != null) {
            out.put("error", error);
        }
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("enabled", envAssistant.enabled());
        env.put("baseUrl", envAssistant.baseUrl());
        env.put("model", envAssistant.model());
        env.put("apiKeySet", envAssistant.apiKey() != null && !envAssistant.apiKey().isBlank());
        env.put("timeoutSeconds", envAssistant.timeoutSeconds());
        out.put("env", env);
        Assistant eff = assistant();
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("enabled", eff.enabled());
        e.put("baseUrl", eff.baseUrl());
        e.put("model", eff.model());
        e.put("apiKeySet", eff.apiKey() != null && !eff.apiKey().isBlank());
        e.put("timeoutSeconds", eff.timeoutSeconds());
        out.put("effective", e);
        return out;
    }

    @Transactional
    public Map<String, Object> saveAssistant(AccessContext ctx, Assistant in) {
        ctx.require(Permission.CONFIGURE);
        if (in == null) {
            throw ApiException.validation("لا إعدادات.");
        }
        Boolean enabled = in.enabled() == null ? Boolean.FALSE : in.enabled();
        String baseUrl = strip(text(in.baseUrl()));
        String model = text(in.model());
        Integer timeout = in.timeoutSeconds() == null ? 60 : Math.max(5, Math.min(300, in.timeoutSeconds()));
        if (Boolean.TRUE.equals(enabled)) {
            // the address in any form, the model's name or none: how the server is spoken to is found out (ADR-176)
            if (baseUrl == null || ae.mover.assistant.ModelServer.host(baseUrl) == null) {
                throw ApiException.validation("اكتب عنوان خادم النموذج.");
            }
        }
        String stored = storedAssistantKey();
        String apiKey = in.apiKey() == null ? stored : (in.apiKey().isEmpty() ? null : in.apiKey());
        Assistant kept = new Assistant(enabled, baseUrl, model, null, timeout, !Boolean.FALSE.equals(in.readFiles()));
        write("ASSISTANT", kept, apiKey, ctx.personId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("enabled", enabled);
        detail.put("baseUrl", baseUrl);
        detail.put("model", model);
        detail.put("timeoutSeconds", timeout);
        detail.put("readFiles", kept.readFiles());
        detail.put("apiKeyChanged", in.apiKey() != null);
        audit.recordAs(ctx.actor(), "INTEGRATION_ASSISTANT_SAVED", "SETTINGS", "integration/assistant",
                "إعدادات التكامل — المساعد الذكي", detail, "حفظ إعدادات المساعد");
        return assistantView(ctx);
    }

    @Transactional
    public Map<String, Object> clearAssistant(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        jdbc.sql("delete from integration_setting where kind = 'ASSISTANT'").update();
        renew();
        audit.recordAs(ctx.actor(), "INTEGRATION_ASSISTANT_CLEARED", "SETTINGS", "integration/assistant",
                "إعدادات التكامل — المساعد الذكي", Map.of(), "العودة إلى إعدادات ملف البيئة");
        return assistantView(ctx);
    }

    public String storedAssistantKey() {
        Stored<Assistant> a = stored("ASSISTANT", Assistant.class);
        return a == null ? null : a.secret();
    }

    // ---- common --------------------------------------------------------------------------------------------------

    /** A URL without its trailing slash. */
    private static String strip(String url) {
        if (url == null) {
            return null;
        }
        String u = url;
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }
}
