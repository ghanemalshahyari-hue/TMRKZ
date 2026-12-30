package ae.mover.system;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.flowable.engine.HistoryService;
import org.flowable.engine.RuntimeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.attachments.FileStore;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.hr.HrSyncService;

/**
 * «البدء من جديد» (owner, 30 Nov 2026; ADR-126). The system administrator deletes, for good:
 * <ul>
 * <li>chosen units with every unit under them, or every unit that may be deleted — with the people who belong only there,
 * their grants, the units' stationing, deployment areas, site links and settings, and every request that involves them;</li>
 * <li>every request of every kind;</li>
 * <li>one request, from its page.</li>
 * </ul>
 * A unit may be deleted when it was added in TMRKZ, or when it came from HR and the HR sync already retired it because the
 * HR source no longer has it (so the next sync cannot bring it back). A unit HR still has goes only with {@code stopHr} (owner,
 * 17 Dec 2026; ADR-136): the HR source is switched off in the same transaction, so a trial source cannot bring its units
 * back; once no HR unit is left, the HR people without any unit go too. The first-setup root, which carries the platform
 * accounts, and a unit where a platform account or the administrator himself holds a grant are never deleted.
 *
 * <p>What a deleted request put in force stays: a stationing record becomes a correction that names the deleted request, a
 * deployment area in force becomes a setup area, a booking stays without its request. Everything that existed only for the
 * request goes: stages, decisions, tasks, signatures, attachments, notifications, FYI copies and its workflow run.
 *
 * <p>A person is deleted when every link to a unit they have is inside the deleted units (platform accounts and the
 * administrator never). Someone other records still name as their author stays as that name, with no grants, and their
 * access is switched off. One audit line keeps who, when, why and what went; every preview runs the same deletion inside a
 * transaction that is rolled back, so its counts are exact.
 */
@Service
public class StartFreshService {

    private static final Logger log = LoggerFactory.getLogger(StartFreshService.class);

    /** The words the administrator types to confirm a deletion. */
    public static final String CONFIRM = "حذف نهائي";
    static final String ROOT_CODE = "LOCAL-ROOT";
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*");
    private static final String KEPT_REASON = "حُذفت وحدته («البدء من جديد»)";

    /** From this many people on, they are deleted in one step after one check of everything that names them (see purgePeople). */
    static final int BULK = 2000;

    /** {@code stopHr}: units HR still has may go too, and the HR source is switched off with them. */
    public record UnitsInput(List<String> unitIds, Boolean all, String reason, String confirm, Boolean stopHr) {
    }

    public record ConfirmInput(String reason, String confirm) {
    }

    public record ReasonInput(String reason) {
    }

    /** A unit and whether it may be deleted (refusal is null when it may). */
    record Unit(UUID id, String code, String name, UUID parentId, String source, String status, String refusal) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final RuntimeService runtime;
    private final HistoryService history;
    private final FileStore files;
    private final HrSyncService hr;

