package ae.mover.security;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.common.Hashing;
import ae.mover.common.Json;

/**
 * OpenID Connect Authorization Code flow with PKCE (S256), run by the server: the browser never holds provider tokens.
 * Each attempt is single use, expires after ten minutes, and is bound to the browser that started it by an HttpOnly
 * cookie, so a stolen callback URL cannot complete someone else's sign-in. The ID token is verified against the
 * provider's published keys, issuer, audience, expiry and the nonce of this attempt.
 *
 * <p>Two independent providers (ADR-071): the automatic one ({@link Provider#ENTERPRISE}: the external enterprise realm once
 * configured) and the local platform one ({@link Provider#PLATFORM}). Each has its own endpoints, client, expected issuer and
 * audience, and its own key cache, so a token is never accepted through the other provider. The provider of an attempt is kept
 * in the namespace of its generated nonce ({@code enterprise.} / {@code platform.}): the stored attempt selects the exchange and
 * the checks, and the whole nonce is verified exactly in the signed ID token. Purposes stay LOGIN / REAUTH (no migration).
 *
 * <p>The lasting platform accounts may also sign in with the manual form through the backend-only platform-password client
 * (ADR-070, {@link #platformPassword}); never the browser client.
 */
@Component
public class OidcClient {

    private static final Logger log = LoggerFactory.getLogger(OidcClient.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration ATTEMPT_LIFETIME = Duration.ofMinutes(10);
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(60);
    /**
     * How far this server's clock may be from the provider's, as MOVER (the VM's ran an hour fast: every ID token, good for a
     * minute, was «expired» and nobody could sign in). See {@link #requireTimes}.
     */
    private static final Duration MAX_CLOCK_DIFFERENCE = Duration.ofHours(12);
    /** Every public-key signature Keycloak offers: a realm or a client may be set to any of them (RS256 is only its default). */
    private static final Set<JWSAlgorithm> ALGORITHMS = Set.of(JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512, JWSAlgorithm.PS256,
            JWSAlgorithm.PS384, JWSAlgorithm.PS512, JWSAlgorithm.ES256, JWSAlgorithm.ES384, JWSAlgorithm.ES512);
    private static final Duration SERVER_CHECKED_FOR = Duration.ofMinutes(5);
    private static final String DISCOVERY = "/.well-known/openid-configuration";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final IntegrationSettingsService settings;
    private final Json json;
    /** One key cache per provider: the platform verifier never sees the enterprise keys, and the reverse. */
    private final Map<Provider, JWKSource<SecurityContext>> keys = new EnumMap<>(Provider.class);
    /** The settings version the key caches were built for (ADR-092): a saved Keycloak renews them. */
    private long keysVersion = -1;
    /** The last good answer of the automatic provider's discovery document (the settings version it was for, and when). */
    private record Checked(long version, Instant at) {
    }

    private volatile Checked checked;

    public OidcClient(JdbcClient jdbc, Clock clock, IntegrationSettingsService settings, Json json) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.settings = settings;
        this.json = json;
    }

    /** The providers in force: the Keycloak saved in «إعدادات التكامل» as the automatic one, else the environment (ADR-092). */
    private OidcProperties props() {
        return settings.oidc();
    }

    /** The back channel's HTTP client, with the trust of the CA folder and the pasted certificates. */
    private HttpClient http() {
        return settings.http();
    }

    /** The provider an attempt or a session belongs to; its name is the namespace of the attempt's nonce. */
    public enum Provider {
        ENTERPRISE("enterprise."), PLATFORM("platform.");

        private final String namespace;

        Provider(String namespace) {
            this.namespace = namespace;
        }

        /** The provider of a stored attempt; an attempt from before the namespaces is the automatic provider's. */
        static Provider ofNonce(String nonce) {
            return nonce != null && nonce.startsWith(PLATFORM.namespace) ? PLATFORM : ENTERPRISE;
        }
    }

    private OidcProperties.Provider endpoints(Provider p) {
        return p == Provider.PLATFORM ? props().platform() : props().automatic();
    }

    /** Automatic sign-in is configured. */
    public boolean configured() {
        return props().configured();
    }

    /** The words on the automatic button, when the settings name them. */
    public String label() {
        return settings.oidcLabel();
    }

    /** The manual form can sign in a lasting platform account (the platform-password client exists and accounts are named). */
    public boolean passwordConfigured() {
        return props().passwordConfigured() && !props().platformAccounts().isEmpty();
    }

    /**
     * The provider of a TMRKZ session, from the issuer stored with it: the platform provider when it is a separate realm and
     * issued this session; otherwise the automatic one.
     */
    public Provider providerOf(String sessionIssuer) {
        return props().separateProviders() && props().platformIssuer().equals(sessionIssuer) ? Provider.PLATFORM : Provider.ENTERPRISE;
    }

    public record Started(String redirectUrl, String browserBinding) {
    }

    /**
     * {@code platformRole}: the provider states the realm role of a platform account (never true on the directory path).
     * {@code profile}: what the directory states about the person's employment (ADR-068), never null.
     */
    public record Identity(String issuer, String subject, String enterpriseKey, String displayName, String username,
                           Instant authTime, String idToken, String purpose, String returnTo, String sessionId, boolean platformRole,
                           DirectoryProfile profile) {

        public Identity {
            profile = profile == null ? DirectoryProfile.EMPTY : profile;
        }

        public Identity(String issuer, String subject, String enterpriseKey, String displayName, String username, Instant authTime,
                        String idToken, String purpose, String returnTo, String sessionId, boolean platformRole) {
            this(issuer, subject, enterpriseKey, displayName, username, authTime, idToken, purpose, returnTo, sessionId, platformRole, null);
        }

        @Override
        public String toString() {
            return "Identity[" + issuer + ", " + subject + "]"; // never the token
        }
    }

