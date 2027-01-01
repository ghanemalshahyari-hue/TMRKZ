package ae.mover.authz;

import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessRights;
import ae.mover.access.AccessRights.Right;
import ae.mover.access.DirectoryScope;
import ae.mover.access.GrantTarget;
import ae.mover.access.Permission;
import ae.mover.access.RawGrant;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.hr.HrPeopleService;
import ae.mover.security.DirectoryAuthenticator;
import ae.mover.security.OidcProperties;

/**
 * «إضافة مستخدم» in one step (owner, 16 Dec 2026; ADR-133): who, what they do, and where — the same for an ordinary user, for a
 * person who adds others («مدير صلاحيات الوحدة») and for a system administrator. It adds nothing to what anyone may do: the
 * person is found or made by {@link UnitMemberService}, a unit's role is given by {@link GrantAdminService#create} and an
 * administrator by the rule of «مديرو النظام» ({@link AdministratorService#give}: a global manager who configures, with a
 * reason), all in one transaction — a role that is refused leaves no half-added user behind.
 */
@Service
public class NewUserService {

    private static final Logger log = LoggerFactory.getLogger(NewUserService.class);

    /** What the holder of each role does, in the words of the screen. The rights themselves are the published policy's. */
    private static final Map<String, String> DOES = Map.ofEntries(
            Map.entry("STATIONING_REQUESTER", "يقدّم طلبات التمركز ومناطق الانتشار لوحدته ويتابعها."),
            Map.entry("UNIT_ACCESS_MANAGER", "يضيف المستخدمين إلى وحدته وما دونها ويمنحهم الصلاحيات ويراجع طلباتهم."),
            Map.entry("SYSTEM_ADMIN", "يضبط إعدادات النظام ويدير المستخدمين والصلاحيات في كل الوحدات."),
            Map.entry("DEVELOPER", "كل الصلاحيات في كل الوحدات؛ لفريق التطوير فقط."),
            Map.entry("CHAIN_APPROVER", "يعتمد الطلبات أو يعيدها عند مستوى وحدته في السلسلة."),
            Map.entry("UNIT_OPERATIONS_APPROVER", "يعتمد الطلبات في مرحلة عمليات الوحدة."),
            Map.entry("FINAL_APPROVER", "يتخذ القرار النهائي في طلبات التمركز."),
            Map.entry("FYI_RECEIVER", "يطّلع على ما يُرسل إلى وحدته للعلم."),
            Map.entry("POSTURE_VIEWER", "يشاهد خريطة المواقع ومن يتمركز فيها، دون تعديل."),
            Map.entry("ACCESS_FINAL_APPROVER", "يعتمد طلبات الصلاحية اعتماداً نهائياً."),
            Map.entry("SITE_SETUP_ADMIN", "يسجّل المواقع وحدودها ويصحّح بيانات التمركز."),
            Map.entry("AUDITOR", "يقرأ سجل التدقيق."));

    /** The choices shown first; the others come under «صلاحية أخرى». */
    private static final List<String> FIRST = List.of("STATIONING_REQUESTER", "UNIT_ACCESS_MANAGER", "SYSTEM_ADMIN");

    /** What «مدير صلاحيات الوحدة» needs to do the job its name says: find people, add them, give their roles, review their requests. */
    static final Set<Right> MANAGER_RIGHTS = EnumSet.of(Right.LOOKUP, Right.REVIEW, Right.GRANT, Right.ANNEXED, Right.DUTY, Right.ROUTING);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final UnitMemberService members;
    private final AdministratorService administrators;
    private final GrantAdminService grants;
    private final AccessWorkspaceService workspace;
    private final AccessRights rights;
    private final DirectoryScope directory;
    private final DirectoryAuthenticator ldap;
    private final HrPeopleService hrPeople;
    private final OidcProperties oidc;
    /** Who a person is and where they serve, from the one source in force (ADR-152): the same words on every screen. */
    @org.springframework.beans.factory.annotation.Autowired
    private ae.mover.security.EmploymentContextResolver employment;

