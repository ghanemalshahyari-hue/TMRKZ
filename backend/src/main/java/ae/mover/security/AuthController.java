package ae.mover.security;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.access.Grant;
import ae.mover.common.ApiException;
import ae.mover.common.ErrorCode;
import ae.mover.common.Ref;
import ae.mover.policy.PolicyService;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Enterprise sign-in only (ADR-015): the browser is sent to the identity provider and comes back to the callback,
 * which links the identity and opens a server-side session. There is no TMRKZ password, demo switch or any other
 * fallback; when the provider is not configured or unreachable the sign-in page says so.
 *
 * <p>Three routes (ADR-070, ADR-071): automatic sign-in at the automatic (external enterprise) provider; the manual form for
 * the lasting platform accounts, verified only by the local provider's platform-password client; the manual form for everyone
 * else, verified only by the directory. Step-up and logout use the session's own provider; no route falls back to another.
 */
@RestController
@RequestMapping("/api/v1")
public class AuthController {

    static final String OIDC_COOKIE = "TMRKZ_OIDC";
    private static final String OIDC_PATH = "/api/v1/auth/oidc";

    private final AuthService auth;
    private final OidcClient oidc;
    private final DirectoryAuthenticator directory;
    private final LoginThrottle throttle;
    private final OidcProperties oidcProps;
    private final IdentityService identities;
    private final AccessService access;
    private final JdbcClient jdbc;
    private final SecurityProperties props;
    private final PolicyService policies;
    private final Clock clock;
    private final ae.mover.hr.HrPeopleService hrPeople;
    /** Who a person is and where they serve, from the one source in force (ADR-152): the same words on every screen. */
    @org.springframework.beans.factory.annotation.Autowired
    private ae.mover.security.EmploymentContextResolver employment;

    public AuthController(AuthService auth, OidcClient oidc, DirectoryAuthenticator directory, LoginThrottle throttle,
                          OidcProperties oidcProps, IdentityService identities, AccessService access, JdbcClient jdbc,
                          SecurityProperties props, PolicyService policies, Clock clock, ae.mover.hr.HrPeopleService hrPeople) {
        this.hrPeople = hrPeople;
        this.auth = auth;
        this.oidc = oidc;
        this.directory = directory;
        this.throttle = throttle;
        this.oidcProps = oidcProps;
        this.identities = identities;
        this.access = access;
        this.jdbc = jdbc;
        this.props = props;
        this.policies = policies;
        this.clock = clock;
    }

    /**
     * Public: the two sign-in paths, as in TNQL — automatic through the identity provider (Keycloak) and manual with the
     * directory username and password — and whether each is configured (and the provider answers).
     */
    @GetMapping("/auth/status")
    public Map<String, Object> status() {
        boolean configured = oidc.configured();
        // manual: the directory, or the lasting platform accounts' own password client (ADR-070)
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", "OIDC");
        out.put("configured", configured);
        out.put("reachable", configured && oidc.reachable());
        out.put("manual", directory.configured() || oidc.passwordConfigured());
        out.put("label", oidc.label()); // the words on the automatic button, when the settings name them
        return out;
    }

    public record DirectoryLogin(String username, String password) {

        @Override
        public String toString() {
            return "DirectoryLogin[" + username + "]"; // never the password
        }
    }

