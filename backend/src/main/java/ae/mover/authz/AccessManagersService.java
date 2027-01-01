package ae.mover.authz;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessRights;
import ae.mover.access.AccessRights.Right;
import ae.mover.access.DirectoryScope;
import ae.mover.access.Grant;
import ae.mover.access.Permission;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.security.EmploymentContextResolver;
import ae.mover.stationing.OrgHierarchy;
import ae.mover.stationing.OrgUnit;

/**
 * «مسؤولو إدارة الوصول والصلاحيات» as the movement programme has them (owner, 31 Dec 2026; ADR-167): a table of who manages access
 * over the open unit, apart from the users' permissions, and the units and choices for appointing one. It only tells; appointing,
 * editing and removing go through {@link GrantAdminService}, which decides again.
 */
@Service
public class AccessManagersService {

    static final String ROLE = "UNIT_ACCESS_MANAGER";

    private final JdbcClient jdbc;
    private final GrantAdminService grants;
    private final AccessRights rightsOf;
    private final OrgHierarchy hierarchy;
    private final DirectoryScope directory;
    private final EmploymentContextResolver employment;

    public AccessManagersService(JdbcClient jdbc, GrantAdminService grants, AccessRights rightsOf, OrgHierarchy hierarchy, DirectoryScope directory,
                                 EmploymentContextResolver employment) {
        this.jdbc = jdbc;
        this.grants = grants;
        this.rightsOf = rightsOf;
        this.hierarchy = hierarchy;
        this.directory = directory;
        this.employment = employment;
    }

    private void requireUnit(AccessContext ctx, UUID org) {
        ctx.require(Permission.MANAGE_ACCESS);
        if (!ctx.canFor(Permission.MANAGE_ACCESS, org)) {
            throw ApiException.notFound();
        }
    }

