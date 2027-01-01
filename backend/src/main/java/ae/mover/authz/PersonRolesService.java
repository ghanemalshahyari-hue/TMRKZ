package ae.mover.authz;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessRights;
import ae.mover.access.GrantSource;
import ae.mover.access.GrantTarget;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Times;
import ae.mover.security.IdentityService;

/**
 * «تعديل الصلاحيات» (owner, 17 Dec 2026; ADR-136): what one person holds now, and changing one of their permissions — another role,
 * another unit, another end, or taking it back — from the units page and from «مديرو النظام». One step: the old grant ends and the new
 * one starts in the same transaction, by the rules that give and end grants everywhere ({@link GrantAdminService},
 * {@link AdministratorService}); a general administrator does not change their own, the lasting grants of a platform account stay, and the last effective
 * system administrator is kept.
 */
@Service
public class PersonRolesService {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final GrantAdminService grants;
    private final GrantSource source;
    private final AdministratorService administrators;
    private final AccessWorkspaceService workspace;
    private final AuditService audit;

    public PersonRolesService(JdbcClient jdbc, Clock clock, GrantAdminService grants, GrantSource source, AdministratorService administrators,
                              AccessWorkspaceService workspace, AuditService audit) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.grants = grants;
        this.source = source;
        this.administrators = administrators;
        this.workspace = workspace;
        this.audit = audit;
    }

    // ---- what they hold ---------------------------------------------------------------------------------------------

    /** The person's current and coming grants: every one for a global manager, those of {@code org} for a scoped one. */
    public Map<String, Object> view(AccessContext ctx, UUID person, UUID org) {
        ctx.require(Permission.MANAGE_ACCESS);
        boolean global = ctx.canEverywhere(Permission.MANAGE_ACCESS);
        List<GrantAdminService.GrantView> held = grants.list(ctx, global ? null : org, person, false);
        Map<String, Object> p = jdbc.sql("select display_name, employee_no, username from person where id = :p").param("p", person).query().listOfRows()
                .stream().findFirst().orElseThrow(ApiException::notFound);
        if (!global && held.isEmpty()) {
            throw ApiException.notFound();
        }
        String number = (String) p.get("employee_no");
        List<Map<String, Object>> out = new ArrayList<>();
        for (GrantAdminService.GrantView g : held) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", g.id());
            m.put("roleCode", g.role().get("code"));
            m.put("roleName", g.role().get("name"));
            m.put("organization", g.organization());
            m.put("scopeText", g.scopeText());
            m.put("wholeSystem", wholeSystem(g.role().get("code")));
            m.put("positionTitle", g.positionTitle());
            m.put("validFrom", g.validFrom());
            m.put("validTo", g.validTo());
            m.put("active", g.active());
            m.put("lock", lock(ctx, person, number, g.role().get("code"), g.delegated()));
            out.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("personId", person.toString());
        m.put("displayName", p.get("display_name"));
        m.put("employeeNo", number.startsWith(UnitMemberService.LOCAL_USER_PREFIX) ? null : number);
        m.put("userId", p.get("username"));
        // a unit's access manager changes his own permissions as his colleagues' (ADR-171); a general administrator does not
        m.put("self", grants.ownLocked(ctx, person));
        m.put("platform", number.startsWith(IdentityService.PLATFORM_PREFIX));
        m.put("grants", out);
        return m;
    }

    private AccessWorkspaceService.Role role(String code) {
        return workspace.roles().stream().filter(r -> r.code().equals(code)).findFirst().orElse(null);
    }

    private boolean wholeSystem(String code) {
        AccessWorkspaceService.Role r = role(code);
        return AdministratorService.administratorRole(code) || r != null && NewUserService.wholeSystem(r);
    }

    /** Why this grant may not be changed or taken back here, or null when it may. The same answer is given on saving. */
    private String lock(AccessContext ctx, UUID person, String number, String code, boolean tied) {
        if (grants.keys().same(ctx.personId(), person)) {
            String no = grants.selfRefusal(ctx, person, code);
            if (no != null) {
                return GrantAdminService.OWN_BY_ANOTHER.equals(no) ? "هذا حسابك؛ يغيّر صلاحياتك مدير آخر." : no;
            }
        }
        if (number.startsWith(IdentityService.PLATFORM_PREFIX)
                && IdentityService.lastingRoles(number.substring(IdentityService.PLATFORM_PREFIX.length()).toLowerCase(Locale.ROOT)).contains(code)) {
            return "صلاحية ثابتة لحساب المنصة: تعود إليه عند كل دخول، فلا تُغيَّر هنا.";
        }
        if (tied && "ACCESS_FINAL_APPROVER".equals(code)) {
            return "مرتبطة بصلاحية «مدير صلاحيات الوحدة» لهذا الشخص؛ عدّل تلك.";
        }
        if (AdministratorService.administratorRole(code)) {
            if (!ctx.has(Permission.CONFIGURE) || !ctx.canEverywhere(Permission.MANAGE_ACCESS)) {
                return "يغيّرها مدير نظام فقط.";
            }
            if (AdministratorService.ROLE.equals(code) && !administrators.another(person)) {
                return "آخر مدير نظام فعّال: أضف مديراً آخر أولاً.";
            }
        }
        return null;
    }

    // ---- changing one -----------------------------------------------------------------------------------------------

    /**
     * What the grant becomes: {@code roleCode} in {@code organizationId} with the units below it unless {@code includeDescendants} is
     * false — or, with no unit named, over the same units as now — until {@code validTo} (null: no end). {@code remove}: taken back.
     */
    public record ChangeInput(Boolean remove, String roleCode, UUID organizationId, Boolean includeDescendants, String positionTitle,
                              String validTo, String reason) {
    }

    @Transactional
    public Map<String, Object> change(AccessContext ctx, UUID id, ChangeInput in) {
        ctx.require(Permission.MANAGE_ACCESS);
        String reason = in == null || in.reason() == null ? "" : in.reason().trim();
        if (reason.length() < 3) {
            throw ApiException.validation("اكتب سبب التعديل.");
        }
        Map<String, Object> was = jdbc.sql("""
                select m.person_id, m.organization_id, m.role_code, m.position_title, m.site_scope_id, m.scope_mode, m.scope_combine, m.scope_all,
                       m.valid_from, m.valid_to, array_to_string(m.access_rights, ',') as rights, m.sponsor_id, p.display_name, p.employee_no
                  from membership m join person p on p.id = m.person_id where m.id = :id for update of m""")
                .param("id", id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        UUID person = (UUID) was.get("person_id");
        UUID wasOrg = (UUID) was.get("organization_id");
        String wasCode = (String) was.get("role_code");
        Instant now = clock.instant();
        Instant wasTo = Db.toInstant(was.get("valid_to"));
        if (!ctx.canFor(Permission.MANAGE_ACCESS, wasOrg)) {
            throw ApiException.notFound();
        }
        if (wasTo != null && !wasTo.isAfter(now)) {
            throw ApiException.validation("انتهت هذه الصلاحية؛ أعد فتح النافذة.");
        }
        boolean wasAdmin = AdministratorService.administratorRole(wasCode);
        if (wasAdmin) {
            administrators.lock();
        }
        String lock = lock(ctx, person, (String) was.get("employee_no"), wasCode, was.get("sponsor_id") != null);
        if (lock != null) {
            throw ApiException.forbidden(lock);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("personId", person.toString());
        out.put("displayName", was.get("display_name"));
        if (Boolean.TRUE.equals(in.remove())) {
            end(ctx, id, person, was, wasAdmin, reason);
            out.put("removed", true);
            return out;
        }

        AccessWorkspaceService.Role role = role(in.roleCode() == null ? wasCode : in.roleCode().trim());
        if (role == null) {
            throw ApiException.validation("الدور غير موجود في السياسة المنشورة.");
        }
        out.put("removed", false);
        out.put("roleCode", role.code());
        out.put("roleName", role.name());
        boolean admin = AdministratorService.administratorRole(role.code());
        if (admin) {
            if (role.code().equals(wasCode)) {
                throw ApiException.validation("لم يتغير شيء: هذه صلاحيته الآن.");
            }
            administrators.requireMayGive(ctx, List.of(role.code()), reason);
            administrators.lock();
            end(ctx, id, person, was, wasAdmin, reason);
            administrators.give(ctx, person, (String) was.get("display_name"), List.of(role.code()), Map.of("method", "CHANGE", "from", wasCode), reason);
            return out;
        }

        boolean whole = NewUserService.wholeSystem(role);
        if (whole && !ctx.canEverywhere(Permission.MANAGE_ACCESS)) {
            throw ApiException.forbidden("هذه الصلاحية على النظام كله؛ يمنحها مدير صلاحيات عام فقط.");
        }
        boolean samePlace = in.organizationId() == null;
        if (!whole && samePlace && wholeSystem(wasCode)) {
            throw ApiException.validation("اختر الوحدة.");
        }
        String title = in.positionTitle() == null || in.positionTitle().isBlank() ? null : in.positionTitle().trim();
        if (title != null && title.length() > 200) {
            throw ApiException.validation("المسمى أطول من 200 حرف.");
        }
        Instant to = in.validTo() == null || in.validTo().isBlank() ? null : Times.parse(in.validTo(), "validTo");
        if (role.code().equals(wasCode) && samePlace && Objects.equals(to, wasTo) && Objects.equals(title, was.get("position_title"))) {
            throw ApiException.validation("لم يتغير شيء: هذه صلاحيته الآن.");
        }
        UUID org = whole ? administrators.anchor() : samePlace ? wasOrg : in.organizationId();
        boolean twice = jdbc.sql("""
                select count(*) from membership where person_id = :p and role_code = :r and id <> :id and (:whole or organization_id = :o)
                  and valid_from <= now() and (valid_to is null or valid_to > now())""")
                .param("p", person).param("r", role.code()).param("id", id).param("whole", whole).param("o", org).query(Integer.class).single() > 0;
        if (twice) {
            throw ApiException.validation("هذا الشخص يملك صلاحية «" + role.name() + "»" + (whole ? "" : " في هذه الوحدة") + " بالفعل في سطر آخر.");
        }
        Instant wasFrom = Db.toInstant(was.get("valid_from"));
        boolean manages = role.permissions().contains(Permission.MANAGE_ACCESS);
        Set<AccessRights.Right> starts = NewUserService.startingRights(role);
        String kept = (String) was.get("rights");
        List<String> rights = !manages ? null : role.code().equals(wasCode) ? kept == null ? null : kept.isEmpty() ? List.of() : List.of(kept.split(","))
                : starts == null ? null : starts.stream().map(Enum::name).toList();
        GrantAdminService.GrantInput next = new GrantAdminService.GrantInput(person.toString(), org.toString(), role.code(), title,
                samePlace && !whole && was.get("site_scope_id") != null ? was.get("site_scope_id").toString() : null,
                wasFrom.isAfter(now) ? wasFrom.toString() : null, to == null ? null : to.toString(),
                whole ? null : samePlace ? scopeOf(id, was) : new GrantAdminService.ScopeInput("CUSTOM", false, "AND",
                        List.of(new GrantAdminService.TargetInput(GrantTarget.ORGANIZATION, org.toString(), !Boolean.FALSE.equals(in.includeDescendants()), null))),
                rights, role.code().equals(wasCode) ? grants.givesOf(id) : null);
        AccessWorkspaceService.Role before = role(wasCode);
        if (!wasAdmin && before != null && before.permissions().contains(Permission.MANAGE_ACCESS) == manages) {
            grants.replace(ctx, id, next, reason); // what was delegated from an access manager's grant follows the new one
        } else {
            end(ctx, id, person, was, wasAdmin, reason);
            grants.create(ctx, next);
        }
        return out;
    }

    private void end(AccessContext ctx, UUID id, UUID person, Map<String, Object> was, boolean admin, String reason) {
        grants.end(ctx, id, null, reason);
        if (admin) {
            audit.recordAs(ctx.actor(), "ADMIN_REVOKED", "PERSON", person.toString(), (String) was.get("display_name"),
                    Map.of("membershipIds", List.of(id.toString()), "role", was.get("role_code")), reason);
        }
    }

    /** The units the grant reaches now, carried over unchanged (chosen units, levels, sites and resources included). */
    private GrantAdminService.ScopeInput scopeOf(UUID id, Map<String, Object> was) {
        if (!"CUSTOM".equals(was.get("scope_mode"))) {
            return null;
        }
        List<GrantAdminService.TargetInput> targets = source.targets(List.of(id)).getOrDefault(id, List.of()).stream()
                .map(t -> new GrantAdminService.TargetInput(t.kind(), t.id().toString(), t.includeDescendants(), t.levels().isEmpty() ? null : t.levels())).toList();
        return new GrantAdminService.ScopeInput("CUSTOM", (Boolean) was.get("scope_all"), (String) was.get("scope_combine"), targets);
    }
}