    /** The provider refused the submitted platform password (the caller counts it like a wrong directory password). */
    public static final class PasswordRejected extends Exception {
        PasswordRejected() {
            super("platform password rejected", null, false, false);
        }
    }

    /** Automatic sign-in or step-up through the automatic provider. */
    public Started start(String purpose, String returnTo, String sessionId) {
        return start(purpose, returnTo, sessionId, Provider.ENTERPRISE);
    }

    public Started start(String purpose, String returnTo, String sessionId, Provider provider) {
        OidcProperties.Provider p = endpoints(provider);
        if (!p.configured()) {
            throw new ApiException(ErrorCode.IDENTITY_PROVIDER_NOT_CONFIGURED,
                    "الدخول المؤسسي غير مهيأ في بيئة التشغيل؛ لا يوجد دخول بديل.");
        }
        if (provider == Provider.ENTERPRISE) {
            requireServer(p);
        }
        String state = random(32);
        String browser = random(32);
        String verifier = random(48);
        String nonce = provider.namespace + random(24);
        Instant now = clock.instant();
        jdbc.sql("delete from oidc_login where expires_at < :now").param("now", Db.ts(now)).update();
        jdbc.sql("""
                insert into oidc_login(state_hash, browser_hash, code_verifier, nonce, purpose, return_to, session_id, created_at, expires_at)
                values (:s, :b, :v, :n, :p, :r, :sid, :now, :exp)""")
                .param("s", Hashing.sha256(state)).param("b", Hashing.sha256(browser)).param("v", verifier).param("n", nonce)
                .param("p", purpose).param("r", safeReturn(returnTo)).param("sid", sessionId).param("now", Db.ts(now))
                .param("exp", Db.ts(now.plus(ATTEMPT_LIFETIME))).update();
        Map<String, String> q = new LinkedHashMap<>();
        q.put("response_type", "code");
        q.put("client_id", p.clientId());
        q.put("redirect_uri", p.redirectUri());
        q.put("scope", provider == Provider.PLATFORM ? OidcProperties.DEFAULT_SCOPE : props().scope());
        q.put("state", state);
        q.put("nonce", nonce);
        q.put("code_challenge", challenge(verifier));
        q.put("code_challenge_method", "S256");
        q.put("ui_locales", "ar");
        // max_age obliges the provider to return auth_time (OIDC Core 3.1.2.1); a step-up asks for a fresh authentication.
        if ("REAUTH".equals(purpose)) {
            q.put("prompt", "login");
            q.put("max_age", "0");
        } else {
            q.put("max_age", String.valueOf(props().loginMaxAgeSeconds()));
        }
        return new Started(p.authorizationEndpoint() + "?" + form(q), browser);
    }

    /** Completes the attempt identified by {@code state}; any failure is a refusal, never a fallback. */
    public Identity complete(String code, String state, String browserBinding) {
        if (code == null || state == null || browserBinding == null) {
            throw failed("بيانات العودة من مزود الهوية ناقصة.");
        }
        Map<String, Object> attempt = jdbc.sql("delete from oidc_login where state_hash = :s returning *")
                .param("s", Hashing.sha256(state)).query().listOfRows().stream().findFirst().orElse(null);
        if (attempt == null || Db.toInstant(attempt.get("expires_at")).isBefore(clock.instant())) {
            throw failed("انتهت صلاحية محاولة الدخول أو استُخدمت من قبل؛ ابدأ الدخول من جديد.", "STATE");
        }
        if (!MessageDigest.isEqual(Hashing.sha256(browserBinding).getBytes(StandardCharsets.US_ASCII),
                ((String) attempt.get("browser_hash")).getBytes(StandardCharsets.US_ASCII))) {
            throw failed("لم تبدأ محاولة الدخول من هذا المتصفح.", "STATE");
        }
        String nonce = (String) attempt.get("nonce");
        Provider provider = Provider.ofNonce(nonce);
        OidcProperties.Provider p = endpoints(provider);
        if (!p.configured()) {
            throw failed("مزود الهوية الذي بدأت معه المحاولة لم يعد مهيأً؛ ابدأ الدخول من جديد.");
        }
        Map<String, String> body = new LinkedHashMap<>();
        body.put("grant_type", "authorization_code");
        body.put("code", code);
        body.put("redirect_uri", p.redirectUri());
        body.put("code_verifier", (String) attempt.get("code_verifier"));
        HttpResponse<String> res = post(p.tokenEndpoint(), p.clientId(), p.clientSecret(), body);
        if (res.statusCode() != 200) {
            String error = errorOf(res.body());
            log.warn("OIDC token exchange refused with HTTP {} ({})", res.statusCode(), safeError(error));
            throw clientRefused(res.statusCode(), error)
                    ? failed("رفض Keycloak سر العميل المضبوط لتمركز.", "CLIENT_SECRET")
                    : failed("رفض مزود الهوية إتمام الدخول.", "CODE_REFUSED");
        }
        String idToken = json.tree(res.body()).path("id_token").asText(null);
        if (idToken == null) {
            throw failed("لم يُرجع مزود الهوية رمز الهوية.");
        }
        JWTClaimsSet claims = verify(provider, idToken, nonce, p.clientId());
        try {
            Instant at = authenticationTime(claims, (String) attempt.get("purpose"), Db.toInstant(attempt.get("created_at")));
            return identity(provider, claims, at, idToken, (String) attempt.get("purpose"), (String) attempt.get("return_to"),
                    (String) attempt.get("session_id"));
        } catch (java.text.ParseException e) {
            throw failed("رمز الهوية يحمل بيانات غير صالحة.");
        }
    }

