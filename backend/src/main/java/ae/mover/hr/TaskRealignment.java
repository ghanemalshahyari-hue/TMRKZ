package ae.mover.hr;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.access.Permission;
import ae.mover.access.RequestScope;
import ae.mover.access.SeparationOfDuties;
import ae.mover.access.StepStatus;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.security.Actor;

/**
 * Open steps of facility and permission requests stay with their unit, never with a person (owner, 28 Dec 2026; ADR-143): whoever
 * holds the step's role over its unit when they look may take it. After a transfer or departure the step stays with those who
 * hold the role there now, and they are told; when nobody is left it waits — recorded for the organisation's access managers —
 * and whoever is appointed later finds it. The system administrator may direct a step to another unit ({@link #direct}).
 * Candidates are read in pages with no cap before the scope check, so a large organisation never loses an authorised person.
 * Past decisions and signatures are never re-attributed.
 *
 * <p>Separation of duties (ADR-027): a review task is held only independently of its requester — never by the
 * requester, another record of the same human, or a grant they delegated — nor by whoever directed it to the unit.
 */
@Component
public class TaskRealignment {

    static final int PAGE = 500;
    /** The most people told about one step; the step itself is open to all who hold its role there. */
    static final int NOTIFIED = 20;
    /** What an access manager does about a step nobody can take: both ways reach it without choosing a person. */
    static final String WAY_OUT = "امنح الصفة لشخص مخول فتصل إليه، أو يوجّه مدير النظام الطلب إلى جهة أخرى من «إدارة الطلبات».";
    /** Start of a keyset scan: PostgreSQL orders uuid as unsigned bytes, so the nil UUID precedes every identifier. */
    private static final UUID FIRST = new UUID(0L, 0L);

    private final JdbcClient jdbc;
    private final AccessService access;
    private final AuditService audit;
    private final Clock clock;
    private final ae.mover.workflow.PlaceResolver places;
    private final SeparationOfDuties separation;
    private final ae.mover.access.AccessRights rights;

    public TaskRealignment(JdbcClient jdbc, AccessService access, AuditService audit, Clock clock, SeparationOfDuties separation,
                           ae.mover.workflow.PlaceResolver places, ae.mover.access.AccessRights rights) {
        this.rights = rights;
        this.places = places;
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
        this.separation = separation;
    }

    /** {@code purpose}: the execution step's meaning (ADR-028); null for a review task. */
    record OpenTask(UUID id, String kind, UUID requestId, String roleCode, UUID targetOrgId, boolean finalStage,
                    boolean awaiting, String purpose, UUID directedFrom, UUID directedBy, Instant directedAt) {

        OpenTask at(UUID org, UUID by, Instant when) {
            return new OpenTask(id, kind, requestId, roleCode, org, finalStage, awaiting, purpose,
                    directedAt == null ? targetOrgId : directedFrom, by, when);
        }

        String table() {
            return "REVIEW".equals(kind) ? "task_assignment" : "execution_task";
        }
    }

    private static final String OPEN_TASKS = """
            select t.id, 'REVIEW' as kind, t.request_id, t.role_code, t.target_org_id, t.final, t.awaiting_assignment,
                   null::text as purpose, t.directed_from, t.directed_by, t.directed_at
            from task_assignment t join request r on r.id = t.request_id where t.status = 'OPEN' and r.status = 'SUBMITTED'
            union all
            select e.id, 'EXECUTION', e.request_id, e.role_code, e.target_org_id, false, e.awaiting_assignment, e.purpose,
                   e.directed_from, e.directed_by, e.directed_at
            from execution_task e where e.status = 'OPEN'""";

    private List<OpenTask> openTasks(String where) {
        return jdbc.sql("select * from (" + OPEN_TASKS + ") x " + where)
                .query((rs, n) -> openTask(rs)).list();
    }

    private static OpenTask openTask(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OpenTask(Db.uuid(rs, "id"), rs.getString("kind"), Db.uuid(rs, "request_id"),
                rs.getString("role_code"), Db.uuid(rs, "target_org_id"), rs.getBoolean("final"),
                rs.getBoolean("awaiting_assignment"), rs.getString("purpose"), Db.uuid(rs, "directed_from"),
                Db.uuid(rs, "directed_by"), Db.instant(rs, "directed_at"));
    }