    public StartFreshService(JdbcClient jdbc, Clock clock, AuditService audit, TransactionTemplate tx, RuntimeService runtime,
                             HistoryService history, FileStore files, HrSyncService hr) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
        this.tx = tx;
        this.runtime = runtime;
        this.history = history;
        this.files = files;
        this.hr = hr;
    }

    // ---- who ---------------------------------------------------------------------------------------------------------

    /** The system administrator: configuration, and access management over every unit (as «مركز التحديث»). */
    public static boolean allowed(AccessContext ctx) {
        return ctx.has(Permission.CONFIGURE) && ctx.canEverywhere(Permission.MANAGE_ACCESS);
    }

    private static void requireAllowed(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        if (!ctx.canEverywhere(Permission.MANAGE_ACCESS)) {
            throw ApiException.forbidden("الحذف النهائي لمدير النظام: الإعدادات وإدارة الصلاحيات على كل الوحدات.");
        }
    }

    private static String reason(String r) {
        if (r == null || r.trim().length() < 5) {
            throw ApiException.validation("اذكر سبب الحذف (5 أحرف على الأقل).");
        }
        return r.trim();
    }

    private static void confirmed(String typed) {
        if (typed == null || !CONFIRM.equals(typed.trim())) {
            throw ApiException.validation("اكتب «" + CONFIRM + "» لتأكيد الحذف.");
        }
    }

    // ---- units: which may go -----------------------------------------------------------------------------------------

    /** Every unit with whether it may be deleted and, when not, why (the picker of «حذف الوحدات»). */
    public Map<String, Object> units(AccessContext ctx) {
        requireAllowed(ctx);
        Map<UUID, Unit> all = loadUnits(ctx, false);
        Map<UUID, List<UUID>> children = children(all);
        Set<UUID> whole = wholeSubtreesDeletable(all, children);
        Set<UUID> withHr = wholeSubtreesDeletable(loadUnits(ctx, true), children);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Unit u : all.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", u.id().toString());
            m.put("code", u.code());
            m.put("name", u.name());
            m.put("parentId", u.parentId() == null ? null : u.parentId().toString());
            m.put("source", u.source());
            m.put("status", u.status());
            m.put("deletable", u.refusal() == null);
            m.put("refusal", u.refusal() == null ? null : refusalText(u.refusal()));
            m.put("branchDeletable", whole.contains(u.id()));
            m.put("branchDeletableWithHr", withHr.contains(u.id()));
            out.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("units", out);
        m.put("hrSource", hr.sourceState());
        m.put("confirm", CONFIRM);
        return m;
    }

    /** {@code stopHr}: that HR still has a unit is no reason to keep it, because its source is switched off with the deletion. */
    private Map<UUID, Unit> loadUnits(AccessContext ctx, boolean stopHr) {
        Map<UUID, Unit> all = new LinkedHashMap<>();
        jdbc.sql("""
                select o.id, o.code, o.name, o.parent_id, o.source, o.status,
                       exists (select 1 from hr_unit h join hr_snapshot s on s.id = h.snapshot_id
                                where s.status = 'PUBLISHED' and h.external_id = o.source_external_id) as in_hr,
                       exists (select 1 from membership m join person p on p.id = m.person_id
                                where m.organization_id = o.id and (m.valid_to is null or m.valid_to > now())
                                  and (p.employee_no like 'PLATFORM-%' or p.id = :me)) as admin_grant
                  from organization o order by o.name, o.code""")
                .param("me", ctx.personId())
                .query((rs, n) -> {
                    String source = rs.getString("source");
                    String status = rs.getString("status");
                    String refusal = null;
                    if (ROOT_CODE.equals(rs.getString("code"))) {
                        refusal = "ROOT";
                    } else if (rs.getBoolean("admin_grant")) {
                        refusal = "ADMIN_GRANT";
                    } else if (stopHr) {
                        refusal = null;
                    } else if ("HR".equals(source) && rs.getBoolean("in_hr")) {
                        refusal = "HR";
                    } else if ("HR".equals(source) && !"RETIRED".equals(status)) {
                        refusal = "HR_ACTIVE";
                    }
                    return new Unit(Db.uuid(rs, "id"), rs.getString("code"), rs.getString("name"), Db.uuid(rs, "parent_id"),
                            source, status, refusal);
                })
                .list().forEach(u -> all.put(u.id(), u));
        return all;
    }

    static String refusalText(String code) {
        return switch (code) {
            case "ROOT" -> "الوحدة الجذرية للتهيئة الأولى: تحمل حسابات المنصة، فلا تُحذف.";
            case "ADMIN_GRANT" -> "فيها صلاحيات حساب المنصة أو صلاحياتك أنت: انقلها إلى وحدة أخرى أولاً.";
            case "HR" -> "وحدة من الموارد البشرية ما زالت في مصدرها وتعيدها المزامنة التالية: تُحذف مع إيقاف مصدر الموارد البشرية فقط.";
            case "HR_ACTIVE" -> "وحدة من الموارد البشرية لم توقفها المزامنة بعد: تُحذف مع إيقاف مصدر الموارد البشرية فقط.";
            case "UNDER" -> "تحتها وحدة لا تُحذف.";
            default -> code;
        };
    }

    private static Map<UUID, List<UUID>> children(Map<UUID, Unit> all) {
        Map<UUID, List<UUID>> kids = new HashMap<>();
        for (Unit u : all.values()) {
            if (u.parentId() != null && all.containsKey(u.parentId())) {
                kids.computeIfAbsent(u.parentId(), k -> new ArrayList<>()).add(u.id());
            }
        }
        return kids;
    }

    /** The units whose whole branch (the unit and everything under it) may be deleted. */
    private static Set<UUID> wholeSubtreesDeletable(Map<UUID, Unit> all, Map<UUID, List<UUID>> kids) {
        Map<UUID, Boolean> memo = new HashMap<>();
        Set<UUID> out = new HashSet<>();
        for (UUID id : all.keySet()) {
            if (whole(id, all, kids, memo, 0)) {
                out.add(id);
            }
        }
        return out;
    }

    private static boolean whole(UUID id, Map<UUID, Unit> all, Map<UUID, List<UUID>> kids, Map<UUID, Boolean> memo, int depth) {
        Boolean known = memo.get(id);
        if (known != null) {
            return known;
        }
        boolean ok = all.get(id).refusal() == null && depth < 64;
        if (ok) {
            for (UUID k : kids.getOrDefault(id, List.of())) {
                if (!whole(k, all, kids, memo, depth + 1)) {
                    ok = false;
                    break;
                }
            }
        }
        memo.put(id, ok);
        return ok;
    }

    private static List<UUID> subtree(UUID id, Map<UUID, List<UUID>> kids) {
        List<UUID> out = new ArrayList<>();
        Deque<UUID> todo = new ArrayDeque<>(List.of(id));
        Set<UUID> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            UUID u = todo.pop();
            if (seen.add(u)) {
                out.add(u);
                todo.addAll(kids.getOrDefault(u, List.of()));
            }
        }
        return out;
    }

    private static boolean stopHr(UnitsInput in) {
        return in != null && Boolean.TRUE.equals(in.stopHr());
    }

    /** The units a request names, or every unit that may go; refused with each reason when a chosen branch holds one that may not. */
    private Set<UUID> chosen(AccessContext ctx, UnitsInput in, Map<String, Object> out) {
        Map<UUID, Unit> all = loadUnits(ctx, stopHr(in));
        Map<UUID, List<UUID>> kids = children(all);
        Set<UUID> units = new LinkedHashSet<>();
        if (in != null && Boolean.TRUE.equals(in.all())) {
            Set<UUID> whole = wholeSubtreesDeletable(all, kids);
            units.addAll(whole);
            List<Map<String, Object>> kept = new ArrayList<>();
            for (Unit u : all.values()) {
                if (!whole.contains(u.id())) {
                    kept.add(Map.of("code", u.code(), "name", u.name(), "reason", refusalText(u.refusal() == null ? "UNDER" : u.refusal())));
                }
            }
            out.put("keptUnits", kept.size());
            out.put("keptSample", kept.stream().limit(30).toList());
            return units;
        }
        List<String> ids = in == null || in.unitIds() == null ? List.of() : in.unitIds();
        if (ids.isEmpty()) {
            throw ApiException.validation("اختر وحدة واحدة على الأقل، أو «كل الوحدات القابلة للحذف».");
        }
        List<String> problems = new ArrayList<>();
        for (String raw : ids) {
            UUID id;
            try {
                id = UUID.fromString(raw);
            } catch (IllegalArgumentException e) {
                throw ApiException.validation("معرّف وحدة غير صالح.");
            }
            if (!all.containsKey(id)) {
                throw ApiException.notFound();
            }
            for (UUID u : subtree(id, kids)) {
                Unit unit = all.get(u);
                if (unit.refusal() != null) {
                    problems.add("«" + unit.name() + "» (" + unit.code() + "): " + refusalText(unit.refusal()));
                }
                units.add(u);
            }
        }
        if (!problems.isEmpty()) {
            throw ApiException.validation("لا يُحذف الفرع المختار: " + problems.get(0), Map.of("problems", problems.stream().limit(50).toList()));
        }
        return units;
    }

    // ---- units: preview and delete -----------------------------------------------------------------------------------

    /** What deleting the chosen units would remove, counted by doing it and rolling it back. Nothing is kept. */
    public Map<String, Object> previewUnits(AccessContext ctx, UnitsInput in) {
        requireAllowed(ctx);
        return dryRun(() -> {
            Map<String, Object> out = new LinkedHashMap<>();
            Set<UUID> units = chosen(ctx, in, out);
            purgeUnits(ctx, units, stopHr(in), out);
            out.put("confirm", CONFIRM);
            return out;
        });
    }

    /** «حذف الوحدات»: the chosen units with their branches, or every unit that may go, and everything that goes with them. */
    public Map<String, Object> deleteUnits(AccessContext ctx, UnitsInput in) {
        requireAllowed(ctx);
        String why = reason(in == null ? null : in.reason());
        confirmed(in == null ? null : in.confirm());
        return tx.execute(s -> {
            Map<String, Object> out = new LinkedHashMap<>();
            Set<UUID> units = chosen(ctx, in, out);
            if (units.isEmpty()) {
                throw ApiException.validation("لا توجد وحدات قابلة للحذف.");
            }
            purgeUnits(ctx, units, stopHr(in), out);
            audit.recordAs(ctx.actor(), "UNITS_DELETED", "ORGANIZATION", units.size() == 1 ? units.iterator().next().toString() : "*",
                    String.valueOf(out.get("unitsLabel")), auditDetail(out), why);
            return out;
        });
    }

    private void purgeUnits(AccessContext ctx, Set<UUID> units, boolean stopHr, Map<String, Object> out) {
        purgeOn();
        String u = Db.ids(units);
        List<String> hrUnits = !stopHr ? List.of() : jdbc.sql("""
                select source_external_id from organization
                 where source = 'HR' and source_external_id is not null and id = any(string_to_array(:u, ',')::uuid[])""").param("u", u).query(String.class).list();
        boolean noHrLeft = !hrUnits.isEmpty() && jdbc.sql("select count(*) from organization where source = 'HR' and id <> all(string_to_array(:u, ',')::uuid[])")
                .param("u", u).query(Long.class).single() == 0;
        if (!hrUnits.isEmpty()) {
            out.put("hr", hr.stopForDeletion(hrUnits, noHrLeft)); // first: no synchronisation may run beside the deletion
        }
        List<Map<String, Object>> rows = jdbc.sql("select id, code, name from organization where id = any(string_to_array(:u, ',')::uuid[]) order by name for update")
                .param("u", u).query().listOfRows();
        out.put("units", rows.size());
        out.put("unitNames", rows.stream().limit(60).map(r -> r.get("name") + " (" + r.get("code") + ")").toList());
        out.put("unitsLabel", rows.size() == 1 ? (String) rows.get(0).get("name") : rows.size() + " وحدة");

        // the people: everyone with a link to these units; those linked nowhere else (never a platform account or oneself) go.
        // They are kept in tables of this transaction, not in lists: a trial HR source may have brought 200,000 of them.
        jdbc.sql("create temporary table purge_linked(id uuid primary key) on commit drop").update();
        jdbc.sql("create temporary table purge_people(id uuid primary key) on commit drop").update();
        int linked = jdbc.sql("""
                insert into purge_linked
                select person_id from membership where organization_id = any(string_to_array(:u, ',')::uuid[])
                union select person_id from affiliation where organization_id = any(string_to_array(:u, ',')::uuid[])
                union select person_id from unit_member where organization_id = any(string_to_array(:u, ',')::uuid[])""")
                .param("u", u).update();
        // with the last HR unit go the HR people who have no unit at all: their source no longer exists here
        int people = jdbc.sql("""
                insert into purge_people
                select p.id from person p
                 where (p.id in (select id from purge_linked) or (:noHr and p.source = 'HR')) and p.id <> :me and p.employee_no not like 'PLATFORM-%'
                   and not exists (select 1 from membership m where m.person_id = p.id and (m.valid_to is null or m.valid_to > now())
                                     and m.organization_id <> all(string_to_array(:u, ',')::uuid[]))
                   and not exists (select 1 from affiliation a where a.person_id = p.id and (a.valid_to is null or a.valid_to > now())
                                     and a.organization_id <> all(string_to_array(:u, ',')::uuid[]))
                   and not exists (select 1 from unit_member x where x.person_id = p.id and x.ended_at is null
                                     and x.organization_id <> all(string_to_array(:u, ',')::uuid[]))""")
                .param("noHr", noHrLeft).param("me", ctx.personId()).param("u", u).update();
        int moved = jdbc.sql("select count(*) from purge_linked where id not in (select id from purge_people)").query(Integer.class).single();
        jdbc.sql("analyze purge_people").update();

        // the requests that involve these units or were made by these people
        Set<UUID> memberships = new LinkedHashSet<>(jdbc.sql("""
                select id from membership where organization_id = any(string_to_array(:u, ',')::uuid[]) or person_id in (select id from purge_people)""")
                .param("u", u).query(UUID.class).list());
        String m = Db.ids(memberships);
        Set<UUID> delegations = new LinkedHashSet<>(jdbc.sql("""
                select id from delegation where membership_id = any(string_to_array(:m, ',')::uuid[])
                    or delegator_id in (select id from purge_people) or delegate_id in (select id from purge_people)""")
                .param("m", m).query(UUID.class).list());
        String d = Db.ids(delegations);
        Set<UUID> restationing = jdbc.sql("""
                select id from restationing_request where requesting_unit_id = any(string_to_array(:u, ',')::uuid[])
                    or requester_id in (select id from purge_people)
                union select request_id from restationing_stage where unit_id = any(string_to_array(:u, ',')::uuid[])
                    or via_delegation = any(string_to_array(:d, ',')::uuid[])
                union select request_id from deployment_area where request_id is not null and organization_id = any(string_to_array(:u, ',')::uuid[])
                union select r.id from restationing_request r
                 where exists (select 1 from jsonb_array_elements_text(case when jsonb_typeof(r.content->'scope') = 'array' then r.content->'scope' else '[]'::jsonb end) x
                                where x.value = any(string_to_array(:u, ',')))""")
                .param("u", u).param("d", d).query(UUID.class).list().stream().collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Set<UUID> requests = jdbc.sql("""
                select id from request where owner_org_id = any(string_to_array(:u, ',')::uuid[]) or created_by in (select id from purge_people)
                union select request_id from request_participant where organization_id = any(string_to_array(:u, ',')::uuid[])
                union select request_id from task_assignment where target_org_id = any(string_to_array(:u, ',')::uuid[])
                union select request_id from decision where actor_org_id = any(string_to_array(:u, ',')::uuid[])
                    or via_delegation_id = any(string_to_array(:d, ',')::uuid[])
                union select request_id from execution_task where target_org_id = any(string_to_array(:u, ',')::uuid[])
                union select request_id from task_reassignment where routed_to_org = any(string_to_array(:u, ',')::uuid[])
                union select request_id from signing_job where organization_id = any(string_to_array(:u, ',')::uuid[])
                union select request_id from decision_communication where recipient_org_id = any(string_to_array(:u, ',')::uuid[])
                union select request_id from request_relocation where organization_id = any(string_to_array(:u, ',')::uuid[])
                union select request_id from access_request where unit_org_id = any(string_to_array(:u, ',')::uuid[])
                    or person_id in (select id from purge_people)""")
                .param("u", u).param("d", d).query(UUID.class).list().stream().collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Map<String, Object> rq = new LinkedHashMap<>();
        purgeRestationing(restationing, rq);
        purgeGeneric(requests, rq);
        rq.put("siteDeletion", jdbc.sql("delete from site_deletion_request where requested_by in (select id from purge_people) or decided_by in (select id from purge_people)")
                .update());
        out.put("requests", rq);

        // what the units hold
        int areas = jdbc.sql("""
                delete from deployment_area where organization_id = any(string_to_array(:u, ',')::uuid[])
                   or stationing_id in (select id from org_stationing where organization_id = any(string_to_array(:u, ',')::uuid[]))""")
                .param("u", u).update();
        int stationing = jdbc.sql("delete from org_stationing where organization_id = any(string_to_array(:u, ',')::uuid[]) and base_id is not null").param("u", u).update();
        stationing += jdbc.sql("delete from org_stationing where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        out.put("stationing", stationing);
        out.put("deploymentAreas", areas);
        jdbc.sql("delete from stationing_outbox where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        out.put("siteLinks", jdbc.sql("delete from site_link where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update());
        List<String> orphanSites = jdbc.sql("""
                select distinct s.code || ' ' || s.name from site s join site_responsibility r on r.site_id = s.id
                 where r.organization_id = any(string_to_array(:u, ',')::uuid[])
                   and not exists (select 1 from site_responsibility o where o.site_id = s.id and o.organization_id <> all(string_to_array(:u, ',')::uuid[]))
                 order by 1""").param("u", u).query(String.class).list();
        jdbc.sql("delete from site_responsibility where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        out.put("sitesWithoutUnit", orphanSites);

        // grants and settings
        Set<UUID> scopeOwners = new HashSet<>(jdbc.sql("""
                select distinct m.person_id from membership_scope_target t join membership m on m.id = t.membership_id
                 where t.kind = 'ORGANIZATION' and t.target_id = any(string_to_array(:u, ',')::uuid[])""").param("u", u).query(UUID.class).list());
        jdbc.sql("""
                delete from membership_scope_target where membership_id = any(string_to_array(:m, ',')::uuid[])
                    or (kind = 'ORGANIZATION' and target_id = any(string_to_array(:u, ',')::uuid[]))""").param("m", m).param("u", u).update();
        jdbc.sql("delete from delegation where id = any(string_to_array(:d, ',')::uuid[])").param("d", d).update();
        jdbc.sql("update membership set sponsor_id = null where sponsor_id = any(string_to_array(:m, ',')::uuid[]) and id <> all(string_to_array(:m, ',')::uuid[])")
                .param("m", m).update();
        out.put("grants", jdbc.sql("delete from membership where id = any(string_to_array(:m, ',')::uuid[])").param("m", m).update());
        jdbc.sql("delete from affiliation where organization_id = any(string_to_array(:u, ',')::uuid[]) or person_id in (select id from purge_people)")
                .param("u", u).update();
        jdbc.sql("delete from unit_member where organization_id = any(string_to_array(:u, ',')::uuid[]) or person_id in (select id from purge_people)")
                .param("u", u).update();
        jdbc.sql("delete from unit_grant where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("delete from duty_permit where organization_id = any(string_to_array(:u, ',')::uuid[]) or person_id in (select id from purge_people)")
                .param("u", u).update();
        jdbc.sql("delete from fyi_designation where unit_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("delete from fyi_main_command where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("delete from restationing_fyi where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("delete from request_fyi where organization_id = any(string_to_array(:u, ',')::uuid[]) or person_id in (select id from purge_people)")
                .param("u", u).update();
        jdbc.sql("delete from org_responsibility_rule where responsible_org_id = any(string_to_array(:u, ',')::uuid[]) or scope_org_id = any(string_to_array(:u, ',')::uuid[])")
                .param("u", u).update();
        jdbc.sql("delete from org_unit_symbol where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("""
                update request_relocation set rule_id = null
                 where rule_id in (select id from placement_rule where organization_id = any(string_to_array(:u, ',')::uuid[]))""").param("u", u).update();
        jdbc.sql("delete from placement_rule where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("delete from position_seat where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("delete from unit_attachment where unit_id = any(string_to_array(:u, ',')::uuid[]) or host_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("delete from provider_unit where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        String bookings = "select id from reservation where organization_id = any(string_to_array(:u, ',')::uuid[])";
        jdbc.sql("update request set target_reservation_id = null where target_reservation_id in (" + bookings + ")").param("u", u).update();
        jdbc.sql("delete from reservation_lock where reservation_id in (" + bookings + ")").param("u", u).update();
        jdbc.sql("delete from reservation_change where reservation_id in (" + bookings + ")").param("u", u).update();
        jdbc.sql("delete from reservation where organization_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();
        jdbc.sql("""
                delete from unit_ops_route_target where organization_id = any(string_to_array(:u, ',')::uuid[])
                    or route_id in (select id from unit_ops_route where command_org_id = any(string_to_array(:u, ',')::uuid[]))""").param("u", u).update();
        jdbc.sql("delete from unit_ops_route where command_org_id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();

        // the people who belonged only here
        // whose grants changed: with many people one entry stands for everyone (each entry is read one by one otherwise)
        Set<UUID> touched = new LinkedHashSet<>(scopeOwners);
        if (linked <= BULK) {
            touched.addAll(jdbc.sql("select id from purge_linked").query(UUID.class).list());
        } else {
            jdbc.sql("insert into authz_change(person_id, source) values (null, 'start-fresh:grants')").update();
        }
        Map<String, Object> pp = purgePeople(people);
        pp.put("moved", moved);
        out.put("people", pp);

        // the units, branches whole (the parent links are checked when the statement ends)
        jdbc.sql("delete from organization where id = any(string_to_array(:u, ',')::uuid[])").param("u", u).update();

        // OpenFGA follows: the unit tree, and the grants of everyone whose grants changed
        authzChanged(touched, true);
    }

    // ---- people ------------------------------------------------------------------------------------------------------

    /**
     * Deletes the people's own records (sign-in links, sessions, notifications, support cases, delegations…), then each person
     * nothing kept still names; a person other records still name stays as that name, with access switched off.
     */
    private Map<String, Object> purgePeople(int people) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (people == 0) {
            out.put("deleted", 0);
            out.put("keptAsNames", 0);
            out.put("keptSample", List.of());
            return out;
        }
        for (String own : List.of("user_session", "identity_link", "person_directory_profile", "notification", "idempotency_record", "support_seat")) {
            jdbc.sql("delete from " + own + " where person_id in (select id from purge_people)").update();
        }
        jdbc.sql("delete from export_job where requested_by in (select id from purge_people)").update();
        // their file readings (ADR-147) go with their files; one a registered site came from stays as its reference
        String readings = "select r.id from file_reading r where r.created_by in (select id from purge_people) and not exists "
                + "(select 1 from site_source_file s join file_reading_file f on f.id = s.file_id where f.reading_id = r.id)";
        List<String> read = jdbc.sql("select f.storage_key from file_reading_file f where f.reading_id in (" + readings + ") union select k from file_reading_file f, "
                + "jsonb_array_elements(f.pages) p, jsonb_array_elements_text(p->'pictures') k where f.reading_id in (" + readings + ")").query(String.class).list();
        jdbc.sql("delete from file_reading where id in (" + readings + ")").update();
        afterCommitDeleteFiles(read);
        String cases = "select id from support_case where requester_id in (select id from purge_people)";
        jdbc.sql("delete from support_event where case_id in (" + cases + ")").update();
        jdbc.sql("delete from support_message where case_id in (" + cases + ")").update();
        jdbc.sql("delete from support_case where requester_id in (select id from purge_people)").update();
        jdbc.sql("delete from membership_scope_target where membership_id in (select id from membership where person_id in (select id from purge_people))").update();
        jdbc.sql("delete from membership where person_id in (select id from purge_people)").update();

        boolean bulk = people > BULK && mayBulk();
        if (bulk) {
            // nobody may start naming one of these people between the check and the deletion below
            jdbc.sql("lock table person in exclusive mode").update();
        }
        Set<UUID> named = stillNamed();
        if (!named.isEmpty()) {
            jdbc.sql("delete from purge_people where id = any(string_to_array(:k, ',')::uuid[])").param("k", Db.ids(named)).update();
        }
        int deleted;
        if (bulk) {
            // PostgreSQL would ask each of the hundred tables that can name a person once for every person (200,000 people: over five
            // minutes, measured); stillNamed has just asked the same tables, from the same catalogue, once for all of them.
            jdbc.sql("set local session_replication_role = replica").update();
            deleted = jdbc.sql("delete from person where id in (select id from purge_people)").update();
            jdbc.sql("set local session_replication_role = origin").update();
        } else {
            deleted = jdbc.sql("delete from person where id in (select id from purge_people)").update();
        }
        List<String> keptNames = List.of();
        if (!named.isEmpty()) {
            jdbc.sql("""
                    update person set access_disabled = true, access_disabled_reason = :why
                     where id = any(string_to_array(:k, ',')::uuid[])""").param("why", KEPT_REASON).param("k", Db.ids(named)).update();
            keptNames = jdbc.sql("select display_name from person where id = any(string_to_array(:k, ',')::uuid[]) order by display_name limit 20")
                    .param("k", Db.ids(named)).query(String.class).list();
        }
        out.put("deleted", deleted);
        out.put("keptAsNames", named.size());
        out.put("keptSample", keptNames);
        return out;
    }

    /** Only the database's owner account may delete in one step; any other account takes the ordinary, slower way. */
    private boolean mayBulk() {
        return jdbc.sql("select rolsuper from pg_roles where rolname = current_user").query(Boolean.class).single();
    }

    /** The people any row still names through a foreign key (read from the catalogue, so a new table is covered too). */
    private Set<UUID> stillNamed() {
        List<String> columns = jdbc.sql("""
                select c.conrelid::regclass::text || '.' || a.attname from pg_constraint c
                  join pg_attribute a on a.attrelid = c.conrelid and a.attnum = any(c.conkey)
                 where c.contype = 'f' and c.confrelid = 'person'::regclass order by 1""").query(String.class).list();
        List<String> parts = new ArrayList<>();
        for (String tc : columns) {
            String[] x = tc.split("\\.");
            if (x.length != 2 || !IDENTIFIER.matcher(x[0]).matches() || !IDENTIFIER.matcher(x[1]).matches()) {
                throw new IllegalStateException("a column that names people cannot be read: " + tc);
            }
            parts.add("select " + x[1] + " as id from " + x[0] + " where " + x[1] + " in (select id from purge_people)");
        }
        if (parts.isEmpty()) {
            return new HashSet<>();
        }
        return new HashSet<>(jdbc.sql("select distinct id from (" + String.join(" union all ", parts) + ") q").query(UUID.class).list());
    }

    // ---- requests ----------------------------------------------------------------------------------------------------

    /** What «حذف جميع الطلبات» would remove and keep, counted by doing it and rolling it back. */
    public Map<String, Object> previewRequests(AccessContext ctx) {
        requireAllowed(ctx);
        return dryRun(() -> {
            Map<String, Object> out = purgeAllRequests();
            out.put("confirm", CONFIRM);
            return out;
        });
    }

    /** «حذف جميع الطلبات»: every request of every kind; what they put in force stays. */
    public Map<String, Object> deleteAllRequests(AccessContext ctx, ConfirmInput in) {
        requireAllowed(ctx);
        String why = reason(in == null ? null : in.reason());
        confirmed(in == null ? null : in.confirm());
        return tx.execute(s -> {
            Map<String, Object> out = purgeAllRequests();
            audit.recordAs(ctx.actor(), "REQUESTS_DELETED", "REQUEST", "*", "جميع الطلبات", auditDetail(out), why);
            return out;
        });
    }

    private Map<String, Object> purgeAllRequests() {
        purgeOn();
        Map<String, Object> out = new LinkedHashMap<>();
        Set<UUID> restationing = new LinkedHashSet<>(jdbc.sql("select id from restationing_request").query(UUID.class).list());
        Set<UUID> requests = new LinkedHashSet<>(jdbc.sql("select id from request").query(UUID.class).list());
        Set<UUID> people = new LinkedHashSet<>(jdbc.sql("""
                select person_id from access_request union select created_by from request union select requester_id from restationing_request""")
                .query(UUID.class).list());
        purgeRestationing(restationing, out);
        purgeGeneric(requests, out);
        out.put("siteDeletion", jdbc.sql("delete from site_deletion_request").update());
        authzChanged(people, false);
        return out;
    }

    /** «حذف الطلب» of a re-stationing, deployment-area or site request, in any state, from its page. */
    public Map<String, Object> deleteRestationing(AccessContext ctx, UUID id, ReasonInput in) {
        requireAllowed(ctx);
        String why = reason(in == null ? null : in.reason());
        return tx.execute(s -> {
            purgeOn();
            Map<String, Object> r = jdbc.sql("select number, state, requesting_unit_id, requester_id from restationing_request where id = :id for update")
                    .param("id", id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
            Map<String, Object> out = new LinkedHashMap<>();
            purgeRestationing(new LinkedHashSet<>(List.of(id)), out);
            authzChanged(List.of((UUID) r.get("requester_id")), false);
            out.put("number", r.get("number"));
            Map<String, Object> detail = auditDetail(out);
            detail.put("state", r.get("state"));
            detail.put("unitId", String.valueOf(r.get("requesting_unit_id")));
            audit.recordAs(ctx.actor(), "RESTATIONING_REQUEST_DELETED", "RESTATIONING_REQUEST", id.toString(), (String) r.get("number"), detail, why);
            return out;
        });
    }

    /** «حذف الطلب» of any other request (bookings, site registration, permission requests), in any state. */
    public Map<String, Object> deleteRequest(AccessContext ctx, UUID id, ReasonInput in) {
        requireAllowed(ctx);
        String why = reason(in == null ? null : in.reason());
        return tx.execute(s -> {
            purgeOn();
            Map<String, Object> r = jdbc.sql("select number, status, type_code, created_by from request where id = :id for update")
                    .param("id", id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
            List<UUID> asker = jdbc.sql("select person_id from access_request where request_id = :id").param("id", id).query(UUID.class).list();
            Map<String, Object> out = new LinkedHashMap<>();
            purgeGeneric(new LinkedHashSet<>(List.of(id)), out);
            List<UUID> people = new ArrayList<>(asker);
            people.add((UUID) r.get("created_by"));
            authzChanged(people, false);
            out.put("number", r.get("number"));
            Map<String, Object> detail = auditDetail(out);
            detail.put("status", r.get("status"));
            detail.put("type", r.get("type_code"));
            audit.recordAs(ctx.actor(), "REQUEST_DELETED", "REQUEST", id.toString(), (String) r.get("number"), detail, why);
            return out;
        });
    }

    /**
     * The re-stationing requests (with the extensions made on them): the stationing they put in force stays as a correction that
     * names the request, a deployment area in force stays as a setup area; the rest of each request goes.
     */
    private void purgeRestationing(Set<UUID> chosen, Map<String, Object> out) {
        Set<UUID> ids = new LinkedHashSet<>(chosen);
        if (!ids.isEmpty()) {
            // the extensions of a deleted request go with it
            ids.addAll(jdbc.sql("""
                    with recursive t as (select id from restationing_request where parent_request_id = any(string_to_array(:ids, ',')::uuid[])
                      union select r.id from restationing_request r join t on r.parent_request_id = t.id)
                    select id from t""").param("ids", Db.ids(chosen)).query(UUID.class).list());
        }
        String in = Db.ids(ids);
        int converted = ids.isEmpty() ? 0 : jdbc.sql("""
                update org_stationing x set origin = 'CORRECTION', request_id = null,
                       reference = coalesce(nullif(x.reference, '') || ' · ', '') || 'من الطلب ' || r.number || ' (حُذف الطلب)'
                  from restationing_request r where r.id = x.request_id and x.request_id = any(string_to_array(:ids, ',')::uuid[])""")
                .param("ids", in).update();
        int areasKept = ids.isEmpty() ? 0 : jdbc.sql("""
                update deployment_area set origin = 'SETUP', request_id = null
                 where request_id = any(string_to_array(:ids, ',')::uuid[]) and organization_id is not null and stationing_id is not null""")
                .param("ids", in).update();
        int areasGone = ids.isEmpty() ? 0 : jdbc.sql("delete from deployment_area where request_id = any(string_to_array(:ids, ',')::uuid[])").param("ids", in).update();
        if (!ids.isEmpty()) {
            for (String child : List.of("restationing_action", "restationing_route_skip", "restationing_stage", "restationing_revision", "restationing_fyi")) {
                jdbc.sql("delete from " + child + " where request_id = any(string_to_array(:ids, ',')::uuid[])").param("ids", in).update();
            }
            jdbc.sql("""
                    delete from notification where link like '#restationing/%'
                       and substring(link from 15 for 36) = any(string_to_array(:ids, ','))""").param("ids", in).update();
            jdbc.sql("delete from restationing_request where id = any(string_to_array(:ids, ',')::uuid[])").param("ids", in).update();
        }
        add(out, "restationing", ids.size());
        add(out, "stationingKept", converted);
        add(out, "deploymentAreasKept", areasKept);
        add(out, "deploymentAreasDeleted", areasGone);
    }

    /**
     * The other requests: decisions, tasks, signatures, revisions, attachments (their files once nothing else uses them),
     * notifications and the workflow run go; a booking a request made stays without it.
     */
    private void purgeGeneric(Set<UUID> ids, Map<String, Object> out) {
        if (ids.isEmpty()) {
            add(out, "other", 0);
            add(out, "access", 0);
            add(out, "bookingsKept", 0);
            return;
        }
        String in = Db.ids(ids);
        String r = "any(string_to_array(:ids, ',')::uuid[])";
        int access = jdbc.sql("select count(*) from access_request where request_id = " + r).param("ids", in).query(Integer.class).single();
        List<String> processes = jdbc.sql("select process_instance_id from request where process_instance_id is not null and id = " + r)
                .param("ids", in).query(String.class).list();
        List<String> keys = jdbc.sql("select distinct storage_key from attachment where storage_key is not null and request_id = " + r)
                .param("ids", in).query(String.class).list();
        jdbc.sql("update request set target_reservation_id = null where id = " + r).param("ids", in).update();
        int bookings = jdbc.sql("update reservation set request_id = null, request_revision = null where request_id = " + r).param("ids", in).update();
        String jobs = "select id from signing_job where request_id = " + r;
        jdbc.sql("delete from validation_report where signing_job_id in (" + jobs + ")").param("ids", in).update();
        jdbc.sql("delete from signature_evidence where signing_job_id in (" + jobs + ")").param("ids", in).update();
        for (String t : List.of("reservation_change", "approval_document", "signing_job", "decision_communication", "decision", "task_reassignment",
                "execution_task", "task_assignment", "attachment", "notification", "request_flow_end", "request_fyi", "request_participant",
                "request_relocation", "request_resource", "request_revision", "request_route_skip", "access_request")) {
            jdbc.sql("delete from " + t + " where request_id = " + r).param("ids", in).update();
        }
        jdbc.sql("delete from request where id = " + r).param("ids", in).update();
        for (String pi : processes) {
            if (runtime.createProcessInstanceQuery().processInstanceId(pi).count() > 0) {
                runtime.deleteProcessInstance(pi, "REQUEST_DELETED");
            }
            if (history.createHistoricProcessInstanceQuery().processInstanceId(pi).count() > 0) {
                history.deleteHistoricProcessInstance(pi);
            }
        }
        afterCommitDeleteFiles(keys);
        add(out, "other", ids.size() - access);
        add(out, "access", access);
        add(out, "bookingsKept", bookings);
    }

    private void afterCommitDeleteFiles(List<String> keys) {
        if (keys.isEmpty() || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (String key : keys) {
                    try {
                        boolean used = jdbc.sql("select exists (select 1 from attachment where storage_key = :k) or exists (select 1 from file_reading_file "
                                + "where storage_key = :k or pages @> jsonb_build_array(jsonb_build_object('pictures', jsonb_build_array(cast(:k as text)))))").param("k", key).query(Boolean.class).single();
                        if (!used) {
                            files.delete(key);
                        }
                    } catch (RuntimeException e) {
                        log.warn("Attachment file {} kept after its request was deleted: {}", key, e.getMessage());
                    }
                }
            }
        });
    }

    // ---- shared ------------------------------------------------------------------------------------------------------

    /** Only this transaction may delete units and append-only request history (V70). */
    private void purgeOn() {
        jdbc.sql("select set_config('tmrkz.purge', 'on', true)").query().singleRow();
    }

    /** OpenFGA follows the deletion: each person's grants again, and the unit tree when units went. */
    private void authzChanged(Collection<UUID> people, boolean structure) {
        for (UUID person : new LinkedHashSet<>(people)) {
            if (person != null) {
                jdbc.sql("insert into authz_change(person_id, source) values (:p, 'start-fresh')").param("p", person).update();
            }
        }
        if (structure) {
            jdbc.sql("insert into authz_change(person_id, source) values (null, 'start-fresh:structure')").update();
        }
    }

    private Map<String, Object> dryRun(java.util.function.Supplier<Map<String, Object>> work) {
        Map<String, Object> out = tx.execute(s -> {
            Map<String, Object> m = work.get();
            s.setRollbackOnly();
            return m;
        });
        out.put("preview", true);
        out.put("at", clock.instant().toString());
        return out;
    }

    private static void add(Map<String, Object> out, String key, int n) {
        out.merge(key, n, (a, b) -> (Integer) a + (Integer) b);
    }

    private static Map<String, Object> auditDetail(Map<String, Object> out) {
        Map<String, Object> d = new LinkedHashMap<>(out);
        d.remove("unitsLabel");
        d.remove("confirm");
        return d;
    }

    Instant now() {
        return clock.instant();
    }
}