    /**
     * Manual sign-in of a lasting platform account (ADR-070): the submitted login and password go only to the local provider's
     * backend-only confidential client (direct password grant). A login the installation does not name never reaches that client.
     * The returned ID token is verified with the platform provider's own keys, issuer and the dedicated client as audience; its
     * user must be the submitted login, named by the installation, and hold the provider's {@code tmrkz-platform} role.
     *
     * @throws PasswordRejected the provider refused the login and password (to be counted by the caller's throttle)
     */
    public Identity platformPassword(String login, String password) throws PasswordRejected {
        if (!passwordConfigured()) {
            throw new ApiException(ErrorCode.IDENTITY_PROVIDER_NOT_CONFIGURED, "دخول حسابات المنصة اليدوي غير مهيأ في هذه البيئة.");
        }
        String account = login == null ? null : login.trim().toLowerCase(Locale.ROOT);
        if (account == null || !props().platformAccount(account)) {
            throw failed("اسم المستخدم أو كلمة المرور غير صحيحة.");
        }
        if (password == null || password.isEmpty() || password.length() > 1024) {
            throw new PasswordRejected();
        }
        OidcProperties.Provider p = props().platform();
        Instant started = clock.instant();
        Map<String, String> body = new LinkedHashMap<>();
        body.put("grant_type", "password");
        body.put("username", account);
        body.put("password", password);
        body.put("scope", "openid profile");
        HttpResponse<String> res = post(p.tokenEndpoint(), props().passwordClientId(), props().passwordClientSecret(), body);
        if (res.statusCode() >= 500) {
            log.warn("Platform password grant: provider answered HTTP {}", res.statusCode());
            throw new ApiException(ErrorCode.IDENTITY_PROVIDER_UNAVAILABLE, "تعذر الوصول إلى مزود الهوية؛ لا يوجد دخول بديل.");
        }
        if (res.statusCode() != 200) {
            String error = json.tree(res.body()).path("error").asText("");
            if ("invalid_grant".equals(error)) {
                throw new PasswordRejected();
            }
            log.warn("Platform password grant refused with HTTP {} ({})", res.statusCode(), safeError(error));
            throw failed("رفض مزود الهوية إتمام الدخول.");
        }
        String idToken = json.tree(res.body()).path("id_token").asText(null);
        if (idToken == null) {
            throw failed("لم يُرجع مزود الهوية رمز الهوية.");
        }
        JWTClaimsSet claims = verify(Provider.PLATFORM, idToken, null, props().passwordClientId());
        try {
            String azp = claims.getStringClaim("azp");
            if (azp != null && !props().passwordClientId().equals(azp)) {
                throw failed("رمز الهوية صادر لتطبيق آخر.");
            }
            String username = claims.getStringClaim("preferred_username");
            String stated = username == null ? null : username.trim().toLowerCase(Locale.ROOT);
            if (!account.equals(stated) || !props().platformAccount(stated)) {
                log.warn("Platform password grant refused: the ID token names another user");
                throw failed("رمز الهوية لا يخص الحساب المُدخل.");
            }
            Instant at = directGrantTime(claims, started);
            Identity id = identity(Provider.PLATFORM, claims, at, idToken, "LOGIN", "/", null);
            if (!id.platformRole()) {
                // the provider no longer states the platform role: entry refused, never an ordinary sign-in through this client
                throw new ApiException(ErrorCode.IDENTITY_NOT_LINKED, "لم يعد هذا الحساب من حسابات المنصة الدائمة.",
                        Map.of("reason", "PLATFORM_REVOKED"));
            }
            return id;
        } catch (java.text.ParseException e) {
            throw failed("رمز الهوية يحمل بيانات غير صالحة.");
        }
    }

    private Identity identity(Provider provider, JWTClaimsSet claims, Instant at, String idToken, String purpose, String returnTo,
                              String sessionId) throws java.text.ParseException {
        String name = claims.getStringClaim("name");
        String username = claims.getStringClaim(provider == Provider.PLATFORM ? OidcProperties.DEFAULT_USERNAME_CLAIM : props().usernameClaim());
        Object key = "DOMAIN_ACCOUNT".equals(props().linkKey()) ? username : claims.getClaim(props().enterpriseKeyClaim());
        String enterpriseKey = key instanceof List<?> l ? (l.size() == 1 ? String.valueOf(l.get(0)) : null)
                : key == null ? null : String.valueOf(key).trim();
        Object roles = claims.getClaim(OidcProperties.ROLES_CLAIM);
        boolean platform = roles instanceof List<?> r ? r.contains(OidcProperties.PLATFORM_ROLE) : OidcProperties.PLATFORM_ROLE.equals(roles);
        DirectoryProfile profile = new DirectoryProfile(single(claims, props().enterpriseKeyClaim()), single(claims, props().rankClaim()),
                single(claims, props().positionClaim()), single(claims, props().unitIdClaim()), single(claims, props().unitNameClaim()),
                single(claims, props().mainUnitIdClaim()), props().employmentClaims());
        if (profile.rank() == null && profile.position() == null && profile.unitId() == null && profile.unitName() == null
                && profile.mainUnitId() == null) {
            // ADR-159: claims are named here but the provider sends none of them; what the directory stated earlier is not wiped
            profile = new DirectoryProfile(profile.employeeNumber(), null, null, null, null, null, false);
        }
        return new Identity(claims.getIssuer(), claims.getSubject(), enterpriseKey == null || enterpriseKey.isEmpty() ? null : enterpriseKey,
                name, username, at, idToken, purpose, returnTo, sessionId, platform, profile);
    }