    public int realign(Map<UUID, AccessContext> before, String reason, Instant now) {
        List<OpenTask> tasks = openTasks("");
        if (tasks.isEmpty()) {
            return 0;
        }
        List<UUID> requestIds = tasks.stream().map(OpenTask::requestId).distinct().toList();
        Map<UUID, RequestScope> scopes = access.scopes(requestIds);
        Map<UUID, Set<UUID>> requesters = separation.requesters(requestIds);
        Map<UUID, AccessContext> contexts = new HashMap<>();
        int recorded = 0;
        for (OpenTask t : tasks) {
            RequestScope scope = scopes.get(t.requestId());
            if (scope == null) {
                continue;
            }
            Set<UUID> requesterSet = requesters.getOrDefault(t.requestId(), Set.of());
            Set<UUID> conflicted = excluded(t, requesterSet);
            List<UUID> departed = new ArrayList<>();
            for (Map.Entry<UUID, AccessContext> e : before.entrySet()) {
                if (eligible(e.getValue(), t, scope, conflicted) && !eligible(context(contexts, e.getKey(), now), t, scope, conflicted)) {
                    departed.add(e.getKey());
                }
            }
            if (departed.isEmpty()) {
                continue;
            }
            // the step stays with the unit: those who hold the role there now keep it, and are told; nobody left — it waits
            List<UUID> holders = takers(t, scope, requesterSet, now, contexts, NOTIFIED).people();
            if (holders.isEmpty()) {
                route(t, scope, reason, departed, holders, requesterSet, now, contexts, "مهمة بلا صاحب صفة",
                        "لم يبق من يملك صفة مهمة مفتوحة، مستقلاً عن مقدم الطلب، بعد تغير في الانتماء الوظيفي؛ " + WAY_OUT);
            } else {
                insert(t, reason, departed, holders, "POOL_CONTINUES", null, now, now);
                for (UUID person : holders) {
                    notify(person, "TASK_REALIGNED", "مهمة مفتوحة لدى جهتك",
                            "تغير من يتولى هذه الخطوة، وبقيت المهمة لدى الجهة؛ يمكنك البت فيها.", t.requestId(), now);
                }
            }
            recorded++;
        }
        return recorded;
    }

    /** The task waits for the access managers of its organisation; a requester is neither notified nor shown it. */
    private void route(OpenTask t, RequestScope scope, String reason, List<UUID> departed, List<UUID> holders, Set<UUID> requesters,
                       Instant now, Map<UUID, AccessContext> contexts, String title, String body) {
        UUID routedOrg = t.targetOrgId() != null ? t.targetOrgId() : scope.ownerOrgId();
        jdbc.sql("update " + t.table() + " set awaiting_assignment = true where id = :id").param("id", t.id()).update();
        if (jdbc.sql("select count(*) from task_reassignment where task_id = :t and outcome = 'ROUTED_TO_ACCESS_MANAGER' and resolved_at is null")
                .param("t", t.id()).query(Long.class).single() > 0) {
            return; // it already waits, and they were told
        }
        insert(t, reason, departed, holders, "ROUTED_TO_ACCESS_MANAGER", routedOrg, null, now);
        for (UUID manager : accessManagers(routedOrg, now, contexts)) {
            if (!requesters.contains(manager)) {
                notify(manager, "TASK_ROUTED", title, body, t.requestId(), now);
            }
        }
    }

