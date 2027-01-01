package ae.mover.stationing;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.GrantTarget;
import ae.mover.access.Permission;
import ae.mover.access.RawGrant;
import ae.mover.access.Stations;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;

/**
 * «اعتماد مقدّم الطلب لطلبه» (owner, 31 Dec 2026; ADR-171), as in the movement programme: nobody approves a request they made,
 * except in the units the system administrator names here. There, the requester who HOLDS the approver's own right signs the
 * stages ticked — the hierarchy, unit operations — by pressing «اعتماد» at each. It grants no right to anybody, never reaches the
 * final approval, and is read from the request's unit at the moment of the decision: the unit's own rule, else the nearest unit
 * above that was named with the units under it.
 */
@Service
public class SelfApprovals {

    record Rule(UUID unit, boolean below, boolean chain, boolean unitOperations) {
        boolean covers(String stageKind) {
            return "UNIT_OPERATIONS".equals(stageKind) ? unitOperations : !"FINAL".equals(stageKind) && chain;
        }
    }

    public record RuleInput(UUID unitId, Boolean below, Boolean chain, Boolean unitOperations) {
    }

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Stations stations;
    private final Clock clock;

    public SelfApprovals(JdbcClient jdbc, AuditService audit, Stations stations, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.stations = stations;
        this.clock = clock;
    }

    /** Whether the requester of a request of {@code unit} may decide a stage of this kind himself, when he holds its right. */
    public boolean allows(UUID unit, String stageKind, boolean finalStage) {
        return !finalStage && !"FINAL".equals(stageKind) && covering(unit).map(r -> r.covers(stageKind)).orElse(false);
    }

    private Optional<Rule> covering(UUID unit) {
        return jdbc.sql("""
                with recursive up as (
                  select o.id, o.parent_id, 0 as depth from organization o where o.id = :id
                  union all
                  select p.id, p.parent_id, up.depth + 1 from organization p join up on p.id = up.parent_id where up.depth < 64)
                select s.* from up join self_approval_unit s on s.organization_id = up.id
                 where up.depth = 0 or s.include_descendants order by up.depth limit 1""")
                .param("id", unit).query((rs, n) -> new Rule(Db.uuid(rs, "organization_id"), rs.getBoolean("include_descendants"),
                        rs.getBoolean("chain"), rs.getBoolean("unit_operations"))).optional();
    }

    // ---- the administrator's card -------------------------------------------------------------------------------------