    public Map<String, Object> of(AccessContext ctx, UUID org) {
        requireUnit(ctx, org);
        boolean global = ctx.canEverywhere(Permission.MANAGE_ACCESS);
        DirectoryScope.Reach reach = directory.reach(ctx);
        Map<String, String> names = new LinkedHashMap<>();
        jdbc.sql("select code, name from role_def").query((rs, n) -> names.put(rs.getString("code"), rs.getString("name"))).list();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (GrantAdminService.GrantView g : grants.managersCovering(hierarchy.path(org).stream().map(OrgUnit::id).toList())) {
            UUID person = UUID.fromString(g.person().get("id"));
            EmploymentContextResolver.Context who = employment.of(person);
            boolean self = grants.keys().same(ctx.personId(), person);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("grant", g);
            m.put("rightLabels", Arrays.stream(Right.values()).filter(r -> g.rights() == null || g.rights().contains(r.name())).map(r -> r.label).toList());
            m.put("giveNames", g.gives() == null || g.rights() != null && !g.rights().contains(Right.GRANT.name()) ? null
                    : g.gives().stream().map(c -> names.getOrDefault(c, c)).toList());
            m.put("personId", person.toString());
            m.put("displayName", who.displayName() != null ? who.displayName() : g.person().get("displayName"));
            m.put("rank", who.rank());
            m.put("employeeNo", who.employeeNo());
            m.put("username", who.username());
            m.put("position", who.position());
            // a unit outside the reader's reach is not named, as in the search
            m.put("unitName", global || who.unitOrgId() != null && reach.orgs().contains(who.unitOrgId()) ? who.unitName() : null);
            m.put("self", self);
            m.put("canEdit", !self && (global || g.grantedBy() != null && ctx.personId().toString().equals(String.valueOf(g.grantedBy().id()))));
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("managers", rows);
        out.put("offer", offer(ctx, org, global, names));
        return out;
    }

    /** What this manager may appoint with, here: null when they may not appoint; {@code until}: the end nobody they appoint goes past. */
    private Map<String, Object> offer(AccessContext ctx, UUID org, boolean global, Map<String, String> names) {
        Map<String, Object> role = jdbc.sql("""
                select code, name from role_def where not system and 'MANAGE_ACCESS' = any(permissions)
                 order by (code = :c) desc, sort_order limit 1""").param("c", ROLE).query().listOfRows().stream().findFirst().orElse(null);
        if (role == null) {
            return null;
        }
        String code = (String) role.get("code");
        Set<Right> mine = AccessRights.ALL;
        List<String> gives = grants.givable(code);
        String until = null;
        if (!global) {
            List<String> policy = jdbc.sql("select code, grantable_roles from role_def").query((rs, n) -> Map.entry(rs.getString("code"), Db.strings(rs, "grantable_roles")))
                    .list().stream().filter(e -> e.getValue().contains(code)).map(Map.Entry::getKey).toList();
            Map<UUID, Set<Right>> known = rightsOf.of(ctx.grants().stream().map(Grant::membershipId).toList());
            Grant best = ctx.grants().stream().filter(g -> g.has(Permission.MANAGE_ACCESS) && g.actsFor(org) && rightsOf.of(g, known).contains(Right.DELEGATE)
                            && grants.mayAppoint(g, code, policy.contains(g.roleCode()) ? List.of(code) : List.of()))
                    .max(java.util.Comparator.comparingInt(g -> rightsOf.of(g, known).size())).orElse(null);
            if (best == null) {
                return null;
            }
            mine = rightsOf.of(best, known);
            List<String> own = best.membershipId() == null ? null : grants.givesOf(best.membershipId());
            gives = own == null ? gives : gives.stream().filter(own::contains).toList();
            until = best.validTo() == null ? null : best.validTo().toString();
        }
        Set<Right> allowed = mine;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("roleCode", code);
        out.put("roleName", role.get("name"));
        out.put("rights", Arrays.stream(Right.values()).filter(allowed::contains)
                .map(r -> Map.of("key", r.name(), "label", r.label, "byDefault", r.byDefault)).toList());
        out.put("gives", gives.stream().map(c -> Map.of("code", c, "name", names.getOrDefault(c, c))).toList());
        out.put("until", until);
        return out;
    }

    /**
     * The main unit first, down to the person's own unit ({@code OWN}, chosen beforehand on the page); the open unit is added
     * ({@code OPEN}) when the person does not serve under it — an acting appointment is normal. The page opens the units below one by one.
     */
    public List<Map<String, Object>> places(AccessContext ctx, UUID open, UUID person) {
        requireUnit(ctx, open);
        List<Map<String, Object>> out = new ArrayList<>();
        UUID own = person == null || !directory.covers(ctx, person) ? null : employment.unitOf(person);
        if (own != null) {
            List<OrgUnit> chain = new ArrayList<>();
            for (OrgUnit u : hierarchy.path(own)) {
                chain.add(u);
                if (jdbc.sql("select count(*) from main_unit where organization_id = :o").param("o", u.id()).query(Integer.class).single() > 0) {
                    break;
                }
            }
            Collections.reverse(chain);
            for (OrgUnit u : chain) {
                if (ctx.canFor(Permission.MANAGE_ACCESS, u.id())) {
                    out.add(place(u.id(), u.name(), u.id().equals(own) ? "OWN" : "ABOVE"));
                }
            }
        }
        if (out.stream().noneMatch(m -> m.get("id").equals(open.toString())) && (own == null || !hierarchy.isUnder(open, own) || !ctx.canFor(Permission.MANAGE_ACCESS, own))) {
            hierarchy.unit(open).ifPresent(u -> out.add(place(u.id(), u.name(), "OPEN")));
        }
        return out;
    }

    private Map<String, Object> place(UUID id, String name, String kind) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id.toString());
        m.put("name", name);
        m.put("kind", kind);
        m.put("children", jdbc.sql("select count(*) from organization where parent_id = :o and status = 'ACTIVE'").param("o", id).query(Integer.class).single());
        return m;
    }
}