    /**
     * Separation of duties for review tasks just created, in the transaction that created them: when a requester could
     * take the task and nobody independent can, the task waits for an access manager instead of staying where only the
     * requester could reach it. With an independent holder, the task stays in the pool.
     */
    public void separate(UUID requestId, List<UUID> taskIds, Instant now) {
        if (taskIds.isEmpty()) {
            return;
        }
        Set<UUID> requesters = separation.requester(requestId);
        RequestScope scope = access.requestScope(requestId);
        Map<UUID, AccessContext> contexts = new HashMap<>();
        List<OpenTask> created = jdbc.sql("""
                select t.id, 'REVIEW' as kind, t.request_id, t.role_code, t.target_org_id, t.final, t.awaiting_assignment,
                       null::text as purpose, t.directed_from, t.directed_by, t.directed_at
                from task_assignment t where t.id = any(string_to_array(:ids, ',')::uuid[]) and t.status = 'OPEN'""")
                .param("ids", Db.ids(taskIds))
                .query((rs, n) -> openTask(rs)).list();
        for (OpenTask t : created) {
            // nobody at the unit, nobody whose scope reaches it, or only people who approved earlier: it waits for the access
            // managers rather than for nobody (ADR-042, the movement programme's waiting for an approver)
            Map<String, Object> how = jdbc.sql("select strict_place, by_scope, independent_of_earlier, stage_key from task_assignment where id = :id")
                    .param("id", t.id()).query().singleRow();
            Set<UUID> present = null;
            if (Boolean.TRUE.equals(how.get("by_scope")) && t.targetOrgId() != null) {
                var match = places.scope(t.roleCode(), t.targetOrgId(), requesters);
                present = match.people();
            } else if (Boolean.TRUE.equals(how.get("strict_place")) && t.targetOrgId() != null) {
                present = places.station(t.roleCode(), t.targetOrgId()).people();
            }
            if (present != null && present.isEmpty()) {
                route(t, scope, "NO_HOLDER", List.of(), List.of(), requesters, now, contexts, "مهمة بلا معتمد",
                        "لا يوجد معتمد لهذه الخطوة؛ " + WAY_OUT);
                continue;
            }
            if (Boolean.TRUE.equals(how.get("independent_of_earlier"))) {
                Set<UUID> barred = new java.util.HashSet<>(requesters);
                barred.addAll(separation.earlierApprovers(t.requestId(), (String) how.get("stage_key")));
                boolean someone = present != null ? !barred.containsAll(present) : !holders(t, scope, now, contexts, 1, barred).isEmpty();
                if (!someone) {
                    route(t, scope, "SEPARATION_OF_DUTIES", List.of(), List.of(), requesters, now, contexts, "مهمة بلا صاحب صفة مستقل",
                            "كل من يملك صفة هذه الخطوة وافق على الطلب قبلها؛ " + WAY_OUT);
                    continue;
                }
            }
            boolean requesterHolds = requesters.stream().anyMatch(p -> context(contexts, p, now)
                    .taskGrant(t.roleCode(), t.targetOrgId(), scope, t.finalStage()).isPresent());
            if (!requesterHolds) {
                // a stage whose role nobody holds at all is not left waiting silently (ADR-028)
                if (!roleHeld(t.roleCode(), now)) {
                    route(t, scope, "NO_HOLDER", List.of(), List.of(), requesters, now, contexts, "مهمة بلا صاحب صفة",
                            "لا يملك أحد دور هذه المهمة؛ " + WAY_OUT);
                }
                continue;
            }
            if (!holders(t, scope, now, contexts, 1, requesters).isEmpty()) {
                continue;
            }
            route(t, scope, "SEPARATION_OF_DUTIES", List.of(), List.of(), requesters, now, contexts, "مهمة بلا صاحب صفة مستقل",
                    "لا يملك صفة هذه المهمة أحد غير مقدم الطلب، ولا يبت أحد في طلبه؛ " + WAY_OUT);
            audit.system("TASK_ROUTED_SEPARATION_OF_DUTIES", "REQUEST", requestId.toString(), null,
                    Map.of("taskId", t.id().toString(), "roleCode", t.roleCode()));
        }
    }