    public NewUserService(JdbcClient jdbc, Clock clock, UnitMemberService members, AdministratorService administrators, GrantAdminService grants,
                          AccessWorkspaceService workspace, AccessRights rights, DirectoryScope directory, DirectoryAuthenticator ldap,
                          HrPeopleService hrPeople, OidcProperties oidc) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.members = members;
        this.administrators = administrators;
        this.grants = grants;
        this.workspace = workspace;
        this.rights = rights;
        this.directory = directory;
        this.ldap = ldap;
        this.hrPeople = hrPeople;
        this.oidc = oidc;
    }

    // ---- what may be chosen --------------------------------------------------------------------------------------

    /**
     * The roles to choose from, each with what it does and, when this manager may not give it (at {@code org}), why not. The
     * answer comes from the same checks that run on saving, so the screen never offers what would be refused.
     */
    public Map<String, Object> options(AccessContext ctx, UUID org) {
        ctx.require(Permission.MANAGE_ACCESS);
        if (org != null && !ctx.canFor(Permission.MANAGE_ACCESS, org)) {
            throw ApiException.notFound();
        }
        List<Map<String, Object>> roles = new ArrayList<>();
        for (AccessWorkspaceService.Role r : workspace.roles()) {
            if (r.permissions().isEmpty() || r.code().startsWith(AccessAdminService.AVAILABILITY_PREFIX)) {
                continue; // an emptied role gives nothing (ADR-078); departments are chosen in the unit's matrix
            }
            boolean admin = AdministratorService.administratorRole(r.code());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", r.code());
            m.put("name", r.name());
            m.put("does", DOES.get(r.code()));
            m.put("first", FIRST.contains(r.code()));
            m.put("needsUnit", !admin && !wholeSystem(r));
            m.put("needsReason", admin);
            m.put("lock", lock(ctx, org, r));
            roles.add(m);
        }
        roles.sort(java.util.Comparator.comparingInt(m -> FIRST.contains(m.get("code")) ? FIRST.indexOf(m.get("code")) : FIRST.size()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("global", ctx.canEverywhere(Permission.MANAGE_ACCESS));
        out.put("canAdd", rights.can(ctx, Right.ANNEXED, org));
        out.put("canSearch", rights.can(ctx, Right.LOOKUP, org));
        out.put("roles", roles);
        return out;
    }

    /** A role only ever held over the whole system («مدقق السجلات», «تهيئة المواقع والتمركز»): no unit is asked for it. */
    static boolean wholeSystem(AccessWorkspaceService.Role r) {
        return !r.system() && !r.column();
    }

    private String lock(AccessContext ctx, UUID org, AccessWorkspaceService.Role r) {
        if (AdministratorService.administratorRole(r.code())) {
            return administrators.mayNotGive(ctx, r.code());
        }
        boolean global = ctx.canEverywhere(Permission.MANAGE_ACCESS);
        if (global) {
            return null;
        }
        if (wholeSystem(r) || r.system() || GrantAdminService.FINAL_ROLES.contains(r.code())) {
            return "يمنحها مدير صلاحيات عام فقط";
        }
        UUID at = org != null ? org : directory.reach(ctx).orgs().stream().filter(o -> ctx.canFor(Permission.MANAGE_ACCESS, o)).findFirst().orElse(null);
        if (at == null) {
            return "لا وحدة ضمن نطاقك";
        }
        try {
            grants.authority(ctx, new RawGrant(null, null, null, null, null, r.code(), r.name(), r.permissions(), r.scope(), false, at, null, null,
                    null, "CUSTOM", true, false, clock.instant(), null, List.of(new GrantTarget(GrantTarget.ORGANIZATION, at, false))), startingRights(r));
            return null;
        } catch (ApiException e) {
            return r.permissions().contains(Permission.MANAGE_ACCESS) ? "يحتاج حق «" + Right.DELEGATE.label + "»" : "خارج ما تملك منحه";
        }
    }

    static Set<Right> startingRights(AccessWorkspaceService.Role r) {
        return r.permissions().contains(Permission.MANAGE_ACCESS) ? MANAGER_RIGHTS : null;
    }

    // ---- who ------------------------------------------------------------------------------------------------------

    /**
     * One search for everyone: people already in TMRKZ by name, number or User ID, inside the manager's reach. With {@code deep} —
     * asked for, or nobody found — also the one HR employee with that number or User ID (read-only, ADR-065), and whether the text
     * can be added as a User ID. A global administrator also sees what the directory says about that User ID when it has a
     * read-only service account; a scoped manager is never told who exists outside their reach.
     */
    public Map<String, Object> search(AccessContext ctx, String q, boolean deep) {
        rights.require(ctx, Right.LOOKUP, null);
        String key = q == null ? "" : q.trim();
        if (key.length() < 2 || key.length() > 120) {
            throw ApiException.validation("اكتب حرفين على الأقل من الاسم، أو الرقم العسكري، أو رقم المستخدم.");
        }
        String login = UnitMemberService.normalLogin(key);
        DirectoryScope.Reach reach = directory.reach(ctx);
        String inReach = reach.global() ? "" : " and " + "%s = any(string_to_array(:dir_orgs, ',')::uuid[])";
        List<Map<String, Object>> rows = jdbc.sql("""
                select x.id, x.display_name, x.employee_no, x.username, x.source, x.access_disabled,
                       exists (select 1 from identity_link il where il.person_id = x.id) as signed,
                       (select o.name from affiliation a join organization o on o.id = a.organization_id
                         where a.person_id = x.id and a.valid_to is null""" + inReach.formatted("a.organization_id") + """
                         order by a.valid_from desc limit 1) as posted,
                       (select string_agg(distinct o.name, '، ') from """ + AccessWorkspaceService.USERS + """
                         u join organization o on o.id = u.organization_id where u.person_id = x.id""" + inReach.formatted("u.organization_id") + """
                       ) as units,
                       (select string_agg(distinct r.name, '، ') from membership m join role_def r on r.code = m.role_code
                         where m.person_id = x.id and m.valid_from <= now() and (m.valid_to is null or m.valid_to > now())"""
                + inReach.formatted("m.organization_id") + """
                       ) as roles,
                       lower(x.employee_no) = :k or lower(coalesce(x.username, '')) = :k or lower(coalesce(x.username, '')) = :l as exact
                from person x
                where x.status = 'ACTIVE' and not coalesce(x.bootstrap, false) and not (x.source = 'LOCAL' and x.employee_no like 'PLATFORM-%')
                  and (x.display_name ilike :q or x.employee_no ilike :q or coalesce(x.username, '') ilike :q)"""
                + (reach.global() ? "" : " and " + DirectoryScope.MEMBER) + " order by exact desc, x.display_name limit 8")
                .param("k", key.toLowerCase(Locale.ROOT)).param("l", login == null ? key.toLowerCase(Locale.ROOT) : login)
                .param("q", "%" + key + "%").param("dir_orgs", Db.ids(reach.orgs())).query().listOfRows();
        List<Map<String, Object>> people = new ArrayList<>();
        boolean exact = false;
        for (Map<String, Object> row : rows) {
            UUID id = (UUID) row.get("id");
            exact |= Boolean.TRUE.equals(row.get("exact"));
            String no = (String) row.get("employee_no");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("personId", id.toString());
            m.put("displayName", row.get("display_name"));
            m.put("employeeNo", no != null && (no.startsWith(UnitMemberService.LOCAL_USER_PREFIX)
                    || no.startsWith(ae.mover.security.EmploymentContextResolver.DIRECTORY_NUMBER_PREFIX)) ? null : no);
            m.put("userId", row.get("username"));
            ae.mover.security.EmploymentContextResolver.Context c = employment.of(id);
            boolean told = reach.global() || c.unitOrgId() != null && reach.orgs().contains(c.unitOrgId()); // a unit outside the reach is not named
            m.put("unitName", row.get("posted") != null ? row.get("posted") : told ? c.unitName() : null);
            m.put("rank", c.rank());
            m.put("position", c.position());
            m.put("userOf", row.get("units"));
            m.put("roles", row.get("roles"));
            m.put("signedIn", row.get("signed"));
            m.put("lock", grants.ownLocked(ctx, id) ? "هذا حسابك؛ يغيّر صلاحياتك مدير آخر"
                    : Boolean.TRUE.equals(row.get("access_disabled")) ? "حساب موقوف؛ يُعاد تفعيله من «بطاقة الحساب»" : null);
            people.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("people", people);
        out.put("hr", null);
        out.put("login", null);
        out.put("note", null);
        if (exact || login == null || !deep && !people.isEmpty()) {
            return out;
        }
        if (oidc.platformAccount(login)) {
            out.put("note", "هذا الاسم محجوز لحساب منصة دائم؛ لا يُضاف مستخدماً.");
            return out;
        }
        try {
            Map<String, Object> hr = members.live(ctx, key);
            if (hr != null) {
                out.put("hr", hr);
                return out;
            }
        } catch (ApiException e) {
            out.put("note", e.getMessage()); // HR configured and not answering: said, and the User ID can still be added
        }
        out.put("login", loginCard(ctx, login));
        return out;
    }

    /** The User ID as it would be added, with what the directory says about it when this installation may ask. */
    private Map<String, Object> loginCard(AccessContext ctx, String login) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", login);
        m.put("directory", "UNKNOWN");
        if (!mayAskDirectory(ctx)) {
            return m;
        }
        try {
            DirectoryAuthenticator.DirectoryUser u = ldap.lookup(login, null, null, null);
            m.put("directory", u == null ? "NOT_FOUND" : "FOUND");
            if (u != null) {
                m.put("displayName", u.displayName());
                m.put("employeeNo", u.employeeNumber());
                if (u.profile() != null) {
                    m.put("rank", u.profile().rank());
                    m.put("position", u.profile().position());
                    m.put("mainUnit", u.profile().mainUnitName());
                    m.put("unitName", u.profile().unitName());
                }
            }
        } catch (DirectoryAuthenticator.DirectoryException | RuntimeException e) {
            log.info("Directory not asked about a new user: {}", e.getClass().getSimpleName());
        }
        return m;
    }

    /** The directory's own read-only account answers; only for who administers the whole system (as «مديرو النظام», ADR-105). */
    private boolean mayAskDirectory(AccessContext ctx) {
        return ctx.has(Permission.CONFIGURE) && ctx.canEverywhere(Permission.MANAGE_ACCESS)
                && ldap.lookupMode() == DirectoryAuthenticator.LookupMode.SERVICE_ACCOUNT;
    }

    // ---- adding ---------------------------------------------------------------------------------------------------

    /**
     * Who: one of {@code personId} (from the search), {@code employeeNo} (an HR employee not in TMRKZ yet) or {@code userId}. What:
     * {@code roleCode}, or null for an account with no permission yet. Where: {@code organizationId} with the units below it unless
     * {@code includeDescendants} is false; a role over the whole system asks for no unit. {@code reason}: for an administrator.
     * {@code positionTitle}, {@code validFrom} and {@code validTo} are optional and belong to a role given in a unit (ADR-136: the
     * units page adds people with this form too, and its dated memberships keep their title and dates). {@code rights} and
     * {@code gives}: what an access manager is appointed with (ADR-167); without them, what the job needs.
     */
    public record Input(String personId, String employeeNo, String userId, String displayName, String roleCode, UUID organizationId,
                        Boolean includeDescendants, String reason, String positionTitle, String validFrom, String validTo,
                        List<String> rights, List<String> gives) {
    }

    @Transactional
    public Map<String, Object> add(AccessContext ctx, Input in) {
        ctx.require(Permission.MANAGE_ACCESS);
        if (in == null || blank(in.personId()) && blank(in.employeeNo()) && blank(in.userId())) {
            throw ApiException.validation("اختر الشخص، أو اكتب رقم المستخدم.");
        }
        AccessWorkspaceService.Role role = blank(in.roleCode()) ? null : workspace.roles().stream().filter(r -> r.code().equals(in.roleCode().trim()))
                .findFirst().orElseThrow(() -> ApiException.validation("الدور غير موجود في السياسة المنشورة."));
        boolean admin = role != null && AdministratorService.administratorRole(role.code());
        boolean whole = admin || role != null && wholeSystem(role);
        String reason = null;
        if (admin) {
            reason = administrators.requireMayGive(ctx, List.of(role.code()), in.reason());
            administrators.lock();
        } else if (whole && !ctx.canEverywhere(Permission.MANAGE_ACCESS)) {
            throw ApiException.forbidden("هذه الصلاحية على النظام كله؛ يمنحها مدير صلاحيات عام فقط.");
        }
        if ((role == null || whole) && !(blank(in.positionTitle()) && blank(in.validFrom()) && blank(in.validTo()))) {
            throw ApiException.validation("المسمى والمدة يخصّان صلاحية في وحدة.");
        }
        if (in.positionTitle() != null && in.positionTitle().length() > 200) {
            throw ApiException.validation("المسمى أطول من 200 حرف.");
        }
        UUID org = in.organizationId();
        if (org == null && !whole) {
            throw ApiException.validation("اختر الوحدة.");
        }
        Verified login = blank(in.personId()) && blank(in.employeeNo()) ? verify(ctx, in.userId(), admin) : null;
        String name = !blank(in.displayName()) ? in.displayName() : login == null ? null : login.displayName();
        UnitMemberService.AddInput who = new UnitMemberService.AddInput(org, in.personId(), in.userId(), name, in.employeeNo());
        Map<String, Object> added = org == null ? members.account(ctx, who) : members.add(ctx, who);
        UUID person = UUID.fromString((String) added.get("personId"));
        Map<String, Object> now = jdbc.sql("select display_name, username, employee_no, access_disabled from person where id = :p").param("p", person).query().singleRow();
        if (role != null) {
            if (Boolean.TRUE.equals(now.get("access_disabled"))) {
                throw ApiException.validation("حساب هذا الشخص موقوف؛ أعد تفعيله من «بطاقة الحساب» أولاً.");
            }
            if (admin) {
                Map<String, Object> how = new LinkedHashMap<>();
                how.put("method", "ADD_USER");
                how.put("verifiedBy", login == null ? blank(in.employeeNo()) ? "TMRKZ_RECORD" : "ORACLE_HR" : login.by());
                how.put("key", login == null ? now.get("employee_no") : now.get("username"));
                administrators.give(ctx, person, (String) now.get("display_name"), List.of(role.code()), how, reason);
            } else {
                grant(ctx, person, role, whole ? administrators.anchor() : org, whole, !Boolean.FALSE.equals(in.includeDescendants()), in);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>(added);
        out.put("displayName", now.get("display_name"));
        // what the unit's matrix finds the row by
        out.put("key", String.valueOf(now.get("employee_no")).startsWith(UnitMemberService.LOCAL_USER_PREFIX) ? now.get("username") : now.get("employee_no"));
        out.put("roleCode", role == null ? null : role.code());
        out.put("roleName", role == null ? null : role.name());
        out.put("organizationId", org == null ? null : org.toString());
        return out;
    }

    private void grant(AccessContext ctx, UUID person, AccessWorkspaceService.Role role, UUID org, boolean whole, boolean below, Input in) {
        boolean held = jdbc.sql("""
                select count(*) from membership where person_id = :p and role_code = :r and (:any or organization_id = :o)
                  and valid_from <= now() and (valid_to is null or valid_to > now())""")
                .param("p", person).param("r", role.code()).param("any", whole).param("o", org).query(Integer.class).single() > 0;
        if (held) {
            throw ApiException.validation("هذا الشخص يملك صلاحية «" + role.name() + "»" + (whole ? "" : " في هذه الوحدة") + " بالفعل؛ عدّلها من «إدارة الصلاحيات».");
        }
        Set<Right> starts = startingRights(role);
        grants.create(ctx, new GrantAdminService.GrantInput(person.toString(), org.toString(), role.code(), blank(in.positionTitle()) ? null : in.positionTitle().trim(),
                null, in.validFrom(), in.validTo(),
                whole ? null : new GrantAdminService.ScopeInput("CUSTOM", false, "AND",
                        List.of(new GrantAdminService.TargetInput(GrantTarget.ORGANIZATION, org.toString(), below, null))),
                starts == null ? null : in.rights() != null ? in.rights() : starts.stream().map(Enum::name).toList(),
                starts == null ? null : in.gives()));
    }

    private record Verified(String displayName, String by) {
    }

    /**
     * What stands behind a User ID. With a directory service account an administrator's User ID must be in the directory, and any
     * new user takes the name written there. Without one nobody can be asked: the account then works only for who signs in to the
     * directory under exactly this User ID, and the audit entry says so ({@code FIRST_SIGN_IN}).
     */
    private Verified verify(AccessContext ctx, String userId, boolean admin) {
        String login = UnitMemberService.normalLogin(userId);
        if (login == null || !mayAskDirectory(ctx)) {
            return new Verified(null, "FIRST_SIGN_IN"); // an invalid User ID is refused by UnitMemberService with its message
        }
        boolean known = jdbc.sql("select count(*) from person p where lower(p.username) = :l and exists (select 1 from identity_link il where il.person_id = p.id)")
                .param("l", login).query(Integer.class).single() > 0;
        if (known) {
            return new Verified(null, "DIRECTORY_SIGN_IN");
        }
        DirectoryAuthenticator.DirectoryUser u;
        try {
            u = ldap.lookup(login, null, null, null);
        } catch (DirectoryAuthenticator.DirectoryException | RuntimeException e) {
            if (admin) {
                throw new ApiException(ErrorCode.DIRECTORY_UNAVAILABLE, "تعذر التحقق من رقم المستخدم في الدليل المؤسسي الآن؛ لم يُمنح شيء. أعد المحاولة بعد قليل.");
            }
            return new Verified(null, "FIRST_SIGN_IN");
        }
        if (u == null && admin) {
            throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "لم يجد الدليل المؤسسي حساباً برقم المستخدم «" + login + "»؛ تحقق منه قبل منح صلاحية مدير النظام.");
        }
        return u == null ? new Verified(null, "FIRST_SIGN_IN") : new Verified(u.displayName(), "DIRECTORY_SERVICE_LOOKUP");
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