    private HttpResponse<String> post(String endpoint, String clientId, String clientSecret, Map<String, String> body) {
        try {
            return http().send(tokenRequest(endpoint, clientId, clientSecret, body, props().httpTimeoutMs()), HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException e) {
            log.warn("OIDC token endpoint unreachable: {}", e.getMessage());
            throw new ApiException(ErrorCode.IDENTITY_PROVIDER_UNAVAILABLE, "تعذر الوصول إلى مزود الهوية؛ لا يوجد دخول بديل.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.IDENTITY_PROVIDER_UNAVAILABLE, "انقطع الاتصال بمزود الهوية.");
        }
    }

    /** A call to the token endpoint as this client: with its secret, or (a public client, PKCE only) with its name alone. */
    private static HttpRequest tokenRequest(String endpoint, String clientId, String clientSecret, Map<String, String> body, int timeoutMs) {
        Map<String, String> fields = new LinkedHashMap<>(body);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/x-www-form-urlencoded");
        if (clientSecret == null) {
            fields.put("client_id", clientId);
        } else {
            b.header("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString((enc(clientId) + ":" + enc(clientSecret)).getBytes(StandardCharsets.UTF_8)));
        }
        return b.POST(HttpRequest.BodyPublishers.ofString(form(fields))).build();
    }

    /** The provider's error code in an answer; empty when the answer is not its JSON. */
    private String errorOf(String body) {
        try {
            return json.tree(body).path("error").asText("");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** The provider refused US — the client's name or secret — and not the person or the code. */
    private static boolean clientRefused(int status, String error) {
        return status == 401 || "invalid_client".equals(error) || "unauthorized_client".equals(error);
    }

    private static String safeError(String error) {
        return error == null ? "" : error.replaceAll("[^A-Za-z_]", "");
    }

    /** One text value of a configured claim (null name: not read); a list counts only when it holds exactly one value. */
    static String single(JWTClaimsSet claims, String name) {
        if (name == null) {
            return null;
        }
        Object v = claims.getClaim(name);
        if (v instanceof List<?> l) {
            v = l.size() == 1 ? l.get(0) : null;
        }
        return v instanceof String || v instanceof Number ? String.valueOf(v) : null;
    }

    /**
     * When the person authenticated (OIDC {@code auth_time}), in this server's time. Judged by the PROVIDER's clock, whose
     * present is the token's own issue time ({@link #requireTimes}): not in its future, not older than the requested age; a
     * step-up ({@code max_age=0}) must have authenticated after the step-up began. The issue time is never taken as the
     * authentication time: a sign-in whose token states none is admitted as MOVER admits it, with no proven time (null), so the
     * first approval asks for a step-up; a step-up without it is refused.
     */
    Instant authenticationTime(JWTClaimsSet claims, String purpose, Instant attemptStarted) {
        boolean stepUp = "REAUTH".equals(purpose);
        Object value = claims.getClaim("auth_time");
        if (value == null && !stepUp) {
            return null;
        }
        if (!(value instanceof Number n)) {
            throw failed("لم يُثبت مزود الهوية وقت المصادقة؛ رُفض الدخول.", "NO_AUTH_TIME");
        }
        Instant at = Instant.ofEpochSecond(n.longValue());
        Instant now = clock.instant();
        Instant issued = claims.getIssueTime().toInstant();
        if (at.isAfter(issued.plus(CLOCK_SKEW))) {
            throw failed("وقت المصادقة في رمز الهوية لاحق لوقت إصداره؛ رُفض الدخول.", "AUTH_TIME");
        }
        Instant earliest = stepUp ? issued.minus(Duration.between(attemptStarted, now)) : issued.minusSeconds(props().loginMaxAgeSeconds());
        if (at.isBefore(earliest.minus(CLOCK_SKEW))) {
            throw failed(stepUp ? "لم تُجرَ إعادة تحقق جديدة لدى مزود الهوية." : "انقضت مدة المصادقة المسموحة؛ سجّل الدخول من جديد.", "AUTH_TIME");
        }
        Instant ours = at.plus(Duration.between(issued, now));
        return ours.isAfter(now) ? now : ours;
    }

    /**
     * The password verification time of the synchronous direct password grant ONLY (ADR-070). Keycloak issues this ID token only
     * after it has checked the submitted password, and omits {@code auth_time}; so the verified {@code iat} of a token issued for
     * this very attempt is that time: it must be no earlier than the attempt began and not in the future (60 s clock skew each
     * way). When the provider does state {@code auth_time}, it is mandatory and must be just as fresh. Never used for an
     * authorization-code response or a step-up, which always require {@code auth_time}.
     */
    Instant directGrantTime(JWTClaimsSet claims, Instant attemptStarted) {
        Instant now = clock.instant();
        java.util.Date iat = claims.getIssueTime();
        if (iat == null) {
            throw failed("لم يُثبت مزود الهوية وقت إصدار رمز الهوية؛ رُفض الدخول.");
        }
        Instant issued = iat.toInstant();
        Instant at = issued;
        if (claims.getClaims().containsKey("auth_time")) {
            if (!(claims.getClaim("auth_time") instanceof Number n)) {
                throw failed("وقت المصادقة في رمز الهوية غير صالح؛ رُفض الدخول.");
            }
            at = Instant.ofEpochSecond(n.longValue());
        }
        for (Instant t : List.of(issued, at)) {
            if (t.isAfter(now.plus(CLOCK_SKEW))) {
                throw failed("وقت المصادقة في رمز الهوية لاحق للوقت الحالي؛ رُفض الدخول.");
            }
            if (t.isBefore(attemptStarted.minus(CLOCK_SKEW))) {
                throw failed("رمز الهوية لم يصدر لهذه المحاولة؛ رُفض الدخول.");
            }
        }
        return at;
    }

    /**
     * The signed ID token of {@code provider}: its own keys, its issuer, {@code audience} among the audiences, its times, and —
     * for a browser attempt — exactly this attempt's nonce.
     */
    JWTClaimsSet verify(Provider provider, String idToken, String nonce, String audience) {
        OidcProperties.Provider p = endpoints(provider);
        if (p.issuer() == null || audience == null) {
            throw failed("مزود الهوية غير مهيأ؛ رُفض الدخول.");
        }
        try {
            JWTClaimsSet.Builder exact = new JWTClaimsSet.Builder().issuer(p.issuer());
            if (nonce != null) {
                exact.claim("nonce", nonce);
            }
            DefaultJWTClaimsVerifier<SecurityContext> rules = new DefaultJWTClaimsVerifier<>(audience, exact.build(), Set.of("sub", "iat", "exp"));
            if (nonce != null) {
                rules.setMaxClockSkew((int) MAX_CLOCK_DIFFERENCE.toSeconds() + 3600); // the times are judged by requireTimes
            }
            SignedJWT jwt = SignedJWT.parse(idToken);
            JWTClaimsSet claims;
            if (JWSAlgorithm.EdDSA.equals(jwt.getHeader().getAlgorithm()) || JWSAlgorithm.Ed25519.equals(jwt.getHeader().getAlgorithm())) {
                requireEd25519(provider, jwt);
                claims = jwt.getJWTClaimsSet();
                rules.verify(claims, null);
            } else {
                DefaultJWTProcessor<SecurityContext> proc = new DefaultJWTProcessor<>();
                proc.setJWSKeySelector(new JWSVerificationKeySelector<>(ALGORITHMS, keys(provider)));
                proc.setJWTClaimsSetVerifier(rules);
                claims = proc.process(jwt, null);
            }
            String azp = claims.getStringClaim("azp");
            if (azp == null ? claims.getAudience().size() > 1 : !audience.equals(azp)) {
                throw failed("رمز الهوية صادر لتطبيق آخر.", "AUDIENCE");
            }
            if (nonce != null) {
                requireTimes(claims);
            }
            return claims;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            String why = whyRejected(idToken, p.issuer(), audience, nonce);
            log.warn("ID token rejected ({}): {}", why, e.getMessage());
            throw failed("تعذر التحقق من رمز الهوية الصادر من المزود.", why);
        }
    }

    /**
     * {@code iat}, {@code exp} and {@code nbf} against the PROVIDER's clock, not ours, as MOVER. The provider's present is the
     * token's own {@code iat}: it came just now, over the back channel, and carries the nonce made for this very sign-in at most
     * ten minutes ago (already compared, and spent), so it cannot be an old one whatever our clock says. Half a day of difference
     * is no clock error any more and is refused.
     */
    private void requireTimes(JWTClaimsSet claims) {
        Instant issued = claims.getIssueTime().toInstant();
        Duration difference = Duration.between(issued, clock.instant());
        if (difference.abs().compareTo(MAX_CLOCK_DIFFERENCE) > 0 || !claims.getExpirationTime().toInstant().isAfter(issued)
                || claims.getNotBeforeTime() != null && claims.getNotBeforeTime().toInstant().isAfter(issued.plus(CLOCK_SKEW))) {
            log.warn("ID token rejected (CLOCK): issued {} seconds from this server's clock", difference.toSeconds());
            throw failed("وقت رمز الهوية لا يطابق وقت الخادم؛ رُفض الدخول.", "CLOCK");
        }
        if (difference.abs().compareTo(CLOCK_SKEW) > 0) {
            log.warn("This server's clock is {} seconds {} the identity provider's; the sign-in was judged by the provider's clock",
                    difference.abs().toSeconds(), difference.isNegative() ? "behind" : "ahead of");
        }
    }

    /** Ed25519, which Keycloak also offers and the library's own processor does not verify; the provider's published key only. */
    private void requireEd25519(Provider provider, SignedJWT jwt) throws Exception {
        List<com.nimbusds.jose.jwk.JWK> found = keys(provider).get(new com.nimbusds.jose.jwk.JWKSelector(new com.nimbusds.jose.jwk.JWKMatcher.Builder()
                .keyType(com.nimbusds.jose.jwk.KeyType.OKP).curve(com.nimbusds.jose.jwk.Curve.Ed25519).keyID(jwt.getHeader().getKeyID()).build()), null);
        for (com.nimbusds.jose.jwk.JWK k : found) {
            byte[] le = k.toOctetKeyPair().getX().decode(); // the point as RFC 8032 writes it: little-endian y, x's parity on top
            byte[] y = new byte[le.length];
            for (int i = 0; i < le.length; i++) {
                y[i] = le[le.length - 1 - i];
            }
            boolean odd = (y[0] & 0x80) != 0;
            y[0] &= 0x7f;
            java.security.Signature sig = java.security.Signature.getInstance("Ed25519");
            sig.initVerify(java.security.KeyFactory.getInstance("Ed25519").generatePublic(new java.security.spec.EdECPublicKeySpec(
                    java.security.spec.NamedParameterSpec.ED25519, new java.security.spec.EdECPoint(odd, new java.math.BigInteger(1, y)))));
            sig.update(jwt.getSigningInput());
            if (sig.verify(jwt.getSignature().decode())) {
                return;
            }
        }
        throw new com.nimbusds.jose.JOSEException("no published Ed25519 key verifies the signature");
    }

    /** Which check refused a token, for the sign-in page and the log: a fixed word, never a value from the token. */
    private static String whyRejected(String idToken, String issuer, String audience, String nonce) {
        try {
            JWTClaimsSet c = SignedJWT.parse(idToken).getJWTClaimsSet();
            return !issuer.equals(c.getIssuer()) ? "ISSUER" : !c.getAudience().contains(audience) ? "AUDIENCE"
                    : nonce != null && !nonce.equals(c.getClaim("nonce")) ? "STATE" : "SIGNATURE";
        } catch (java.text.ParseException e) {
            return "SIGNATURE";
        }
    }

    private JWKSource<SecurityContext> keys(Provider provider) throws java.net.MalformedURLException {
        synchronized (keys) {
            long v = settings.version();
            if (v != keysVersion) {
                keys.clear();
                keysVersion = v;
            }
            JWKSource<SecurityContext> k = keys.get(provider);
            if (k == null) {
                DefaultResourceRetriever retriever = new DefaultResourceRetriever(props().httpTimeoutMs(), props().httpTimeoutMs(), 512 * 1024,
                        true, settings.ssl().getSocketFactory());
                k = JWKSourceBuilder.create(URI.create(endpoints(provider).jwksEndpoint()).toURL(), retriever).retrying(true).build();
                keys.put(provider, k);
            }
            return k;
        }
    }

    /** The outcome of a test of Keycloak values (ADR-092); {@code step} names the cause; never a secret. */
    public record Probe(boolean ok, String step, String message, String issuer, Integer keys) {

        private static Probe no(String step, String message) {
            return new Probe(false, step, message, null, null);
        }
    }

    private static final String SERVER = "«عنوان خادم Keycloak»";

    /**
     * The realm of unsaved or saved values: its discovery document over the back channel (TLS verified with the given trust), the
     * issuer it states compared with the expected one, and the key set. Each cause has its own sentence that names the field to
     * correct, as MOVER's «اختبار الاتصال» (owner, 16 and 17 Dec 2026).
     */
    public Probe probe(OidcProperties.Provider p, javax.net.ssl.SSLContext ssl, int timeoutMs) {
        return probe(p, testClient(ssl, timeoutMs), timeoutMs);
    }

    private static HttpClient testClient(javax.net.ssl.SSLContext ssl, int timeoutMs) {
        return HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).followRedirects(HttpClient.Redirect.NEVER).sslContext(ssl).build();
    }

    private HttpResponse<String> get(HttpClient client, String url, int timeoutMs) throws java.io.IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(timeoutMs)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    /** The issuer a discovery answer states, or null when the answer is no such document. */
    private String issuerIn(HttpResponse<String> d) {
        try {
            return d.statusCode() == 200 ? json.tree(d.body()).path("issuer").asText(null) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Probe probe(OidcProperties.Provider p, HttpClient client, int timeoutMs) {
        String realm = p.backChannel().substring(p.backChannel().lastIndexOf('/') + 1);
        try {
            HttpResponse<String> d = get(client, p.backChannel() + DISCOVERY, timeoutMs);
            if (d.statusCode() == 404) {
                return Probe.no("REALM", realmMissing(p, client, timeoutMs, realm));
            }
            if (d.statusCode() != 200) {
                return Probe.no("STATUS", "الخادم أجاب بالرمز HTTP " + d.statusCode() + " بدل وثيقة التعريف. راجع " + SERVER + ".");
            }
            String stated = issuerIn(d);
            if (stated == null) {
                return Probe.no("NOT_KEYCLOAK", "العنوان في " + SERVER + " يجيب، لكنه ليس خادم Keycloak (لا توجد وثيقة تعريف). راجع العنوان.");
            }
            if (!stated.equals(p.issuer())) {
                return new Probe(false, "ISSUER", "الخادم يعمل والمجال موجود، لكن Keycloak يعرّف نفسه بعنوان آخر. اكتب في «المُصدر (Issuer)» هذا العنوان كما هو: "
                        + plain(stated) + " (المتوقع الآن: " + plain(p.issuer()) + ")", stated, null);
            }
            HttpResponse<String> k = get(client, p.jwksEndpoint(), timeoutMs);
            if (k.statusCode() != 200) {
                return new Probe(false, "KEYS", "لم تُقرأ مفاتيح التوقيع (HTTP " + k.statusCode() + ").", stated, null);
            }
            int n = json.tree(k.body()).path("keys").size();
            return new Probe(true, "OK", "نجح الاتصال: المُصدر مطابق و" + n + " مفتاح توقيع.", stated, n);
        } catch (javax.net.ssl.SSLException e) {
            return Probe.no("TLS", "الخادم يجيب، لكن شهادته غير موثوقة أو صدرت لاسم آخر. الصق شهادة الجهة المصدرة في «شهادة الجهة المصدرة (CA)».");
        } catch (java.io.IOException e) {
            return Probe.no("UNREACHABLE", "تعذر الوصول إلى الخادم من تمركز: " + plain(p.backChannel() + DISCOVERY) + ". راجع " + SERVER
                    + " والشبكة بين الخادمين.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Probe.no("UNREACHABLE", "انقطع الاتصال.");
        } catch (RuntimeException e) {
            log.info("Keycloak test: answer not understood ({})", e.getClass().getSimpleName());
            return Probe.no("ERROR", "أجاب الخادم بما لا يُفهم. راجع " + SERVER + ".");
        }
    }

    /** A Keycloak before version 17 answers under /auth: the same realm is asked there before its name is called wrong. */
    private String realmMissing(OidcProperties.Provider p, HttpClient client, int timeoutMs, String realm) throws InterruptedException {
        String base = p.backChannel().substring(0, p.backChannel().lastIndexOf("/realms/"));
        if (!base.endsWith("/auth")) {
            try {
                if (issuerIn(get(client, base + "/auth/realms/" + realm + DISCOVERY, timeoutMs)) != null) {
                    return "المجال «" + plain(realm) + "» موجود، لكن تحت /auth. اكتب في " + SERVER + ": " + plain(base + "/auth");
                }
            } catch (java.io.IOException e) {
                // the plain sentence below
            }
        }
        return "الخادم يجيب، لكن لا يوجد فيه مجال باسم «" + plain(realm) + "». راجع «المجال (Realm)» (حالة الأحرف مهمة) و" + SERVER + ".";
    }

    /**
     * «اختبار الاتصال» of the settings screen, as MOVER's: the realm ({@link #probe}), and then whether Keycloak would take US at
     * the next sign-in — the client's name, the registered return address, the secret. Nobody signs in: an authorization page is
     * asked for and not followed, and a code that never existed is offered. An answer that says none of these plainly is no problem.
     */
    public Probe check(OidcProperties.Provider p, String scope, javax.net.ssl.SSLContext ssl, int timeoutMs) {
        HttpClient client = testClient(ssl, timeoutMs);
        Probe realm = probe(p, client, timeoutMs);
        if (!realm.ok()) {
            return realm;
        }
        try {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("response_type", "code");
            q.put("client_id", p.clientId());
            q.put("redirect_uri", p.redirectUri());
            q.put("scope", scope);
            q.put("state", "tmrkz-check");
            q.put("nonce", "tmrkz-check");
            q.put("code_challenge", challenge(CHECK_VERIFIER));
            q.put("code_challenge_method", "S256");
            q.put("ui_locales", "en"); // its refusal page is read below
            HttpResponse<String> page = get(client, p.backChannel() + "/protocol/openid-connect/auth?" + form(q), timeoutMs);
            if (page.statusCode() == 400 && page.body().contains("redirect_uri")) {
                return new Probe(false, "REDIRECT", "الخادم والمجال والعميل صحيحة، لكن عنوان العودة غير مسجّل في Keycloak: " + plain(p.redirectUri())
                        + ". اطلب من مسؤول Keycloak إضافته إلى العميل، أو اكتب في «عنوان العودة» العنوان المسجّل هناك.", realm.issuer(), realm.keys());
            }
            if (page.statusCode() == 400 && page.body().contains("lient not found")) {
                return new Probe(false, "CLIENT", "الخادم والمجال صحيحان، لكن لا يوجد في Keycloak عميل باسم «" + plain(p.clientId())
                        + "». راجع «معرّف العميل (Client ID)» (حالة الأحرف مهمة).", realm.issuer(), realm.keys());
            }
            HttpResponse<String> token = client.send(tokenRequest(p.tokenEndpoint(), p.clientId(), p.clientSecret(), Map.of("grant_type",
                    "authorization_code", "code", "tmrkz-check", "redirect_uri", p.redirectUri(), "code_verifier", CHECK_VERIFIER), timeoutMs),
                    HttpResponse.BodyHandlers.ofString());
            if (clientRefused(token.statusCode(), errorOf(token.body()))) {
                return new Probe(false, "SECRET", "الخادم والمجال والعميل وعنوان العودة صحيحة، لكن Keycloak رفض «سر العميل (Client Secret)»"
                        + (p.clientSecret() == null ? " (الحقل فارغ)" : "") + ". انسخه من Keycloak: Clients ← " + plain(p.clientId()) + " ← Credentials.",
                        realm.issuer(), realm.keys());
            }
        } catch (java.io.IOException e) {
            log.info("Keycloak test: the client could not be checked ({})", e.getClass().getSimpleName());
            return new Probe(true, "REALM_ONLY", "الخادم والمجال صحيحان، لكن انقطع الاتصال قبل فحص العميل والسر. أعد الاختبار.", realm.issuer(), realm.keys());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Probe.no("UNREACHABLE", "انقطع الاتصال.");
        }
        return new Probe(true, "OK", "الخادم والمجال والعميل وعنوان العودة والسر: كلها مقبولة لدى Keycloak.", realm.issuer(), realm.keys());
    }

    private static final String CHECK_VERIFIER = "tmrkz-check".repeat(5);

    /** An address or a name from outside, short and on one line. */
    private static String plain(String value) {
        String s = value == null ? "" : value.replaceAll("[\\x00-\\x20\\x7f<>\"']+", " ").trim();
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    /**
     * Before the browser is sent anywhere, as MOVER: is the realm there, reachable over verified TLS, and the issuer we were told
     * to trust? A dead or wrong server then answers on TMRKZ's own page, in plain words, and a wrong issuer is caught before a
     * person types a password. A good answer is remembered for five minutes.
     */
    private void requireServer(OidcProperties.Provider p) {
        long v = settings.version();
        Checked c = checked;
        if (c != null && c.version() == v && clock.instant().isBefore(c.at().plus(SERVER_CHECKED_FOR))) {
            return;
        }
        Probe r = probe(p, http(), props().httpTimeoutMs());
        if (!r.ok()) {
            log.warn("Automatic sign-in not started ({}): {}", r.step(), r.message());
            boolean away = "UNREACHABLE".equals(r.step()) || "STATUS".equals(r.step()) || "KEYS".equals(r.step());
            throw new ApiException(away ? ErrorCode.IDENTITY_PROVIDER_UNAVAILABLE : ErrorCode.IDENTITY_PROVIDER_NOT_CONFIGURED, r.message(),
                    away ? Map.of() : Map.of("reason", "KEYCLOAK_" + r.step()));
        }
        checked = new Checked(v, clock.instant());
    }

    /**
     * ADR-109 (owner, 27 Nov 2026): ends, server to server, the provider session that issued this TMRKZ session (the session's
     * own issuer), so sign-out never sends the browser to the provider and always returns to the TMRKZ sign-in page. It is
     * OIDC RP-initiated logout sent as a form POST over the back channel: the session's ID token as hint and the client it was
     * issued to (a platform session from the manual form holds the password client's token: that client ends it). Without a
     * post-logout address the provider redirects nowhere; with the hint it ends that session without its own cookie and without
     * a confirmation page. Returns whether the provider ended it; false when the session's issuer is no configured provider, it
     * holds no token, or the provider refused or could not be reached: then only the TMRKZ session ends.
     */
    public boolean endProviderSession(String sessionIssuer, String idToken) {
        if (sessionIssuer == null || idToken == null) {
            return false;
        }
        Provider provider = providerOf(sessionIssuer);
        OidcProperties.Provider p = endpoints(provider);
        if (p.issuer() == null || !p.issuer().equals(sessionIssuer)) {
            return false;
        }
        String client = props().passwordClientId() != null && sessionIssuer.equals(props().platformIssuer())
                && audience(idToken).contains(props().passwordClientId()) ? props().passwordClientId() : p.clientId();
        if (client == null) {
            return false;
        }
        Map<String, String> body = new LinkedHashMap<>();
        body.put("client_id", client);
        body.put("id_token_hint", idToken);
        try {
            HttpResponse<Void> res = http().send(HttpRequest.newBuilder(URI.create(p.backChannelEndSessionEndpoint()))
                    .timeout(Duration.ofMillis(Math.min(3000, props().httpTimeoutMs())))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(body))).build(), HttpResponse.BodyHandlers.discarding());
            if (res.statusCode() < 400) {
                return true;
            }
            log.warn("Provider sign-out answered HTTP {}: only the TMRKZ session ended", res.statusCode());
        } catch (java.io.IOException e) {
            log.warn("Provider sign-out unreachable ({}): only the TMRKZ session ended", e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    /** The audiences of a token this server stored after verifying it (read only to choose the logout client). */
    private static List<String> audience(String idToken) {
        if (idToken == null) {
            return List.of();
        }
        try {
            List<String> aud = SignedJWT.parse(idToken).getJWTClaimsSet().getAudience();
            return aud == null ? List.of() : aud;
        } catch (java.text.ParseException e) {
            return List.of();
        }
    }

    /** Only local absolute paths are accepted as return targets (no scheme, host or protocol-relative path). */
    static String safeReturn(String returnTo) {
        if (returnTo == null || !returnTo.startsWith("/") || returnTo.startsWith("//") || returnTo.contains("\\")
                || returnTo.length() > 300 || returnTo.chars().anyMatch(c -> c < 0x20)) {
            return "/";
        }
        return returnTo;
    }

    private static ApiException failed(String message) {
        return new ApiException(ErrorCode.IDENTITY_SIGN_IN_FAILED, message);
    }

    /** {@code reason}: a fixed word the sign-in page turns into its own sentence; never a value from the provider. */
    private static ApiException failed(String message, String reason) {
        return new ApiException(ErrorCode.IDENTITY_SIGN_IN_FAILED, message, Map.of("reason", reason));
    }

    private static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String form(Map<String, String> params) {
        return params.entrySet().stream().map(e -> enc(e.getKey()) + "=" + enc(e.getValue())).collect(Collectors.joining("&"));
    }

    /** For the health of the automatic sign-in path: the provider's key set answers over the back channel. */
    public boolean reachable() {
        if (!props().configured()) {
            return false;
        }
        try {
            HttpResponse<Void> r = http().send(HttpRequest.newBuilder(URI.create(props().jwksEndpoint()))
                    .timeout(Duration.ofMillis(Math.min(3000, props().httpTimeoutMs()))).GET().build(), HttpResponse.BodyHandlers.discarding());
            return r.statusCode() == 200;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }
}