    /**
     * Execution steps just created at approval (ADR-028): when no authorised person can take a step independently — a
     * handover only the requester could make, a receipt nobody of the receiving party holds — the step waits for the
     * access managers instead of being silently skipped or left to the requester.
     */
    public void separateExecution(UUID requestId, List<UUID> taskIds, Instant now) {
        if (taskIds.isEmpty()) {
            return;
        }
        Set<UUID> requesters = separation.requester(requestId);
        RequestScope scope = access.requestScope(requestId);
        Map<UUID, AccessContext> contexts = new HashMap<>();
        for (OpenTask t : openTasks("where x.id = any(string_to_array('" + Db.ids(taskIds) + "', ',')::uuid[]) and x.kind = 'EXECUTION'")) {
            Set<UUID> excluded = excluded(t, requesters);
            // the requester is the usual receiving party: try them first, then everyone holding the role
            boolean held = requesters.stream().anyMatch(p -> !excluded.contains(p) && eligible(context(contexts, p, now), t, scope, excluded))
                    || !holders(t, scope, now, contexts, 1, excluded).isEmpty();
            if (held) {
                continue;
            }
            boolean onlyExcluded = excluded.stream()
                    .anyMatch(p -> context(contexts, p, now).executionGrant(t.roleCode(), t.targetOrgId(), scope).isPresent());
            route(t, scope, onlyExcluded ? "SEPARATION_OF_DUTIES" : "NO_HOLDER", List.of(), List.of(), requesters, now, contexts,
                    onlyExcluded ? "خطوة تنفيذ بلا طرف مستقل" : "خطوة تنفيذ بلا طرف مخوّل",
                    onlyExcluded ? "لا يملك هذه الخطوة إلا مقدم الطلب؛ " + WAY_OUT
                            : "لا يملك أحد صفة هذه الخطوة (التسليم أو الاستلام)؛ " + WAY_OUT);
        }
    }

    /** Whether anyone holds the role now, through a membership, a delegation or a seat. */
    private boolean roleHeld(String roleCode, Instant now) {
        return !candidatePage(roleCode, null, FIRST, now).isEmpty();
    }

    /** Who may not take the task: the requester (review), or by the step's purpose (execution, ADR-028). */
    private Set<UUID> excluded(OpenTask t, Set<UUID> requesters) {
        Set<UUID> barred = "REVIEW".equals(t.kind()) ? requesters : separation.step(t.purpose(), t.requestId(), requesters).excluded();
        if (t.directedBy() == null) {
            return barred;
        }
        Set<UUID> out = new java.util.HashSet<>(barred);
        out.addAll(separation.human(t.directedBy()));
        return out;
    }

    /** Who can take a step now; {@code held}: somebody holds it, whether or not separation of duties leaves them out. */
    private record Takers(List<UUID> people, boolean held) {
    }

    /**
     * Everyone who would be allowed to take this step at its unit now, by the rules its decision itself applies: the step's own
     * place or the nearest scope, the role over it, and independence of the requester, of earlier approvers where the step asks
     * for it, and of whoever directed it. {@code max} bounds the scan of a step open to every holder in scope.
     */
    private Takers takers(OpenTask t, RequestScope scope, Set<UUID> requesters, Instant now, Map<UUID, AccessContext> contexts, int max) {
        Set<UUID> barred = new java.util.HashSet<>(excluded(t, requesters));
        Set<UUID> named = null;
        if ("REVIEW".equals(t.kind())) {
            Map<String, Object> how = jdbc.sql("""
                    select strict_place, by_scope, independent_of_earlier, stage_key, target_org_id, array_to_string(scope_orgs, ',') as pinned
                    from task_assignment where id = :id""").param("id", t.id()).query().singleRow();
            if (Boolean.TRUE.equals(how.get("independent_of_earlier"))) {
                barred.addAll(separation.earlierApprovers(t.requestId(), (String) how.get("stage_key")));
            }
            if (t.targetOrgId() != null && Boolean.TRUE.equals(how.get("by_scope"))) {
                String pinned = t.targetOrgId().equals(how.get("target_org_id")) ? (String) how.get("pinned") : null;
                named = pinned == null ? places.scope(t.roleCode(), t.targetOrgId(), requesters).people()
                        : places.routedHolders(t.roleCode(), pinned.isBlank() ? List.of()
                                : java.util.Arrays.stream(pinned.split(",")).map(UUID::fromString).toList());
            } else if (t.targetOrgId() != null && Boolean.TRUE.equals(how.get("strict_place"))) {
                named = places.station(t.roleCode(), t.targetOrgId()).people();
            }
        }
        List<UUID> people = named == null ? holders(t, scope, now, contexts, max, barred)
                : named.stream().filter(p -> !barred.contains(p) && eligible(context(contexts, p, now), t, scope, barred)).toList();
        boolean held = !people.isEmpty() || (named == null ? !holders(t, scope, now, contexts, 1, Set.of()).isEmpty() : !named.isEmpty());
        return new Takers(people, held);
    }