    public List<Map<String, Object>> list(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : jdbc.sql("""
                select s.organization_id, s.include_descendants, s.chain, s.unit_operations, o.name
                  from self_approval_unit s join organization o on o.id = s.organization_id order by o.name""").query().listOfRows()) {
            Rule r = new Rule((UUID) row.get("organization_id"), (Boolean) row.get("include_descendants"), (Boolean) row.get("chain"),
                    (Boolean) row.get("unit_operations"));
            Map<UUID, List<UUID>> covered = covered(r);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("unitId", r.unit().toString());
            m.put("unitName", row.get("name"));
            m.put("below", r.below());
            m.put("under", covered.size() - 1);
            m.put("chain", r.chain());
            m.put("unitOperations", r.unitOperations());
            m.put("people", people(r, covered));
            out.add(m);
        }
        return out;
    }

    /** Who would benefit now, before anything is saved. */
    public List<String> people(AccessContext ctx, RuleInput in) {
        ctx.require(Permission.CONFIGURE);
        Rule r = checked(in);
        return people(r, covered(r));
    }

    @Transactional
    public List<Map<String, Object>> save(AccessContext ctx, RuleInput in) {
        ctx.require(Permission.CONFIGURE);
        Rule r = checked(in);
        jdbc.sql("""
                insert into self_approval_unit(organization_id, include_descendants, chain, unit_operations, set_by, set_at)
                values (:o, :b, :c, :u, :by, :now)
                on conflict (organization_id) do update set include_descendants = :b, chain = :c, unit_operations = :u, set_by = :by, set_at = :now""")
                .param("o", r.unit()).param("b", r.below()).param("c", r.chain()).param("u", r.unitOperations())
                .param("by", ctx.personId()).param("now", Db.ts(clock.instant())).update();
        audit.recordAs(ctx.actor(), "SELF_APPROVAL_UNIT_SET", "ORGANIZATION", r.unit().toString(), name(r.unit()),
                Map.of("below", r.below(), "chain", r.chain(), "unitOperations", r.unitOperations()), null);
        return list(ctx);
    }

    @Transactional
    public List<Map<String, Object>> remove(AccessContext ctx, UUID unit) {
        ctx.require(Permission.CONFIGURE);
        if (jdbc.sql("delete from self_approval_unit where organization_id = :o").param("o", unit).update() == 0) {
            throw ApiException.notFound();
        }
        audit.recordAs(ctx.actor(), "SELF_APPROVAL_UNIT_REMOVED", "ORGANIZATION", unit.toString(), name(unit), Map.of(), null);
        return list(ctx);
    }

    private Rule checked(RuleInput in) {
        if (in == null || in.unitId() == null) {
            throw ApiException.validation("اختر الوحدة.");
        }
        boolean chain = Boolean.TRUE.equals(in.chain());
        boolean ops = Boolean.TRUE.equals(in.unitOperations());
        if (!chain && !ops) {
            throw ApiException.validation("اختر مرحلة واحدة على الأقل.");
        }
        if (jdbc.sql("select count(*) from organization where id = :o and status = 'ACTIVE'").param("o", in.unitId()).query(Integer.class).single() == 0) {
            throw ApiException.validation("الوحدة غير موجودة أو غير نشطة.");
        }
        return new Rule(in.unitId(), !Boolean.FALSE.equals(in.below()), chain, ops);
    }

    private String name(UUID unit) {
        return jdbc.sql("select name from organization where id = :o").param("o", unit).query(String.class).optional().orElse("");
    }

    /** The units the rule covers, each with its path up to the top. */
    private Map<UUID, List<UUID>> covered(Rule r) {
        List<UUID> above = jdbc.sql("""
                with recursive up as (select id, parent_id, 0 as d from organization where id = :id
                  union all select p.id, p.parent_id, up.d + 1 from organization p join up on p.id = up.parent_id where up.d < 64)
                select id from up order by d""").param("id", r.unit()).query(UUID.class).list();
        Map<UUID, List<UUID>> out = new LinkedHashMap<>();
        out.put(r.unit(), above);
        if (r.below()) {
            jdbc.sql("""
                    with recursive down as (select id, parent_id, 0 as d from organization where parent_id = :id and status = 'ACTIVE'
                      union all select c.id, c.parent_id, down.d + 1 from organization c join down on c.parent_id = down.id
                       where c.status = 'ACTIVE' and down.d < 64)
                    select id, parent_id from down order by d""").param("id", r.unit())
                    .query((rs, n) -> {
                        List<UUID> path = new ArrayList<>();
                        path.add(Db.uuid(rs, "id"));
                        path.addAll(out.get(Db.uuid(rs, "parent_id")));
                        return out.put(path.get(0), path);
                    }).list();
        }
        return out;
    }

    /** The people who may ask for a covered unit and hold, for that same unit, the right of a stage ticked. */
    private List<String> people(Rule r, Map<UUID, List<UUID>> covered) {
        Map<UUID, List<RawGrant>> asks = byPerson(stations.held(Permission.CREATE_RESTATIONING));
        Map<UUID, List<RawGrant>> chain = r.chain() ? byPerson(stations.held(Permission.APPROVE_HIERARCHY)) : Map.of();
        Map<UUID, List<RawGrant>> ops = r.unitOperations() ? byPerson(stations.held(Permission.DECIDE_UNIT_OPERATIONS)) : Map.of();
        Set<UUID> decides = new HashSet<>(chain.keySet());
        decides.addAll(ops.keySet());
        Set<UUID> found = new LinkedHashSet<>();
        for (UUID person : asks.keySet()) {
            if (decides.contains(person) && covered.values().stream().anyMatch(path ->
                    asks.get(person).stream().anyMatch(g -> g.nearness(path) != null)
                            && (ops.getOrDefault(person, List.of()).stream().anyMatch(g -> g.nearness(path) != null)
                            || chain.getOrDefault(person, List.of()).stream().anyMatch(g -> onPath(g, path))))) {
                found.add(person);
            }
        }
        return found.isEmpty() ? List.of() : jdbc.sql("select name from person_ranked where id = any(string_to_array(:ids, ',')::uuid[]) order by name")
                .param("ids", Db.ids(List.copyOf(found))).query(String.class).list();
    }

    /** A hierarchy approver decides at the unit named, whichever level of the request's path that is. */
    private static boolean onPath(RawGrant g, List<UUID> path) {
        return !g.spec().all() && (path.contains(g.orgId())
                || g.targets().stream().anyMatch(t -> GrantTarget.ORGANIZATION.equals(t.kind()) && path.contains(t.id())));
    }

    private static Map<UUID, List<RawGrant>> byPerson(List<RawGrant> grants) {
        Map<UUID, List<RawGrant>> out = new LinkedHashMap<>();
        grants.stream().filter(g -> g.delegationId() == null).forEach(g -> out.computeIfAbsent(g.personId(), k -> new ArrayList<>()).add(g));
        return out;
    }
}