    /**
     * Manual sign-in. A login the installation names as a lasting platform account (TMRKZ_PLATFORM_ACCOUNTS) goes first and
     * exclusively to the local provider's backend-only platform-password client (ADR-070): a refused password is never tried
     * against the directory, and the session is provider-backed. Every other login: the directory verifies the password (LDAP
     * bind over TLS); TMRKZ links and opens a session.
     */
    @PostMapping("/auth/directory/login")
    public ResponseEntity<Map<String, Object>> directoryLogin(@RequestBody(required = false) DirectoryLogin in, HttpServletRequest request) {
        String username = in == null ? null : in.username();
        String ip = request.getRemoteAddr();
        throttle.check(username, ip);
        if (oidcProps.platformAccount(username)) {
            return platformLogin(username, in.password(), ip, request);
        }
        DirectoryAuthenticator.DirectoryUser user;
        try {
            user = directory.authenticate(username, in == null ? null : in.password());
        } catch (DirectoryAuthenticator.DirectoryException e) {
            if (e.failure() == DirectoryAuthenticator.Failure.INVALID_CREDENTIALS) {
                throttle.failed(username, ip);
            }
            throw directoryError(e);
        }
        Instant now = clock.instant();
        OidcClient.Identity id = new OidcClient.Identity(directory.issuer(), user.uuid(),
                "EMPLOYEE_NUMBER".equals(oidcProps.linkKey()) ? user.employeeNumber() : user.username(),
                user.displayName(), user.username(), now, null, "LOGIN", "/", null, false, user.profile());
        UUID person = identities.resolve(id);
        throttle.succeeded(username);
        AuthService.LoginResult r = auth.issueSession(person, directory.issuer(), null, now, ip, request.getHeader("User-Agent"));
        ResponseCookie session = ResponseCookie.from(SessionFilter.COOKIE, r.token()).httpOnly(true)
                .secure(props.secureCookie()).sameSite(sameSite("Strict")).path("/").maxAge(auth.sessionLifetime()).build();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, session.toString()).body(me(r.actor()));
    }

    /**
     * A lasting platform account through the manual form (ADR-070): the local provider verifies the password and returns a
     * verified ID token; the identity then goes through the unchanged {@link IdentityService#resolve} and the session carries
     * the provider's issuer and token (continuity, provider logout and normal step-up), never the directory's.
     */
    private ResponseEntity<Map<String, Object>> platformLogin(String username, String password, String ip, HttpServletRequest request) {
        OidcClient.Identity id;
        try {
            id = oidc.platformPassword(username, password);
        } catch (OidcClient.PasswordRejected e) {
            throttle.failed(username, ip);
            throw new ApiException(ErrorCode.IDENTITY_SIGN_IN_FAILED, "اسم المستخدم أو كلمة المرور غير صحيحة.");
        }
        UUID person = identities.resolve(id);
        throttle.succeeded(username);
        AuthService.LoginResult r = auth.issueSession(person, id.issuer(), id.idToken(), id.authTime(), ip, request.getHeader("User-Agent"));
        ResponseCookie session = ResponseCookie.from(SessionFilter.COOKIE, r.token()).httpOnly(true)
                .secure(props.secureCookie()).sameSite(sameSite("Strict")).path("/").maxAge(auth.sessionLifetime()).build();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, session.toString()).body(me(r.actor()));
    }

    public record PasswordInput(String password) {

        @Override
        public String toString() {
            return "PasswordInput[***]";
        }
    }

    /** Step-up for a session opened with the directory password: the same password, verified again by the directory. */
    @PostMapping("/auth/directory/reauth")
    public ResponseEntity<Void> directoryReauth(Actor actor, @RequestBody(required = false) PasswordInput in) {
        String subject = jdbc.sql("select subject from identity_link where person_id = :p and issuer = :i")
                .param("p", actor.personId()).param("i", directory.issuer()).query(String.class).optional()
                .orElseThrow(() -> new ApiException(ErrorCode.REAUTHENTICATION_FAILED, "حسابك غير مربوط بالدليل المؤسسي."));
        // the linked login (as the directory last stated it, else the person's User ID): a direct bind needs it, and the entry
        // it names must still carry the linked stable identifier (ADR-070)
        String login = jdbc.sql("""
                select coalesce(d.username, p.username) from person p
                left join person_directory_profile d on d.person_id = p.id and d.issuer = :i
                where p.id = :p""").param("p", actor.personId()).param("i", directory.issuer()).query(String.class).optional().orElse(null);
        throttle.check("id:" + subject, null);
        try {
            directory.reauthenticate(subject, login, in == null ? null : in.password());
        } catch (DirectoryAuthenticator.DirectoryException e) {
            if (e.failure() == DirectoryAuthenticator.Failure.INVALID_CREDENTIALS) {
                throttle.failed("id:" + subject, null);
                throw new ApiException(ErrorCode.REAUTHENTICATION_FAILED, "كلمة المرور غير صحيحة؛ لم يُسجل أي قرار.");
            }
            throw directoryError(e);
        }
        throttle.succeeded("id:" + subject);
        auth.markReauthenticated(actor.sessionId(), actor.personId(), clock.instant(), null);
        return ResponseEntity.noContent().build();
    }

    private static ApiException directoryError(DirectoryAuthenticator.DirectoryException e) {
        return switch (e.failure()) {
            case INVALID_CREDENTIALS -> new ApiException(ErrorCode.IDENTITY_SIGN_IN_FAILED, "اسم المستخدم أو كلمة المرور غير صحيحة.");
            case AMBIGUOUS -> new ApiException(ErrorCode.IDENTITY_NOT_LINKED,
                    "اسم المستخدم يطابق أكثر من حساب في الدليل؛ أُحيل الأمر إلى مسؤول الصلاحيات.", Map.of("reason", "AMBIGUOUS"));
            case TLS -> new ApiException(ErrorCode.DIRECTORY_TLS_FAILED,
                    "تعذر تأمين الاتصال بالدليل المؤسسي؛ لم تُرسل بيانات الدخول. أبلغ مدير النظام: يعرف السبب ويصلحه من «إدارة النظام» ← «الهوية والدخول» ← «فحص الاتصال المؤمَّن».");
            case NOT_CONFIGURED -> new ApiException(ErrorCode.IDENTITY_PROVIDER_NOT_CONFIGURED, "الدخول اليدوي غير مهيأ في هذه البيئة.");
            case UNAVAILABLE -> new ApiException(ErrorCode.DIRECTORY_UNAVAILABLE, "الدليل المؤسسي غير متاح الآن؛ حاول لاحقاً.");
        };
    }

    @GetMapping("/auth/oidc/start")
    public ResponseEntity<Void> start(@RequestParam(name = "return", required = false) String returnTo) {
        try {
            OidcClient.Started s = oidc.start("LOGIN", returnTo, null);
            return redirect(s.redirectUrl(), browserCookie(s.browserBinding(), 600));
        } catch (ApiException e) {
            return redirect(errorTarget(e), null);
        }
    }

    public record ReauthInput(String returnTo) {
    }

    /**
     * Step-up before a sensitive action: the provider asks for the credentials again (prompt=login, max_age=0). The provider is
     * the session's own (ADR-071): a platform session steps up at the local platform provider, never at the enterprise one.
     */
    @PostMapping("/auth/reauth")
    public ResponseEntity<Map<String, Object>> reauth(Actor actor, @RequestBody(required = false) ReauthInput in) {
        OidcClient.Started s = oidc.start("REAUTH", in == null ? "/" : in.returnTo(), actor.sessionId(),
                oidc.providerOf(auth.issuer(actor.sessionId()).orElse(null)));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, browserCookie(s.browserBinding(), 600).toString())
                .body(Map.of("redirect", s.redirectUrl()));
    }

    @GetMapping("/auth/oidc/callback")
    public ResponseEntity<Void> callback(@RequestParam(required = false) String code, @RequestParam(required = false) String state,
                                         @RequestParam(required = false) String error,
                                         @CookieValue(name = OIDC_COOKIE, required = false) String browser,
                                         HttpServletRequest request) {
        ResponseCookie clear = browserCookie("", 0);
        if (error != null) {
            return redirect("/#auth-error=PROVIDER_" + safeCode(error), clear);
        }
        try {
            OidcClient.Identity id = oidc.complete(code, state, browser);
            UUID person = identities.resolve(id);
            if ("REAUTH".equals(id.purpose())) {
                auth.markReauthenticated(id.sessionId(), person, id.authTime(), id.idToken());
                return redirect(id.returnTo() + (id.returnTo().contains("#") ? "" : "#reauthenticated"), clear);
            }
            AuthService.LoginResult r = auth.issueSession(person, id.issuer(), id.idToken(), id.authTime(),
                    request.getRemoteAddr(), request.getHeader("User-Agent"));
            ResponseCookie session = ResponseCookie.from(SessionFilter.COOKIE, r.token()).httpOnly(true)
                    .secure(props.secureCookie()).sameSite(sameSite("Strict")).path("/").maxAge(auth.sessionLifetime()).build();
            return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, id.returnTo())
                    .header(HttpHeaders.SET_COOKIE, session.toString()).header(HttpHeaders.SET_COOKIE, clear.toString()).build();
        } catch (ApiException e) {
            return redirect(errorTarget(e), clear);
        }
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Map<String, Object>> logout(Actor actor) {
        AuthService.Ended ended = auth.logout(actor);
        ResponseCookie cookie = ResponseCookie.from(SessionFilter.COOKIE, "").httpOnly(true).secure(props.secureCookie())
                .sameSite(sameSite("Strict")).path("/").maxAge(0).build();
        // ADR-109 (owner, 27 Nov 2026): the browser always returns to the TMRKZ sign-in page, never to the provider. A provider
        // session is ended by this server at its own provider (ADR-071: no provider ends another's); a directory session has
        // none. When the provider could not end it, the sign-in page says so.
        boolean providerSession = ended.idToken() != null && ended.issuer() != null && !directory.issuer().equals(ended.issuer());
        String redirect = providerSession && !oidc.endProviderSession(ended.issuer(), ended.idToken()) ? SIGNED_OUT_PROVIDER_KEPT : SIGNED_OUT;
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(Map.of("redirect", redirect));
    }

    static final String SIGNED_OUT = "/?signed-out=1";
    /** Signed out of TMRKZ, but the provider did not confirm the end of its own session. */
    static final String SIGNED_OUT_PROVIDER_KEPT = "/?signed-out=1&provider-session=1";

    // ---- identities waiting for an access manager ---------------------------------------------------------------

    @GetMapping("/identity-issues")
    public List<Map<String, Object>> identityIssues(Actor actor) {
        return identities.issues(access.context(actor));
    }

    @PostMapping("/identity-issues/{id}/resolve")
    public ResponseEntity<Void> resolveIdentityIssue(Actor actor, @PathVariable UUID id, @RequestBody IdentityService.ResolveInput in) {
        identities.resolveIssue(access.context(actor), id, in);
        return ResponseEntity.noContent().build();
    }

    // ---- current person -------------------------------------------------------------------------------------------

    // «تحديث بياناتي من الموارد البشرية» (POST /me/hr-refresh, ADR-094) was removed (owner, 29 Nov 2026; ADR-114): HR is used
    // only to look people up and add them; nobody updates their own record from it — every record is kept in TMRKZ.

    @GetMapping("/me")
    public Map<String, Object> me(Actor actor) {
        AccessContext ctx = access.context(actor);
        Map<String, Object> me = new LinkedHashMap<>();
        Map<String, Object> person = jdbc.sql("select employee_no, source, hr_match_pending, hr_fetched_at from person where id = :id").param("id", actor.personId())
                .query().singleRow();
        me.put("id", actor.personId().toString());
        // ADR-094: PENDING — admitted from the directory before HR confirmed them; MATCHED — an HR person; NONE — a local or platform account
        me.put("hrMatch", Boolean.TRUE.equals(person.get("hr_match_pending")) ? "PENDING" : "HR".equals(person.get("source")) ? "MATCHED" : "NONE");
        me.put("username", actor.username());
        me.put("displayName", actor.displayName());
        me.put("employeeNo", person.get("employee_no"));
        me.put("who", employment.who(actor.personId()));
        // ADR-094: when HR last answered for this person, and whether that answer is older than the refresh period
        Instant fetched = person.get("hr_fetched_at") == null ? null : ae.mover.common.Db.toInstant(person.get("hr_fetched_at"));
        me.put("hrFetchedAt", fetched == null ? null : fetched.toString());
        me.put("hrStale", "HR".equals(person.get("source")) && hrPeople.stale(fetched));
        me.put("initials", initials(actor.displayName()));
        Map<String, Integer> roleOrder = new java.util.HashMap<>();
        jdbc.sql("select code, sort_order from role_def").query((rs, n) -> roleOrder.put(rs.getString("code"), rs.getInt("sort_order"))).list();
        // the developer account is named for what it is, though it also holds «مدير النظام» (so `admin` and `developer` read apart)
        roleOrder.put("DEVELOPER", Integer.MIN_VALUE);
        Grant primary = ctx.primaryGrant(roleOrder).orElse(null);
        me.put("primaryRole", primary == null ? null : Map.of("code", primary.roleCode(), "name", primary.roleName()));
        me.put("primaryOrg", primary == null ? null : Ref.of(primary.orgId(), primary.orgName()));
        me.put("permissions", ctx.permissions());
        me.put("summaryOnly", ctx.summaryOnly());
        me.put("grants", grants(ctx));
        me.put("signInMethod", directory.issuer().equals(auth.issuer(actor.sessionId()).orElse(null)) ? "DIRECTORY" : "PROVIDER");
        me.put("serverTime", clock.instant().toString());
        me.put("timezone", policies.settings().timezone());
        // «لوحة الدعم» (ADR-053): the person's support seat, if any; the server checks it on every console call
        me.put("supportSeat", jdbc.sql("select role from support_seat where person_id = :p and ended_at is null")
                .param("p", actor.personId()).query(String.class).optional().orElse(null));
        // «صلاحيات تهيئة المواقع» (ADR-089): may the person open «تحديد مواقع التمركز المبدئية»; each save is checked again
        me.put("siteSetup", siteSetup != null && siteSetup.anywhere(ctx));
        // «البدء من جديد» (ADR-126): may the person delete units and requests for good; each call is checked again
        me.put("startFresh", ae.mover.system.StartFreshService.allowed(ctx));
        return me;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ae.mover.stationing.SiteSetupAccess siteSetup;

    @GetMapping("/me/capabilities")
    public Map<String, Object> capabilities(Actor actor) {
        AccessContext ctx = access.context(actor);
        return Map.of("permissions", ctx.permissions(), "grants", grants(ctx));
    }

    private static List<Map<String, Object>> grants(AccessContext ctx) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Grant g : ctx.grants()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("roleCode", g.roleCode());
            m.put("roleName", g.roleName());
            m.put("permissions", g.permissions());
            m.put("scope", g.scope());
            m.put("all", g.isAll());
            m.put("summaryOnly", g.summaryOnly());
            m.put("organization", Ref.of(g.orgId(), g.orgName()));
            m.put("site", Ref.of(g.siteId(), g.siteName()));
            m.put("validTo", g.validTo() == null ? null : g.validTo().toString());
            m.put("viaDelegation", g.delegationId() == null ? null : Map.of("id", g.delegationId().toString(),
                    "delegatorName", g.delegatorName(), "validTo", String.valueOf(g.validTo())));
            out.add(m);
        }
        return out;
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /**
     * SameSite of the sign-in cookies (ADR-108): the given value, or None while the embedding allowlist names another site
     * and the cookies are Secure (https). Inside another site's frame the browser keeps and sends only SameSite=None cookies,
     * so Strict/Lax left a framed TMRKZ signed out: the sign-in page came back and every page stayed empty. Writes stay
     * protected by the X-Requested-With header (SessionFilter), which another site cannot send.
     */
    private String sameSite(String normal) {
        return props.secureCookie() && !ae.mover.system.SystemController.embeddingOrigins(jdbc).isEmpty() ? "None" : normal;
    }

    private ResponseCookie browserCookie(String value, long maxAge) {
        // Lax: the provider sends the browser back with a top-level navigation that may cross sites.
        return ResponseCookie.from(OIDC_COOKIE, value).httpOnly(true).secure(props.secureCookie()).sameSite(sameSite("Lax"))
                .path(OIDC_PATH).maxAge(maxAge).build();
    }

    private static ResponseEntity<Void> redirect(String location, ResponseCookie cookie) {
        ResponseEntity.BodyBuilder b = ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, location);
        if (cookie != null) {
            b.header(HttpHeaders.SET_COOKIE, cookie.toString());
        }
        return b.build();
    }

    private static String errorTarget(ApiException e) {
        Object reason = e.details() == null ? null : e.details().get("reason");
        return "/#auth-error=" + e.code().name() + (reason == null ? "" : "&reason=" + URLEncoder.encode(String.valueOf(reason), StandardCharsets.UTF_8));
    }

    private static String safeCode(String error) {
        return error.replaceAll("[^A-Za-z_]", "").toUpperCase(java.util.Locale.ROOT);
    }

    static String initials(String name) {
        if (name == null || name.isBlank()) {
            return "؟";
        }
        String[] parts = name.trim().split("\\s+");
        return parts.length == 1 ? parts[0].substring(0, 1) : parts[0].substring(0, 1) + " " + parts[1].substring(0, 1);
    }
}