    private void insert(OpenTask t, String reason, List<UUID> departed, List<UUID> holders, String outcome, UUID routedOrg,
                        Instant resolved, Instant now) {
        jdbc.sql("""
                insert into task_reassignment(id, task_kind, task_id, request_id, reason, departed, holders, outcome, routed_to_org,
                                              resolved_at, created_at)
                values (:id, :k, :t, :r, :reason, string_to_array(:d, ',')::uuid[], string_to_array(:h, ',')::uuid[], :o, :org,
                        :resolved, :now)""")
                .param("id", UUID.randomUUID()).param("k", t.kind()).param("t", t.id()).param("r", t.requestId())
                .param("reason", reason).param("d", Db.ids(departed)).param("h", Db.ids(holders)).param("o", outcome)
                .param("org", routedOrg).param("resolved", resolved == null ? null : Db.ts(resolved))
                .param("now", Db.ts(now)).update();
    }

    /** Whether the person can take the task independently of {@code excluded} (see {@link #excluded}). */
    private boolean eligible(AccessContext ctx, OpenTask t, RequestScope scope, Set<UUID> excluded) {
        return "REVIEW".equals(t.kind())
                ? separation.of(ctx).taskGrant(t.roleCode(), t.targetOrgId(), scope, t.finalStage(), excluded).isPresent()
                : separation.of(ctx).executionGrant(t.roleCode(), t.targetOrgId(), scope, excluded).isPresent();
    }

    private AccessContext context(Map<UUID, AccessContext> cache, UUID person, Instant now) {
        return cache.computeIfAbsent(person, p -> access.load(new Actor(p, null, null, null), now));
    }

    /** People holding the role through a membership, a delegation or a seat; keyset pages, optional name filter. */
    private List<UUID> candidatePage(String roleCode, String nameLike, UUID after, Instant now) {
        return jdbc.sql("""
                select c.person_id from (
                  select m.person_id from membership m
                  where m.role_code = :r and m.valid_from <= :now and (m.valid_to is null or m.valid_to > :now)
                  union
                  select d.delegate_id from delegation d join membership m on m.id = d.membership_id
                  where m.role_code = :r and d.revoked_at is null and d.valid_from <= :now and d.valid_to > :now
                  union
                  select a.person_id from affiliation a
                  join position_seat ps on ps.organization_id = a.organization_id and ps.position_id = a.position_id and ps.active
                  where ps.role_code = :r and a.valid_to is null) c
                join person p on p.id = c.person_id and p.status = 'ACTIVE'
                where c.person_id > :after and (cast(:q as text) is null or p.display_name ilike :q or p.employee_no ilike :q)
                order by c.person_id limit :page""")
                .param("r", roleCode).param("now", Db.ts(now)).param("after", after)
                .param("q", nameLike).param("page", PAGE).query(UUID.class).list();
    }

    /** Eligible holders of the task now, scanning every candidate page; stops after {@code max} (0 = no limit). */
    private List<UUID> holders(OpenTask t, RequestScope scope, Instant now, Map<UUID, AccessContext> cache, int max,
                               Set<UUID> excluded) {
        List<UUID> out = new ArrayList<>();
        UUID after = FIRST;
        while (true) {
            List<UUID> page = candidatePage(t.roleCode(), null, after, now);
            for (UUID p : page) {
                if (!excluded.contains(p) && eligible(context(cache, p, now), t, scope, excluded)) {
                    out.add(p);
                    if (max > 0 && out.size() >= max) {
                        return out;
                    }
                }
            }
            if (page.size() < PAGE) {
                return out;
            }
            after = page.get(page.size() - 1);
        }
    }

    private List<UUID> accessManagers(UUID orgId, Instant now, Map<UUID, AccessContext> cache) {
        List<UUID> out = new ArrayList<>();
        if (orgId == null) {
            return out;
        }
        UUID after = FIRST;
        while (true) {
            List<UUID> page = jdbc.sql("""
                    select distinct m.person_id from membership m join role_def r on r.code = m.role_code
                    join person p on p.id = m.person_id and p.status = 'ACTIVE'
                    where 'MANAGE_ACCESS' = any(r.permissions) and m.valid_from <= :now and (m.valid_to is null or m.valid_to > :now)
                      and m.person_id > :after
                    order by m.person_id limit :page""")
                    .param("now", Db.ts(now)).param("after", after).param("page", PAGE).query(UUID.class).list();
            for (UUID p : page) {
                if (context(cache, p, now).canFor(Permission.MANAGE_ACCESS, orgId)) {
                    out.add(p);
                }
            }
            if (page.size() < PAGE) {
                return out;
            }
            after = page.get(page.size() - 1);
        }
    }

    private void notify(UUID person, String kind, String title, String body, UUID requestId, Instant now) {
        jdbc.sql("""
                insert into notification(id, person_id, kind, title, body, request_id, created_at)
                values (:id, :p, :k, :t, :b, :r, :now)""")
                .param("id", UUID.randomUUID()).param("p", person).param("k", kind).param("t", title).param("b", body)
                .param("r", requestId).param("now", Db.ts(now)).update();
    }

    // ---- what waits, and where ---------------------------------------------------------------------------------

    /**
     * Steps nobody can take now, limited to the organisations the access manager covers; a manager never sees a request they
     * made. Granting the role at the unit is all it takes: the step is open to whoever holds it there.
     */
    public List<Map<String, Object>> pending(AccessContext ctx) {
        ctx.require(Permission.MANAGE_ACCESS);
        Map<UUID, Set<UUID>> requesters = separation.requesters(jdbc.sql("""
                select distinct request_id from task_reassignment where outcome = 'ROUTED_TO_ACCESS_MANAGER' and resolved_at is null""")
                .query(UUID.class).list());
        // recorded as waiting, and still so: someone may have come to the role since, by a seat, a delegation or a transfer
        Instant now = clock.instant();
        Map<UUID, AccessContext> contexts = new HashMap<>();
        Set<UUID> waiting = new java.util.HashSet<>();
        for (OpenTask t : openTasks("where x.awaiting_assignment")) {
            if (takers(t, access.requestScope(t.requestId()), requesters.getOrDefault(t.requestId(), Set.of()), now, contexts, 1).people().isEmpty()) {
                waiting.add(t.id());
            }
        }
        return jdbc.sql("""
                select tr.id, tr.task_id, tr.task_kind, tr.request_id, tr.reason, tr.created_at, tr.routed_to_org, o.name as org_name, r.number,
                       coalesce(t.stage_name, e.name) as task_name, coalesce(t.role_code, e.role_code) as role_code
                from task_reassignment tr join request r on r.id = tr.request_id left join organization o on o.id = tr.routed_to_org
                left join task_assignment t on t.id = tr.task_id left join execution_task e on e.id = tr.task_id
                where tr.outcome = 'ROUTED_TO_ACCESS_MANAGER' and tr.resolved_at is null order by tr.created_at""")
                .query((rs, n) -> {
                    UUID org = Db.uuid(rs, "routed_to_org");
                    if (org == null || !waiting.contains(Db.uuid(rs, "task_id")) || !rights.can(ctx, ae.mover.access.AccessRights.Right.ROUTING, org)
                            || requesters.getOrDefault(Db.uuid(rs, "request_id"), Set.of()).contains(ctx.personId())) {
                        return null;
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("requestNumber", rs.getString("number"));
                    m.put("taskName", rs.getString("task_name"));
                    m.put("roleCode", rs.getString("role_code"));
                    m.put("organization", rs.getString("org_name"));
                    m.put("reason", rs.getString("reason"));
                    m.put("createdAt", Db.iso(rs, "created_at"));
                    return m;
                }).list().stream().filter(java.util.Objects::nonNull).toList();
    }

    /** Recorded as the resolution of a step that waited for nobody, when someone was appointed to its role. */
    static final String RELEASED_ON_APPOINTMENT = "عُيّن من يحمل الصفة لدى الجهة فوصلت إليه المهمة تلقائياً";

    /**
     * A step that waited because nobody held its role reaches whoever is appointed to it (owner, 29 Nov 2026, and 28 Dec 2026:
     * «إذا تم إضافة معتمد يصل الطلب»). The step is already open to them — it belongs to the unit, not to a person — so this only
     * ends its waiting and tells them: when the appointment lets them take it, at its place and independently of the requester,
     * of earlier approvers where the step asks and of whoever directed it. Called in the transaction that writes the grant.
     */
    @Transactional
    public int releaseTo(UUID person, String roleCode, Instant now) {
        int released = 0;
        Map<UUID, AccessContext> contexts = new HashMap<>();
        for (OpenTask t : openTasks("where x.awaiting_assignment")) {
            if (!roleCode.equals(t.roleCode())
                    || !takers(t, access.requestScope(t.requestId()), separation.requester(t.requestId()), now, contexts, 0).people().contains(person)) {
                continue;
            }
            jdbc.sql("update " + t.table() + " set awaiting_assignment = false where id = :id").param("id", t.id()).update();
            resolve(t, null, RELEASED_ON_APPOINTMENT, now);
            notify(person, "TASK_ASSIGNED", "مهمة تنتظر قرارك",
                    "عُيّنت في صفة كانت مهمة مفتوحة تنتظر من يتولاها لدى الجهة، فوصلت إليك.", t.requestId(), now);
            audit.system("TASK_RELEASED_ON_APPOINTMENT", "REQUEST", t.requestId().toString(), number(t.requestId()),
                    Map.of("taskId", t.id().toString(), "appointed", person.toString(), "roleCode", roleCode));
            released++;
        }
        return released;
    }

    private void resolve(OpenTask t, UUID by, String reason, Instant now) {
        jdbc.sql("""
                update task_reassignment set resolved_at = :now, resolved_by = :by, resolution_reason = :r
                where task_id = :t and outcome = 'ROUTED_TO_ACCESS_MANAGER' and resolved_at is null""")
                .param("now", Db.ts(now)).param("by", by).param("r", reason).param("t", t.id()).update();
    }

    private String number(UUID request) {
        return jdbc.sql("select number from request where id = :r").param("r", request).query(String.class).single();
    }

    // ---- directing a step to another unit (ADR-143) ------------------------------------------------------------------

    /** The open steps of a request as «إدارة الطلبات» shows them: where each waits and who can take it there now. */
    public List<StepStatus> steps(UUID requestId) {
        Map<UUID, AccessContext> contexts = new HashMap<>();
        return openTasks("where x.request_id = '" + requestId + "'").stream().map(t -> status(t, contexts)).toList();
    }

    /** The same for one step as it would be at {@code unit}, directed there by {@code by}. */
    public StepStatus preview(UUID requestId, UUID stepId, UUID unit, UUID by) {
        return status(step(requestId, stepId).at(unit, by, clock.instant()), new HashMap<>());
    }

    private OpenTask step(UUID requestId, UUID stepId) {
        return openTasks("where x.request_id = '" + requestId + "'").stream().filter(t -> t.id().equals(stepId)).findFirst()
                .orElseThrow(() -> ApiException.validation("تغيّر الطلب منذ فتحته، ولم تعد هذه الخطوة مفتوحة؛ حدّث الصفحة."));
    }

    private StepStatus status(OpenTask t, Map<UUID, AccessContext> contexts) {
        Instant now = clock.instant();
        Takers k = takers(t, access.requestScope(t.requestId()), separation.requester(t.requestId()), now, contexts, NOTIFIED);
        List<UUID> people = k.people();
        Map<String, Object> row = jdbc.sql("REVIEW".equals(t.kind()) ? """
                select t.stage_name as name, t.created_at, ty.kind, r.owner_org_id from task_assignment t join request r on r.id = t.request_id
                join request_type ty on ty.code = r.type_code where t.id = :id""" : """
                select t.name, t.created_at, ty.kind, r.owner_org_id from execution_task t join request r on r.id = t.request_id
                join request_type ty on ty.code = r.type_code where t.id = :id""").param("id", t.id()).query().singleRow();
        String problem = people.isEmpty() ? (k.held() ? StepStatus.ONLY_BARRED : StepStatus.NO_HOLDER) : null;
        UUID owner = (UUID) row.get("owner_org_id");
        if (problem == null && "ACCESS".equals(row.get("kind")) && t.finalStage() && t.directedAt() != null) {
            // the final approval of a permission request writes grants over the person's unit: directing it never widens anyone's authority
            people = people.stream().filter(p -> context(contexts, p, now).grants().stream()
                    .anyMatch(g -> g.has(Permission.APPROVE) && g.roleCode().equals(t.roleCode()) && g.actsFor(owner))).toList();
            problem = people.isEmpty() ? StepStatus.NO_AUTHORITY : null;
        }
        return new StepStatus(t.id(), (String) row.get("name"), roleName(t.roleCode()), t.targetOrgId(), t.directedAt() != null,
                t.directedAt() == null ? t.targetOrgId() : t.directedFrom(), Db.toInstant(row.get("created_at")), people, problem);
    }

    private String roleName(String code) {
        return jdbc.sql("select name from role_def where code = :c").param("c", code).query(String.class).optional().orElse(code);
    }

    /**
     * The system administrator directs a step to a unit ({@code unit} null: back to where it was). Refused for whoever made the
     * request, and when nobody at that unit could decide it. The step keeps its role, its deadline and its place in the route.
     */
    @Transactional
    public void direct(AccessContext ctx, UUID requestId, UUID stepId, UUID unit, String reason) {
        jdbc.sql("select id from request where id = :r for update").param("r", requestId).query().listOfRows();
        Set<UUID> requesters = separation.requester(requestId);
        if (requesters.contains(ctx.personId())) {
            throw new ApiException(ae.mover.common.ErrorCode.SEPARATION_OF_DUTIES, StepStatus.OWN_REQUEST);
        }
        OpenTask t = step(requestId, stepId);
        Instant now = clock.instant();
        boolean back = unit == null || (t.directedAt() != null && unit.equals(t.directedFrom()));
        if (back ? t.directedAt() == null : unit.equals(t.targetOrgId())) {
            throw ApiException.validation(StepStatus.ALREADY_THERE);
        }
        UUID to = back ? t.directedFrom() : unit;
        StepStatus at = back ? null : status(t.at(unit, ctx.personId(), now), new HashMap<>());
        if (at != null && at.people().isEmpty()) {
            throw ApiException.validation(at.problemText());
        }
        jdbc.sql("update " + t.table() + " set target_org_id = :to, directed_from = :from, directed_by = :by, directed_at = :at, directed_reason = :r,"
                        + ("REVIEW".equals(t.kind()) ? " scope_orgs = null," : "") + " awaiting_assignment = false where id = :id")
                .param("to", to).param("from", back ? null : t.directedAt() == null ? t.targetOrgId() : t.directedFrom())
                .param("by", back ? null : ctx.personId()).param("at", back ? null : Db.ts(now)).param("r", back ? null : reason)
                .param("id", t.id()).update();
        resolve(t, ctx.personId(), reason, now);
        jdbc.sql("update request set updated_at = :now, version = version + 1 where id = :r").param("now", Db.ts(now)).param("r", requestId).update();
        String number = number(requestId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskId", t.id().toString());
        detail.put("from", t.targetOrgId() == null ? null : t.targetOrgId().toString());
        detail.put("fromName", orgName(t.targetOrgId()));
        detail.put("to", to == null ? null : to.toString());
        detail.put("toName", orgName(to));
        audit.recordAs(ctx.actor(), "TASK_DIRECTED", "REQUEST", requestId.toString(), number, detail, reason);
        if (back) {
            // where it was, it may still have nobody: recorded as waiting again, as when it was created
            if ("REVIEW".equals(t.kind())) {
                separate(requestId, List.of(t.id()), now);
            } else {
                separateExecution(requestId, List.of(t.id()), now);
            }
            return;
        }
        for (UUID p : at.people()) {
            notify(p, "TASK_DIRECTED", "وُجّه الطلب " + number + " إلى جهتك", "بانتظار قرار جهتك «" + orgName(to) + "»: " + reason, requestId, now);
        }
    }

    private String orgName(UUID org) {
        return org == null ? null : jdbc.sql("select name from organization where id = :o").param("o", org).query(String.class).optional().orElse(null);
    }
}
