package ae.mover.requests;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.authz.GrantAdminService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.common.Hashing;
import ae.mover.common.Json;
import ae.mover.common.RequestNumbers;
import ae.mover.forms.FormService;
import ae.mover.outbox.OutboxService;
import ae.mover.policy.PolicyService;
import ae.mover.requests.Commands.DecisionInput;
import ae.mover.security.EmploymentContextResolver;
import ae.mover.workflow.TaskSync;
import ae.mover.workflow.WorkflowService;

/**
 * Asking for permissions (ADR-044, as in the movement programme). Any person who signs in may ask for themselves, and only for what
 * the system administrator shows to everyone; the unit's access manager may add what is kept for them. The request runs through the
 * chart drawn for its type: a reviewer advises, and only the final approval grants.
 * What was asked, advised and granted are kept apart. A person has one open request at a time.
 */
@Service
public class AccessRequestService {

    /** What can ever be offered: applies at the person's unit, and hands out no administration. A request never makes a system role. */
    /** A role offered for request: not over everything, managing nothing, and giving something — an emptied role never (ADR-078). */
    private static final String OFFERABLE = "r.scope <> 'ALL' and not (r.permissions && cast(array['CONFIGURE','MANAGE_ACCESS'] as text[]))"
            + " and cardinality(r.permissions) > 0";
    private static final String EVERYONE = "EVERYONE";
    private static final String MANAGER = "MANAGER";
    /** Shown to the person asking, not requestable by them (V45, owner §36): the reviewer or the final approver may add it. */
    private static final String SHOWN = "SHOWN";

    /**
     * Where a permission reaches (ADR-045): UNIT «وحدتي فقط», UNIT_TREE «وحدتي والوحدات التابعة», UNITS «وحدات محددة», SITES
     * «مواقع محددة». ALL «النظام بالكامل» is never asked for: only a global access manager may give it at the final approval.
     */
    public record Scope(String mode, List<UUID> ids) {
    }

    public record NewRequest(List<String> roles, String reason, Scope scope) {
    }

    /**
     * A decision. {@code REROUTE}: the person's unit changed since they asked — the same request starts over at their current
     * unit (owner, LDAP first login §24). At the final step {@code grants} sets each role's own scope and validity (§14); a
     * {@code fingerprint}, when sent, is the one the preview of exactly those grants returned (§15) and anything changed since is
     * refused. Without {@code grants}, one scope for all the roles: the same plan, checked and written the same way.
     */
    public record Decide(String taskId, String decision, List<String> roles, String note, Scope scope, Boolean recommendReject,
                         List<GrantAdminService.AccessGrantSpec> grants, String fingerprint) {

        public Decide(String taskId, String decision, List<String> roles, String note, Scope scope, Boolean recommendReject) {
            this(taskId, decision, roles, note, scope, recommendReject, null, null);
        }
    }

    /** «الصلاحيات التي ستصبح فعالة»: what the final approval of these grants would write, before it does. */
    public record Preview(String taskId, List<GrantAdminService.AccessGrantSpec> grants) {
    }

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final FormService forms;
    private final WorkflowService workflows;
    private final PolicyService policies;
    private final RuntimeService runtime;
    private final TaskSync taskSync;
    private final AuditService audit;
    private final OutboxService outbox;
    private final DecisionService decisions;
    private final org.springframework.transaction.support.TransactionTemplate apart;
    private final EmploymentContextResolver employment;
    private final GrantAdminService grants;
    private final ae.mover.hr.HrPeopleService hrPeople;
    private final ae.mover.workflow.PlaceResolver places;
    private final ae.mover.access.SeparationOfDuties separation;

    public AccessRequestService(JdbcClient jdbc, Json json, Clock clock, FormService forms, WorkflowService workflows, PolicyService policies,
                                RuntimeService runtime, TaskSync taskSync, AuditService audit, OutboxService outbox, DecisionService decisions,
                                org.springframework.transaction.PlatformTransactionManager transactions, EmploymentContextResolver employment,
                                GrantAdminService grants, AccessPathDefault accessPath, ae.mover.hr.HrPeopleService hrPeople,
                                ae.mover.workflow.PlaceResolver places, ae.mover.access.SeparationOfDuties separation) {
        this.hrPeople = hrPeople;
        this.places = places;
        this.separation = separation;
        this.accessPath = accessPath;
        this.employment = employment;
        this.grants = grants;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.forms = forms;
        this.workflows = workflows;
        this.policies = policies;
        this.runtime = runtime;
        this.taskSync = taskSync;
        this.audit = audit;
        this.outbox = outbox;
        this.decisions = decisions;
        // an audit that must survive the refusal it explains (the unit changed at the final approval)
        this.apart = new org.springframework.transaction.support.TransactionTemplate(transactions);
        this.apart.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private final AccessPathDefault accessPath;

    /** The active access request type; created with its standard route on first need unless the owner said «لا» (ADR-114). */
    private String accessType() {
        String sql = "select code from request_type where active and kind = 'ACCESS' order by sort_order limit 1";
        String code = jdbc.sql(sql).query(String.class).optional().orElse(null);
        if (code == null && accessPath.ensure()) {
            code = jdbc.sql(sql).query(String.class).optional().orElse(null);
        }
        return code;
    }

    /**
     * The person's unit, by the one rule of {@link EmploymentContextResolver} (ADR-068): Oracle's posting while Oracle is in force;
     * before, the directory's Unit ID matched to an active unit; with neither, the unit they were added to (ADR-061).
     */
    private UUID unitOf(UUID person) {
        return employment.unitOf(person);
    }

    /** Why a person has no unit to ask for, in the owner's words (LDAP specification §5). */
    private ApiException noUnit(UUID person) {
        if (!employment.of(person).unitConfigured()) {
            return ApiException.validation("تم التحقق من هويتك، لكن وحدتك التنظيمية غير مهيأة في النظام؛ لا يُقدَّم طلب الصلاحية حتى تُهيأ."
                    + " راجع مسؤول الصلاحيات.", Map.of("reason", "UNIT_NOT_CONFIGURED"));
        }
        return ApiException.validation("لم تُحدَّد وحدتك بعد؛ اطلب من مدير النظام إضافتك إلى وحدتك، ثم أرسل الطلب.");
    }

    /** An account stopped from «بطاقة الحساب»: nothing given to it takes effect, so nothing is asked for (ADR-175). */
    private boolean stopped(UUID person) {
        return jdbc.sql("select access_disabled from person where id = :p").param("p", person).query(Boolean.class).single();
    }

    private void requireNotStopped(UUID person) {
        if (stopped(person)) {
            throw ApiException.validation("حسابك موقوف في تمركز؛ راجع مسؤول الصلاحيات لتفعيله.", Map.of("reason", "ACCOUNT_STOPPED"));
        }
    }

    private String orgName(UUID id) {
        return id == null ? null : jdbc.sql("select name from organization where id = :id").param("id", id).query(String.class).optional().orElse(null);
    }

    private List<Map<String, String>> labelled(List<String> codes) {
        Map<String, String> names = new HashMap<>();
        if (!codes.isEmpty()) {
            jdbc.sql("select code, name from role_def where code = any(string_to_array(:c, ','))").param("c", String.join(",", codes))
                    .query((rs, n) -> names.put(rs.getString(1), rs.getString(2))).list();
        }
        return codes.stream().filter(names::containsKey).map(c -> Map.of("code", c, "name", names.get(c))).toList();
    }

    private List<String> offered(String audience) {
        return jdbc.sql("select r.code from access_request_offer o join role_def r on r.code = o.role_code where o.audience = :a and " + OFFERABLE + " order by r.sort_order, r.code")
                .param("a", audience).query(String.class).list();
    }

    /** The system administrator's list: every role that can be offered, and to whom it is now. */
    public List<Map<String, Object>> offer(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.sql("""
                select r.code, r.name, o.audience, o.description, array_to_string(o.scope_modes, ',') as scope_modes, o.default_scope
                from role_def r left join access_request_offer o on o.role_code = r.code where""" + " " + OFFERABLE + " order by r.sort_order, r.code")
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("code", rs.getString("code"));
                    m.put("name", rs.getString("name"));
                    m.put("audience", rs.getString("audience"));
                    m.put("description", rs.getString("description"));
                    m.put("scopeModes", list(rs.getString("scope_modes")));
                    m.put("defaultScope", rs.getString("default_scope"));
                    return m;
                }).list().forEach(out::add);
        return out;
    }

    private static final List<String> SCOPE_MODES = List.of("UNIT", "UNIT_TREE", "UNITS", "SITES");

    /**
     * The roles shown to a new person, with how the system administrator describes them and the scopes they allow; those
     * shown for information only (SHOWN) carry {@code requestable: false}.
     */
    private List<Map<String, Object>> requestable() {
        return jdbc.sql("""
                select r.code, r.name, o.audience, o.description, array_to_string(o.scope_modes, ',') as scope_modes, o.default_scope
                from access_request_offer o join role_def r on r.code = o.role_code where o.audience in ('EVERYONE', 'SHOWN') and""" + " " + OFFERABLE
                + " order by r.sort_order, r.code").query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("code", rs.getString("code"));
                    m.put("name", rs.getString("name"));
                    m.put("description", rs.getString("description"));
                    m.put("scopeModes", list(rs.getString("scope_modes")));
                    m.put("defaultScope", rs.getString("default_scope"));
                    m.put("requestable", EVERYONE.equals(rs.getString("audience")));
                    return m;
                }).list();
    }

    /** A scope asked for must be one every chosen role allows (a role with no list allows all four). */
    private void requireAllowedScope(List<String> roles, Scope scope) {
        if (scope == null || scope.mode() == null || roles.isEmpty()) {
            return;
        }
        for (String code : roles) {
            List<String> modes = list(jdbc.sql("select array_to_string(scope_modes, ',') from access_request_offer where role_code = :c")
                    .param("c", code).query(String.class).optional().orElse(null));
            if (!modes.isEmpty() && !modes.contains(scope.mode())) {
                throw ApiException.validation("هذا النطاق غير متاح لإحدى الصلاحيات المطلوبة؛ اختر من النطاقات المعروضة.");
            }
        }
    }

    /** Replaces the list. Applies to new requests; what a person already asked for stays on their request. */
    @Transactional
    public List<Map<String, Object>> saveOffer(AccessContext ctx, Map<String, Object> offer) {
        ctx.require(Permission.CONFIGURE);
        // each role: its audience alone (as before), or {audience, description, scopeModes, defaultScope} (owner, 16 Nov 2026)
        Map<String, String> in = new LinkedHashMap<>();
        Map<String, Map<?, ?>> details = new LinkedHashMap<>();
        (offer == null ? Map.<String, Object>of() : offer).forEach((code, v) -> {
            if (v instanceof Map<?, ?> d) {
                in.put(code, d.get("audience") == null ? null : String.valueOf(d.get("audience")));
                details.put(code, d);
            } else {
                in.put(code, v == null ? null : String.valueOf(v));
            }
        });
        List<String> offerable = jdbc.sql("select r.code from role_def r where " + OFFERABLE).query(String.class).list();
        in.forEach((code, audience) -> {
            if (!offerable.contains(code)) {
                throw ApiException.validation("هذه الصلاحية لا تُعرض للطلب.");
            }
            if (!EVERYONE.equals(audience) && !MANAGER.equals(audience) && !SHOWN.equals(audience)) {
                throw ApiException.validation("اختر لمن تظهر الصلاحية.");
            }
        });
        if (!in.containsValue(EVERYONE)) {
            throw ApiException.validation("اختر صلاحية واحدة على الأقل تظهر لأي شخص جديد، وإلا فلن يستطيع أحد الطلب.");
        }
        // two administrators saving at the same moment: the second waits for the first and replaces it (ADR-175)
        jdbc.sql("lock table access_request_offer in share row exclusive mode").update();
        jdbc.sql("delete from access_request_offer").update();
        in.forEach((code, audience) -> {
            Map<?, ?> d = details.getOrDefault(code, Map.of());
            String description = d.get("description") == null ? null : String.valueOf(d.get("description")).trim();
            if (description != null && description.length() > 300) {
                throw ApiException.validation("وصف الصلاحية طويل؛ 300 حرف على الأكثر.");
            }
            List<String> modes = d.get("scopeModes") instanceof List<?> l ? l.stream().map(String::valueOf).distinct().toList() : List.of();
            if (!SCOPE_MODES.containsAll(modes)) {
                throw ApiException.validation("نطاق غير معروف.");
            }
            String byDefault = d.get("defaultScope") == null ? null : String.valueOf(d.get("defaultScope"));
            if (byDefault != null && (!SCOPE_MODES.contains(byDefault) || (!modes.isEmpty() && !modes.contains(byDefault)))) {
                throw ApiException.validation("النطاق الافتراضي يجب أن يكون من النطاقات المسموحة.");
            }
            jdbc.sql("""
                    insert into access_request_offer(role_code, audience, description, scope_modes, default_scope)
                    values (:c, :a, :d, string_to_array(:m, ','), :s)""")
                    .param("c", code).param("a", audience).param("d", description == null || description.isEmpty() ? null : description)
                    .param("m", modes.isEmpty() ? null : String.join(",", modes)).param("s", byDefault).update();
        });
        audit.recordAs(ctx.actor(), "ACCESS_OFFER_CHANGED", "ACCESS_OFFER", "offer", null, Map.of("audiences", in, "details", details), null);
        return offer(ctx);
    }

    private static List<String> list(Object text) {
        return text == null || text.toString().isBlank() ? List.of() : List.of(text.toString().split(","));
    }

    /** The page of the person asking: their unit, what they may ask for, what they hold, and their requests. */
    public Map<String, Object> mine(AccessContext ctx) {
        UUID unit = unitOf(ctx.personId());
        String type = accessType();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unit", orgName(unit));
        out.put("stopped", stopped(ctx.personId()));
        out.put("available", type != null && workflows.latestPublished(type) != null);
        out.put("requestable", requestable());
        // ADR-094 (owner): the scope a person may ask for is their MAIN unit's tree — the main unit above their unit and every
        // branch under it — never another main unit's; the same tree is checked when the request is sent
        out.put("scopeUnits", unit == null ? List.of() : orgTree(mainUnitOf(unit)));
        out.put("scopeSites", unit == null ? List.of() : linkedSites(unit));
        out.put("held", jdbc.sql("""
                select distinct role_code from membership where person_id = :p and valid_from <= now() and (valid_to is null or valid_to > now())""")
                .param("p", ctx.personId()).query(String.class).list());
        List<Map<String, Object>> requests = new ArrayList<>();
        for (Map<String, Object> r : jdbc.sql("""
                select r.id, r.number, r.status, r.last_note, r.submitted_at, a.reason, a.unit_org_id, o.name as unit, array_to_string(a.requested, ',') as requested,
                       array_to_string(a.granted, ',') as granted, array_to_string(a.recommended, ',') as recommended, a.recommend_reject,
                       a.requested_scope::text as requested_scope, a.granted_scope::text as granted_scope,
                       (select bool_or(t.final) from task_assignment t where t.request_id = r.id and t.status = 'OPEN') as at_final,
                       (select string_agg(t.stage_name, '، ') from task_assignment t where t.request_id = r.id and t.status = 'OPEN') as waiting
                from access_request a join request r on r.id = a.request_id join organization o on o.id = a.unit_org_id
                where a.person_id = :p order by r.submitted_at desc limit 50""").param("p", ctx.personId()).query().listOfRows()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id").toString());
            m.put("number", r.get("number"));
            m.put("status", r.get("status"));
            m.put("note", r.get("last_note"));
            m.put("submittedAt", Db.toInstant(r.get("submitted_at")).toString());
            m.put("reason", r.get("reason"));
            m.put("unit", r.get("unit"));
            m.put("requested", labelled(list(r.get("requested"))));
            m.put("granted", labelled(list(r.get("granted"))));
            m.put("waiting", r.get("waiting"));
            m.put("recommended", labelled(list(r.get("recommended"))));
            m.put("scope", r.get("requested_scope") == null ? null : json.map(r.get("requested_scope").toString()));
            m.put("grantedScope", r.get("granted_scope") == null ? null : json.map(r.get("granted_scope").toString()));
            m.put("statusLabel", statusLabel(r, ctx.personId()));
            m.put("atFinal", Boolean.TRUE.equals(r.get("at_final")));
            m.put("route", route((UUID) r.get("id")));
            m.put("trail", trail((UUID) r.get("id")));
            m.put("scopeNames", scopeNames(r.get("requested_scope")));
            requests.add(m);
        }
        out.put("requests", requests);
        out.put("identity", identity(ctx.personId()));
        out.put("overall", overall(requests));
        return out;
    }

    /**
     * Who the signed-in person is, as the zero-access page shows it (owner, 16 Nov 2026, LDAP first login): name, employee
     * number, rank, position, unit and its main unit (MAIN_UNIT_ID = ID, ADR-064), and where it comes from — all from the one
     * employment context (ADR-068). A Unit ID the source states but TMRKZ does not hold is shown as received, marked not
     * configured; nothing beyond the source in force is shown (with Oracle in force, never the directory's disagreeing unit).
     */
    private Map<String, Object> identity(UUID person) {
        EmploymentContextResolver.Context c = employment.of(person);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", c.displayName());
        out.put("employeeNo", c.employeeNo());
        out.put("userId", c.username());
        out.put("rank", c.rank());
        out.put("position", c.position());
        out.put("unit", c.unitName());
        out.put("unitId", c.unitOrgId() == null ? null : c.unitOrgId().toString());
        out.put("mainUnit", c.mainUnitName());
        out.put("source", c.source() == EmploymentContextResolver.Source.ORACLE ? "الموارد البشرية" : "الدليل المؤسسي");
        out.put("sourceCode", c.source().name());
        out.put("unitConfigured", c.unitConfigured());
        out.put("unitOrigin", c.unitOrigin().name());
        // the person's own unit as received, only to tell an administrator what to configure
        out.put("statedUnitId", c.unitConfigured() ? null : c.unitExternalId());
        out.put("statedUnitName", c.unitConfigured() ? null : c.statedUnitName());
        out.put("observedAt", c.observedAt() == null ? null : c.observedAt().toString());
        return out;
    }

    /** One line for the whole page, in the owner's words (16 Nov 2026), from the latest request. */
    private static Map<String, String> overall(List<Map<String, Object>> requests) {
        if (requests.isEmpty()) {
            return Map.of("code", "NONE", "text", "لم تقدم طلب صلاحية");
        }
        Map<String, Object> last = requests.get(0);
        return switch (String.valueOf(last.get("status"))) {
            case "APPROVED" -> ((List<?>) last.get("granted")).size() < ((List<?>) last.get("requested")).size()
                    ? Map.of("code", "PARTLY_APPROVED", "text", "تم اعتماد بعض الصلاحيات")
                    : Map.of("code", "APPROVED", "text", "تم اعتماد الصلاحيات وتفعيلها");
            case "REJECTED" -> Map.of("code", "REJECTED", "text", "تم الرفض");
            case "CANCELLED" -> Map.of("code", "CANCELLED", "text", "ألغيت طلبك");
            case "RETURNED" -> Map.of("code", "RETURNED", "text", "أعيد طلبك للتعديل");
            // the owner's words (§7): with the access manager, then at the final approval
            default -> Boolean.TRUE.equals(last.get("atFinal")) ? Map.of("code", "AT_FINAL", "text", "بانتظار الاعتماد النهائي")
                    : Map.of("code", "PENDING", "text", "طلبك بانتظار مراجعة مسؤول الصلاحيات");
        };
    }

    /** The state in the owner's words: where the request stands now, read from what the engine and the request hold. */
    private String statusLabel(Map<String, Object> r, UUID person) {
        return switch (String.valueOf(r.get("status"))) {
            case "APPROVED" -> "معتمد ومفعّل";
            case "REJECTED" -> "مرفوض";
            case "CANCELLED" -> "ملغى";
            case "RETURNED" -> "أعيد للتعديل";
            default -> {
                UUID now = unitOf(person);
                if (now != null && !now.equals(r.get("unit_org_id"))) {
                    yield "قديم بسبب تغير بيانات الجهة";
                }
                if (!Boolean.TRUE.equals(r.get("at_final"))) {
                    yield "بانتظار التوصية";
                }
                yield Boolean.TRUE.equals(r.get("recommend_reject")) ? "موصى بالرفض — بانتظار الاعتماد النهائي"
                        : r.get("recommended") != null ? "موصى بالموافقة — بانتظار الاعتماد النهائي" : "بانتظار الاعتماد النهائي";
            }
        };
    }

    /**
     * The main unit of a unit (ADR-064/094): the nearest unit, from this one upward, that the published HR snapshot marks as a
     * main unit; a directory-placed unit without HR data, or a unit above every main unit, is its own tree.
     */
    UUID mainUnitOf(UUID unit) {
        if (unit == null) {
            return null;
        }
        UUID main = jdbc.sql("""
                with recursive up(id, parent_id, depth) as (
                  select o.id, o.parent_id, 0 from organization o where o.id = :u
                  union all select o.id, o.parent_id, up.depth + 1 from organization o join up on o.id = up.parent_id where up.depth < 40)
                select up.id from up join main_unit mu on mu.organization_id = up.id order by up.depth limit 1""").param("u", unit).query(UUID.class).optional().orElse(null);
        return main != null ? main : unit;
    }

    /**
     * «مسار الاعتماد» of one access request (owner, 29 Nov 2026), so the person and everyone responsible can follow it: every
     * approval step of the route it was sent on, in order — its unit, its state (DONE, CURRENT, UPCOMING, SKIPPED, REJECTED,
     * RETURNED), who may decide it now (open step), and who decided, what, the note and when. Read only; names are what the
     * route and the decisions already record.
     */
    List<Map<String, Object>> route(UUID requestId) {
        Map<String, Object> req = jdbc.sql("select workflow_version_id, current_revision, status from request where id = :r")
                .param("r", requestId).query().singleRow();
        List<Map<String, Object>> steps = new ArrayList<>();
        String defText = req.get("workflow_version_id") == null ? null : jdbc.sql("select definition::text from workflow_version where id = :v")
                .param("v", req.get("workflow_version_id")).query(String.class).optional().orElse(null);
        // the approval nodes in route order: from the start along the edges
        List<String[]> nodes = new ArrayList<>();
        if (defText != null) {
            Map<String, Object> def = json.map(defText);
            @SuppressWarnings("unchecked") Map<String, Object> graph = (Map<String, Object>) def.getOrDefault("graph", Map.of());
            @SuppressWarnings("unchecked") List<Map<String, Object>> ns = (List<Map<String, Object>>) graph.getOrDefault("nodes", List.of());
            @SuppressWarnings("unchecked") List<Map<String, Object>> es = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());
            Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
            ns.forEach(n -> byId.put(String.valueOf(n.get("id")), n));
            String at = ns.stream().filter(n -> "start".equals(n.get("type"))).map(n -> String.valueOf(n.get("id"))).findFirst().orElse(null);
            java.util.Set<String> seen = new java.util.HashSet<>();
            while (at != null && seen.add(at)) {
                Map<String, Object> n = byId.get(at);
                if (n != null && "approval".equals(n.get("type"))) {
                    @SuppressWarnings("unchecked") List<Map<String, Object>> as = (List<Map<String, Object>>) n.getOrDefault("assignees", List.of());
                    nodes.add(new String[]{at, String.valueOf(n.get("name")), as.isEmpty() ? null : String.valueOf(as.get(0).get("role"))});
                }
                String from = at;
                at = es.stream().filter(e -> from.equals(String.valueOf(e.get("from")))
                                && (e.get("when") == null || "approved".equals(e.get("when"))))
                        .map(e -> String.valueOf(e.get("to"))).findFirst().orElse(null);
            }
        }
        Object rev = req.get("current_revision");
        for (String[] n : nodes) {
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("key", n[0]);
            st.put("name", n[1]);
            st.put("role", n[2] == null ? null : jdbc.sql("select name from role_def where code = :c").param("c", n[2]).query(String.class).optional().orElse(n[2]));
            Map<String, Object> task = jdbc.sql("""
                    select t.status, t.target_org_id, t.role_code, o.name as unit, t.created_at from task_assignment t left join organization o on o.id = t.target_org_id
                     where t.request_id = :r and t.stage_key = :k order by t.created_at desc limit 1""")
                    .param("r", requestId).param("k", n[0]).query().listOfRows().stream().findFirst().orElse(null);
            Map<String, Object> dec = jdbc.sql("""
                    select decision, coalesce((select w.name from person_ranked w where w.id = actor_person_id), actor_name) as actor_name,
                           actor_role_name, actor_org_name, note, decided_at from decision
                     where request_id = :r and stage_key = :k order by decided_at desc limit 1""")
                    .param("r", requestId).param("k", n[0]).query().listOfRows().stream().findFirst().orElse(null);
            String skip = jdbc.sql("select reason_text from request_route_skip where request_id = :r and stage_key = :k limit 1")
                    .param("r", requestId).param("k", n[0]).query(String.class).optional().orElse(null);
            // sent again after a return: the earlier «أعادها للتعديل» stays in the record only, and the step waits again (ADR-175)
            if (dec != null && (task != null && "OPEN".equals(task.get("status"))
                    || String.valueOf(dec.get("decision")).startsWith("RETURN") && !"RETURNED".equals(req.get("status")))) {
                dec = null;
            }
            String state;
            if (dec != null) {
                String d = String.valueOf(dec.get("decision"));
                state = d.startsWith("REJECT") ? "REJECTED" : d.startsWith("RETURN") ? "RETURNED" : "DONE";
            } else if (task != null && "OPEN".equals(task.get("status"))) {
                state = "CURRENT";
            } else if (skip != null) {
                state = "SKIPPED";
            } else {
                state = "UPCOMING";
            }
            st.put("state", state);
            st.put("unit", task == null ? null : task.get("unit"));
            st.put("skipReason", skip);
            if (dec != null) {
                st.put("decision", dec.get("decision"));
                st.put("by", dec.get("actor_name"));
                st.put("byRole", dec.get("actor_role_name"));
                st.put("byUnit", dec.get("actor_org_name"));
                st.put("note", dec.get("note"));
                st.put("at", Db.toInstant(dec.get("decided_at")).toString());
            }
            if ("CURRENT".equals(state)) {
                st.put("since", Db.toInstant(task.get("created_at")).toString());
                st.put("holders", holders(requestId, n[0], (String) task.get("role_code"), (UUID) task.get("target_org_id")));
            }
            steps.add(st);
        }
        return steps;
    }

    /** Who may decide an open step now, by the engine's own rule: never the applicant, nor whoever decided an earlier step. */
    private List<String> holders(UUID requestId, String stage, String role, UUID org) {
        if (role == null || org == null) {
            return List.of();
        }
        Set<UUID> requesters = separation.requester(requestId);
        Set<UUID> people = new HashSet<>(places.scope(role, org, requesters).people());
        people.removeAll(requesters);
        people.removeAll(separation.earlierApprovers(requestId, stage));
        return names(people);
    }

    private List<Map<String, Object>> orgTree(UUID unit) {
        return jdbc.sql("""
                with recursive t(id, name, parent_id, depth, path) as (
                  select id, name, null::uuid, 0, array[name || id::text] from organization where id = :u
                  union all select o.id, o.name, o.parent_id, t.depth + 1, t.path || (o.name || o.id::text)
                    from organization o join t on o.parent_id = t.id where o.status = 'ACTIVE' and t.depth < 40)
                select id, name, parent_id, depth from t order by path limit 5000""").param("u", unit).query().listOfRows().stream().map(r -> {
            // every unit under the main unit, branch by branch, each with its own parent (owner, 29 Nov 2026): ordered by level
            // and name before, a unit was hung under the last unit of the level above, and a branch looked empty
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id").toString());
            m.put("name", r.get("name"));
            m.put("parentId", r.get("parent_id") == null ? null : r.get("parent_id").toString());
            m.put("depth", r.get("depth"));
            return m;
        }).toList();
    }

    private List<Map<String, Object>> linkedSites(UUID unit) {
        return jdbc.sql("""
                select s.id, s.name from site s join site_link l on l.site_id = s.id and l.valid_to is null
                 where l.organization_id = :u and s.status = 'ACTIVE' order by s.name""").param("u", unit).query().listOfRows().stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id").toString());
            m.put("name", r.get("name"));
            return m;
        }).toList();
    }

    /** A valid scope for this unit, or a refusal. No scope sent: the role's own default reach, as before. */
    private Scope checkScope(Scope scope, UUID unit, AccessContext ctx, boolean finalStage) {
        if (scope == null || scope.mode() == null || scope.mode().isBlank()) {
            return null;
        }
        List<UUID> ids = scope.ids() == null ? List.of() : scope.ids().stream().distinct().toList();
        switch (scope.mode()) {
            case "UNIT", "UNIT_TREE" -> {
                return new Scope(scope.mode(), List.of());
            }
            case "UNITS" -> {
                Set<String> tree = new HashSet<>(orgTree(mainUnitOf(unit)).stream().map(m -> m.get("id").toString()).toList());
                if (ids.isEmpty() || !ids.stream().allMatch(i -> tree.contains(i.toString()))) {
                    throw ApiException.validation("اختر وحدات من وحدتك وما يتبعها.");
                }
                return new Scope("UNITS", ids);
            }
            case "SITES" -> {
                if (ids.isEmpty() || jdbc.sql("select count(*) from site where status = 'ACTIVE' and id = any(string_to_array(:i, ',')::uuid[])")
                        .param("i", ae.mover.common.Db.ids(ids)).query(Long.class).single() != ids.size()) {
                    throw ApiException.validation("اختر مواقع مسجلة.");
                }
                return new Scope("SITES", ids);
            }
            case "ALL" -> {
                if (!finalStage || !ctx.canEverywhere(Permission.MANAGE_ACCESS)) {
                    throw ApiException.forbidden("النطاق الشامل يمنحه مدير صلاحيات عام عند الاعتماد النهائي فقط.");
                }
                return new Scope("ALL", List.of());
            }
            default -> throw ApiException.validation("نطاق غير معروف.");
        }
    }

    private Scope storedScope(Object text) {
        if (text == null) {
            return null;
        }
        Map<String, Object> m = json.map(text.toString());
        List<UUID> ids = new ArrayList<>();
        if (m.get("ids") instanceof List<?> l) {
            l.forEach(x -> ids.add(UUID.fromString(x.toString())));
        }
        return new Scope(String.valueOf(m.get("mode")), ids);
    }

    private String scopeJson(Scope s) {
        return s == null ? null : json.write(Map.of("mode", s.mode(), "ids", s.ids().stream().map(UUID::toString).toList()));
    }

    @Transactional
    public Map<String, Object> submit(AccessContext ctx, NewRequest in) {
        String type = accessType();
        WorkflowService.PublishedWorkflow wf = type == null ? null : workflows.latestPublished(type);
        if (wf == null) {
            throw new ApiException(ErrorCode.WORKFLOW_NOT_PUBLISHED, "لم يُفعَّل بعد مسار طلب الصلاحيات؛ راجع مدير النظام.");
        }
        requireNotStopped(ctx.personId());
        UUID unit = unitOf(ctx.personId());
        if (unit == null) {
            throw noUnit(ctx.personId());
        }
        List<String> roles = in == null || in.roles() == null ? List.of() : in.roles().stream().distinct().toList();
        if (roles.isEmpty() || !offered(EVERYONE).containsAll(roles)) {
            throw ApiException.validation("اختر صلاحية واحدة على الأقل من القائمة.");
        }
        String reason = in.reason() == null ? "" : in.reason().trim();
        if (reason.length() > 1000) {
            throw ApiException.validation("سبب الطلب أطول من المسموح.");
        }
        if (jdbc.sql("select count(*) from access_request where person_id = :p and open").param("p", ctx.personId()).query(Long.class).single() > 0) {
            throw ApiException.validation("لديك طلب صلاحية قيد المراجعة؛ انتظر القرار فيه.");
        }
        Scope scope = checkScope(in.scope(), unit, ctx, false);
        requireAllowedScope(roles, in.scope());
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        String number = RequestNumbers.official(jdbc, RequestNumbers.Series.ACCESS, now);
        UUID form = forms.latestPublished(type).id();
        UUID policy = policies.current().id();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("roles", roles);
        values.put("reason", reason);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("subject", "طلب صلاحيات");
        Map<String, Object> noPeriod = new LinkedHashMap<>();
        noPeriod.put("start", null);
        noPeriod.put("end", null);
        data.put("period", noPeriod);
        data.put("ownerOrgId", unit.toString());
        data.put("resourceIds", List.of());
        data.put("participantOrgIds", List.of());
        data.put("infoOrgIds", List.of());
        data.put("values", values);
        data.put("formVersionId", form.toString());
        data.put("workflowVersionId", wf.id().toString());
        jdbc.sql("""
                insert into request(id, number, type_code, status, origin, owner_org_id, created_by, created_at, updated_at, draft, form_version_id)
                values (:id, :num, :type, 'DRAFT', 'LIST', :owner, :by, :now, :now, cast(:d as jsonb), :form)""")
                .param("id", id).param("num", number).param("type", type).param("owner", unit).param("by", ctx.personId())
                .param("now", Db.ts(now)).param("d", json.write(Map.of("values", values))).param("form", form).update();
        jdbc.sql("""
                insert into request_revision(id, request_id, revision, data, form_version_id, workflow_version_id, policy_version_id,
                    submitted_by, submitted_at, content_sha256, carried_stages)
                values (:id, :req, 1, cast(:data as jsonb), :form, :wf, :pol, :by, :now, :sha, '{}')""")
                .param("id", UUID.randomUUID()).param("req", id).param("data", json.write(data)).param("form", form).param("wf", wf.id())
                .param("pol", policy).param("by", ctx.personId()).param("now", Db.ts(now)).param("sha", Hashing.sha256(json.canonical(data))).update();
        jdbc.sql("""
                insert into access_request(request_id, person_id, unit_org_id, requested, reason, requested_scope)
                values (:r, :p, :u, string_to_array(:roles, ','), :why, cast(:scope as jsonb))""")
                .param("r", id).param("p", ctx.personId()).param("u", unit).param("roles", String.join(",", roles)).param("why", reason)
                .param("scope", scopeJson(scope)).update();
        Map<String, Object> vars = new HashMap<>();
        vars.put("requestId", id.toString());
        vars.put("revision", 1);
        ProcessInstance pi = runtime.startProcessInstanceById(wf.processDefinitionId(), id.toString(), vars);
        jdbc.sql("""
                update request set status = 'SUBMITTED', submitted_at = :now, updated_at = :now, current_revision = 1, version = version + 1,
                       workflow_version_id = :wf, policy_version_id = :pol, process_instance_id = :pid where id = :id""")
                .param("now", Db.ts(now)).param("wf", wf.id()).param("pol", policy).param("pid", pi.getId()).param("id", id).update();
        if (!pi.isEnded()) {
            taskSync.sync(id, 1, pi.getId(), wf.definition());
        }
        audit.record(ctx.actor(), AuditService.Capacity.NONE, "ACCESS_REQUEST_SUBMITTED", "REQUEST", id.toString(), number, Map.of("roles", roles), reason, 1);
        outbox.enqueue("REQUEST", id.toString(), "REQUEST_SUBMITTED", Map.of("requestId", id.toString(), "revision", 1));
        return Map.of("id", id.toString(), "number", number);
    }

    /** A returned request is the same request (as in re-stationing): the person changes it and sends it again; it starts over. */
    @Transactional
    public Map<String, Object> resubmit(AccessContext ctx, UUID requestId, NewRequest in) {
        Map<String, Object> a = jdbc.sql("""
                select a.person_id, a.unit_org_id, r.status, r.current_revision, r.number, r.type_code, r.owner_org_id from access_request a join request r on r.id = a.request_id
                 where a.request_id = :r for update of a""").param("r", requestId).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        if (!ctx.personId().equals(a.get("person_id"))) {
            throw ApiException.notFound();
        }
        if (!"RETURNED".equals(a.get("status"))) {
            throw ApiException.validation("يُعاد إرسال الطلب بعد إرجاعه للتعديل فقط.");
        }
        requireNotStopped(ctx.personId());
        UUID unit = unitOf(ctx.personId());
        if (unit == null) {
            throw noUnit(ctx.personId());
        }
        // the same request, at the person's unit as it is now (owner, LDAP first login §24): never the old unit's scope
        UUID was = (UUID) a.get("unit_org_id");
        boolean moved = !unit.equals(was);
        List<String> roles = in == null || in.roles() == null ? List.of() : in.roles().stream().distinct().toList();
        if (roles.isEmpty() || !offered(EVERYONE).containsAll(roles)) {
            throw ApiException.validation("اختر صلاحية واحدة على الأقل من القائمة.");
        }
        String reason = in.reason() == null ? "" : in.reason().trim();
        if (reason.length() > 1000) {
            throw ApiException.validation("سبب الطلب أطول من المسموح.");
        }
        Scope scope = checkScope(in.scope(), unit, ctx, false);
        requireAllowedScope(roles, in.scope());
        String type = (String) a.get("type_code");
        WorkflowService.PublishedWorkflow wf = workflows.latestPublished(type);
        if (wf == null) {
            throw new ApiException(ErrorCode.WORKFLOW_NOT_PUBLISHED, "لم يُفعَّل بعد مسار طلب الصلاحيات؛ راجع مدير النظام.");
        }
        Instant now = clock.instant();
        int revision = ((Number) a.get("current_revision")).intValue() + 1;
        UUID form = forms.latestPublished(type).id();
        UUID policy = policies.current().id();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("roles", roles);
        values.put("reason", reason);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("subject", "طلب صلاحيات");
        Map<String, Object> noPeriod = new LinkedHashMap<>();
        noPeriod.put("start", null);
        noPeriod.put("end", null);
        data.put("period", noPeriod);
        data.put("ownerOrgId", unit.toString());
        data.put("resourceIds", List.of());
        data.put("participantOrgIds", List.of());
        data.put("infoOrgIds", List.of());
        data.put("values", values);
        data.put("formVersionId", form.toString());
        data.put("workflowVersionId", wf.id().toString());
        jdbc.sql("""
                insert into request_revision(id, request_id, revision, data, form_version_id, workflow_version_id, policy_version_id,
                    submitted_by, submitted_at, content_sha256, carried_stages)
                values (:id, :req, :rev, cast(:data as jsonb), :form, :wf, :pol, :by, :now, :sha, '{}')""")
                .param("id", UUID.randomUUID()).param("req", requestId).param("rev", revision).param("data", json.write(data)).param("form", form).param("wf", wf.id())
                .param("pol", policy).param("by", ctx.personId()).param("now", Db.ts(now)).param("sha", Hashing.sha256(json.canonical(data))).update();
        jdbc.sql("""
                update access_request set requested = string_to_array(:roles, ','), reason = :why, requested_scope = cast(:scope as jsonb), granted_scope = null,
                       recommended_scope = null, recommended = null, recommend_reject = false, reviewed_name = null, reviewed_at = null, review_note = null,
                       granted_detail = null, unit_org_id = :u where request_id = :r""")
                .param("roles", String.join(",", roles)).param("why", reason).param("scope", scopeJson(scope)).param("u", unit).param("r", requestId).update();
        if (moved) {
            jdbc.sql("update request set owner_org_id = :u where id = :r").param("u", unit).param("r", requestId).update();
            audit.recordAs(ctx.actor(), "ACCESS_REQUEST_UNIT_CHANGED", "REQUEST", requestId.toString(), (String) a.get("number"),
                    Map.of("from", String.valueOf(was), "to", unit.toString(), "revision", revision, "resubmitted", true), UNIT_CHANGED);
        }
        Map<String, Object> vars = new HashMap<>();
        vars.put("requestId", requestId.toString());
        vars.put("revision", revision);
        ProcessInstance pi = runtime.startProcessInstanceById(wf.processDefinitionId(), requestId.toString(), vars);
        jdbc.sql("""
                update request set status = 'SUBMITTED', submitted_at = :now, updated_at = :now, current_revision = :rev, version = version + 1, decided_at = null,
                       workflow_version_id = :wf, policy_version_id = :pol, process_instance_id = :pid where id = :id""")
                .param("now", Db.ts(now)).param("rev", revision).param("wf", wf.id()).param("pol", policy).param("pid", pi.getId()).param("id", requestId).update();
        if (!pi.isEnded()) {
            taskSync.sync(requestId, revision, pi.getId(), wf.definition());
        }
        audit.record(ctx.actor(), AuditService.Capacity.NONE, "ACCESS_REQUEST_RESUBMITTED", "REQUEST", requestId.toString(), (String) a.get("number"), Map.of("roles", roles), reason, revision);
        outbox.enqueue("REQUEST", requestId.toString(), "REQUEST_SUBMITTED", Map.of("requestId", requestId.toString(), "revision", revision));
        return Map.of("id", requestId.toString(), "number", (String) a.get("number"));
    }

    /** The requests waiting for this person's decision. */
    public List<Map<String, Object>> inbox(AccessContext ctx) {
        ctx.require(Permission.REVIEW);
        List<Map<String, Object>> out = new ArrayList<>();
        for (DecisionService.TaskItem t : decisions.accessTasks(ctx)) {
            UUID requestId = UUID.fromString(t.requestId());
            Map<String, Object> r = jdbc.sql("""
                    select a.reason, a.person_id, a.unit_org_id, a.reviewed_name, a.reviewed_at, array_to_string(a.requested, ',') as requested,
                           array_to_string(a.recommended, ',') as recommended, a.recommend_reject, a.review_note, a.requested_scope::text as requested_scope,
                           a.recommended_scope::text as recommended_scope, p.display_name, p.employee_no, p.status as person_status, o.name as unit, q.submitted_at
                    from access_request a join person p on p.id = a.person_id join organization o on o.id = a.unit_org_id
                    join request q on q.id = a.request_id where a.request_id = :r""").param("r", requestId).query().singleRow();
            UUID now = unitOf((UUID) r.get("person_id"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("taskId", t.id());
            m.put("requestId", t.requestId());
            m.put("number", t.requestNumber());
            m.put("stage", t.stageName());
            m.put("final", t.isFinal());
            m.put("seat", seat(t.id(), requestId));
            m.put("person", r.get("display_name"));
            m.put("employeeNo", r.get("employee_no"));
            m.put("unit", r.get("unit"));
            m.put("unitId", r.get("unit_org_id").toString());
            m.put("card", card((UUID) r.get("person_id")));
            m.put("trail", trail(requestId));
            m.put("movedTo", now != null && !now.equals(r.get("unit_org_id")) ? orgName(now) : null);
            m.put("reason", r.get("reason"));
            m.put("submittedAt", Db.toInstant(r.get("submitted_at")).toString());
            m.put("requested", labelled(list(r.get("requested"))));
            m.put("recommended", r.get("recommended") == null ? null : labelled(list(r.get("recommended"))));
            m.put("reviewedBy", r.get("reviewed_name"));
            List<String> shown = new ArrayList<>(offered(EVERYONE));
            List.of(list(r.get("requested")), list(r.get("recommended"))).forEach(l -> l.stream().filter(c -> !shown.contains(c)).forEach(shown::add));
            m.put("offered", labelled(shown));
            m.put("recommendReject", r.get("recommend_reject"));
            m.put("reviewNote", r.get("review_note"));
            m.put("personActive", "ACTIVE".equals(r.get("person_status")));
            m.put("scope", r.get("requested_scope") == null ? null : json.map(r.get("requested_scope").toString()));
            m.put("proposedScope", r.get("recommended_scope") == null ? null : json.map(r.get("recommended_scope").toString()));
            // the review step passed because the unit has no access manager, as recorded when the request reached it
            m.put("reviewSkipped", jdbc.sql("select reason_text from request_route_skip where request_id = :r and reason_code in ('NO_ACCESS_MANAGER', 'REVIEW_BYPASSED') order by revision desc limit 1")
                    .param("r", requestId).query(String.class).optional().orElse(null));
            // the reviewer may give any unit of the person's MAIN unit tree, as the person may ask and the server checks
            // (owner, 29 Nov 2026: the access manager saw only the person's own unit)
            m.put("scopeUnits", orgTree(mainUnitOf((UUID) r.get("unit_org_id"))));
            m.put("route", route(requestId));
            m.put("scopeSites", linkedSites((UUID) r.get("unit_org_id")));
            m.put("scopeNames", scopeNames(r.get("requested_scope")));
            List<String> extras = new ArrayList<>(offered(MANAGER));
            offered(SHOWN).stream().filter(c -> !extras.contains(c)).forEach(extras::add);
            m.put("extras", labelled(extras.stream().filter(c -> !shown.contains(c)).toList()));
            m.put("seats", seatRoles(shown, extras));
            out.add(m);
        }
        return out;
    }

    /** «تراجعه بصفتك …»: the role that brought the request to this person, and the unit it was given at. */
    private String seat(String task, UUID requestId) {
        Map<String, Object> t = jdbc.sql("""
                select t.role_code, t.target_org_id, r.name from task_assignment t join role_def r on r.code = t.role_code where t.id = cast(:t as uuid)""")
                .param("t", task).query().listOfRows().stream().findFirst().orElse(null);
        if (t == null || t.get("target_org_id") == null) {
            return null;
        }
        ae.mover.workflow.PlaceResolver.ScopeMatch at = places.scope((String) t.get("role_code"), (UUID) t.get("target_org_id"), separation.requester(requestId));
        // the final approval is everyone's who covers the unit: which of them it was given to is not said
        return Boolean.TRUE.equals(at.everywhere()) ? t.get("name") + " — كل الوحدات"
                : at.anchor() == null || "ACCESS_FINAL_APPROVER".equals(t.get("role_code")) ? (String) t.get("name") : t.get("name") + " — " + orgName(at.anchor());
    }

    /** Who is asking, on the reviewer's card, as in the movement programme: from the one employment context; only what is known. */
    private Map<String, Object> card(UUID person) {
        EmploymentContextResolver.Context c = employment.of(person);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rank", c.rank());
        m.put("position", c.position());
        m.put("employeeNo", c.employeeNo());
        m.put("userId", c.username());
        m.put("mainUnit", c.mainUnitName());
        m.put("unit", c.unitName());
        m.put("nearNames", employment.nearNames(person));
        m.put("away", jdbc.sql("select coalesce(hr_unavailable, '') from person where id = :p").param("p", person).query(String.class).optional()
                .filter(x -> !x.isEmpty()).orElse(null));
        return m;
    }

    /**
     * What this person follows but does not decide now, as in the movement programme: the requests they advised on, which another
     * approver decides («أوصيت بها — بانتظار معتمد آخر»), and — for whoever gives the final approval — those still with their
     * unit's reviewer («قيد مراجعة الوحدة»), which may be moved on ({@link #bypass}).
     */
    public Map<String, Object> following(AccessContext ctx) {
        ctx.require(Permission.REVIEW);
        List<Map<String, Object>> advised = new ArrayList<>();
        List<Map<String, Object>> underReview = new ArrayList<>();
        Set<String> mine = decisions.accessTasks(ctx).stream().map(DecisionService.TaskItem::requestId).collect(java.util.stream.Collectors.toSet());
        for (Map<String, Object> r : jdbc.sql("""
                select a.request_id, a.person_id, a.unit_org_id, array_to_string(a.requested, ',') as requested, array_to_string(a.recommended, ',') as recommended,
                       a.recommend_reject, a.reason, p.display_name, o.name as unit, q.number, q.submitted_at, t.final, t.stage_name, t.stage_key, t.role_code, t.target_org_id,
                       exists (select 1 from decision d where d.request_id = q.id and d.revision = q.current_revision and d.actor_person_id = :me) as advised
                from access_request a join request q on q.id = a.request_id and q.status = 'SUBMITTED' join person p on p.id = a.person_id
                join organization o on o.id = a.unit_org_id
                join lateral (select * from task_assignment x where x.request_id = q.id and x.status = 'OPEN' order by x.created_at limit 1) t on true
                where a.open order by q.submitted_at limit 500""").param("me", ctx.personId()).query().listOfRows()) {
            UUID requestId = (UUID) r.get("request_id");
            if (mine.contains(requestId.toString())) {
                continue;
            }
            boolean didAdvise = Boolean.TRUE.equals(r.get("final")) && Boolean.TRUE.equals(r.get("advised"));
            Set<UUID> requesters = separation.requester(requestId);
            boolean watches = !Boolean.TRUE.equals(r.get("final")) && !requesters.contains(ctx.personId())
                    && places.scope("ACCESS_FINAL_APPROVER", (UUID) r.get("unit_org_id")).people().contains(ctx.personId());
            if (!didAdvise && !watches) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("requestId", requestId.toString());
            m.put("number", r.get("number"));
            m.put("person", r.get("display_name"));
            m.put("card", card((UUID) r.get("person_id")));
            m.put("unit", r.get("unit"));
            m.put("reason", r.get("reason"));
            m.put("submittedAt", Db.toInstant(r.get("submitted_at")).toString());
            m.put("requested", labelled(list(r.get("requested"))));
            m.put("recommended", r.get("recommended") == null ? null : labelled(list(r.get("recommended"))));
            m.put("recommendReject", r.get("recommend_reject"));
            m.put("stage", r.get("stage_name"));
            m.put("with", r.get("target_org_id") == null ? List.of()
                    : names(places.scope((String) r.get("role_code"), (UUID) r.get("target_org_id"), requesters).people()));
            m.put("trail", trail(requestId));
            (didAdvise ? advised : underReview).add(m);
        }
        return Map.of("advised", advised, "underReview", underReview);
    }

    /** People, the rank before the name (a user added by ID and never named is named by that ID). At most six. */
    private List<String> names(Set<UUID> people) {
        return jdbc.sql("""
                select w.name from person_ranked w join person p on p.id = w.id
                where p.id = any(string_to_array(:ids, ',')::uuid[]) and p.status = 'ACTIVE' order by p.display_name limit 6""")
                .param("ids", Db.ids(people)).query(String.class).list();
    }

    /** «تجاوز المراجعة المحلية»: the request goes on to the final approval without waiting for its unit's reviewer. */
    @Transactional
    public Map<String, Object> bypass(AccessContext ctx, UUID requestId, String reason) {
        decisions.skipAccessReview(ctx, requestId, reason);
        outbox.enqueue("REQUEST", requestId.toString(), "ACCESS_REVIEW_BYPASSED", Map.of("requestId", requestId.toString(),
                "why", "تجاوز " + employment.rankedName(ctx.personId()) + " مراجعة الوحدة"));
        return Map.of("status", "SUBMITTED");
    }

    /** «إلغاء الطلب»: whoever sent it takes it back while nobody has decided it; a new request may then be sent. */
    @Transactional
    public Map<String, Object> withdraw(AccessContext ctx, UUID requestId) {
        Map<String, Object> r = jdbc.sql("""
                select q.number, q.status, q.process_instance_id, q.current_revision, a.person_id from request q join access_request a on a.request_id = q.id
                where q.id = :r for update of q, a""").param("r", requestId).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        if (!ctx.personId().equals(r.get("person_id"))) {
            throw ApiException.notFound();
        }
        if (!List.of("SUBMITTED", "RETURNED").contains(String.valueOf(r.get("status")))) {
            throw ApiException.validation("صدر القرار في هذا الطلب؛ لا يمكن إلغاؤه.");
        }
        Instant now = clock.instant();
        jdbc.sql("update task_assignment set status = 'CANCELLED', closed_at = :now where request_id = :r and status = 'OPEN'")
                .param("now", Db.ts(now)).param("r", requestId).update();
        if (r.get("process_instance_id") != null) {
            runtime.deleteProcessInstance((String) r.get("process_instance_id"), "WITHDRAWN");
        }
        jdbc.sql("""
                update request set status = 'CANCELLED', decided_at = :now, updated_at = :now, version = version + 1, process_instance_id = null where id = :r""")
                .param("now", Db.ts(now)).param("r", requestId).update();
        jdbc.sql("update access_request set open = false where request_id = :r").param("r", requestId).update();
        audit.record(ctx.actor(), AuditService.Capacity.NONE, "ACCESS_REQUEST_WITHDRAWN", "REQUEST", requestId.toString(), (String) r.get("number"),
                Map.of(), null, ((Number) r.get("current_revision")).intValue());
        return Map.of("status", "CANCELLED");
    }

    private static Map<String, Object> entry(String action, Object where, Object who, String result, String state, Object at, Object notes) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", action);
        m.put("where", where);
        m.put("who", who);
        m.put("result", result);
        m.put("state", state);
        m.put("at", at == null ? null : Db.toInstant(at).toString());
        m.put("notes", notes);
        return m;
    }

    private static String joined(Object... parts) {
        return java.util.stream.Stream.of(parts).filter(java.util.Objects::nonNull).map(String::valueOf).collect(java.util.stream.Collectors.joining(" — "));
    }

    /**
     * «متابعة الطلب», as the movement programme shows it to the applicant and to everyone who decides: the steps in order — sent,
     * each approval, the permissions activated — and the log, one line for everything done since it was sent and, after it, what is
     * still to come. Derived from what the request, its decisions and its route already record, over every time it was sent.
     */
    Map<String, Object> trail(UUID requestId) {
        Map<String, Object> r = jdbc.sql("""
                select q.status, q.current_revision, q.decided_at, array_to_string(a.recommended, ',') as recommended, a.recommend_reject,
                       array_to_string(a.granted, ',') as granted, p.name as person,
                       (select min(submitted_at) from request_revision v where v.request_id = q.id) as sent
                from request q join access_request a on a.request_id = q.id join person_ranked p on p.id = a.person_id where q.id = :r""")
                .param("r", requestId).query().singleRow();
        String status = String.valueOf(r.get("status"));
        int revision = ((Number) r.get("current_revision")).intValue();
        String granted = String.join("، ", labelled(list(r.get("granted"))).stream().map(x -> x.get("name")).toList());
        String advised = String.join("، ", labelled(list(r.get("recommended"))).stream().map(x -> x.get("name")).toList());
        boolean closed = !List.of("SUBMITTED", "RETURNED").contains(status);

        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step("تم إرسال الطلب", "DONE", null, r.get("sent")));
        List<Map<String, Object>> route = route(requestId);
        for (Map<String, Object> s : route) {
            String state = String.valueOf(s.get("state"));
            boolean never = closed && List.of("CURRENT", "UPCOMING").contains(state);
            Object detail = never ? null : switch (state) {
                // the unit's reviewer advises, only the final one approves: an advice to refuse is not shown as an approval
                case "DONE" -> (s == route.getLast() ? "اعتمدها: " : Boolean.TRUE.equals(r.get("recommend_reject")) ? "أوصى بالرفض: " : "أوصى بالموافقة: ") + s.get("by");
                case "REJECTED" -> "رفضها: " + s.get("by");
                case "RETURNED" -> "أعادها للتعديل: " + s.get("by");
                case "SKIPPED" -> s.get("skipReason");
                case "CURRENT" -> "بانتظار: " + String.join("، ", holdersOf(s));
                default -> null;
            };
            steps.add(step(joined(s.get("name"), s.get("unit")), never ? "CANCELLED" : state, detail, s.get("at")));
        }
        boolean approved = "APPROVED".equals(status);
        steps.add(step("تفعيل الصلاحيات", approved ? "DONE" : closed ? "CANCELLED" : "UPCOMING",
                approved ? granted : closed ? "لم تُفعَّل أي صلاحية" : null, null));

        List<Map<String, Object>> log = new ArrayList<>();
        for (Map<String, Object> v : jdbc.sql("select revision, submitted_at, data -> 'values' ->> 'reason' as why from request_revision where request_id = :r")
                .param("r", requestId).query().listOfRows()) {
            boolean first = ((Number) v.get("revision")).intValue() == 1;
            log.add(entry(first ? "إرسال طلب الصلاحية" : "إعادة إرسال الطلب", "مقدم الطلب", r.get("person"), "أُرسل", "DONE", v.get("submitted_at"), v.get("why")));
        }
        for (Map<String, Object> k : jdbc.sql("select reason_code, reason_text, organization_name, created_at from request_route_skip where request_id = :r")
                .param("r", requestId).query().listOfRows()) {
            log.add(entry("مراجعة الوحدة", k.get("organization_name"), "REVIEW_BYPASSED".equals(k.get("reason_code")) ? "المعتمد النهائي" : "النظام",
                    "تم التجاوز", "SKIPPED", k.get("created_at"), k.get("reason_text")));
        }
        for (Map<String, Object> d : jdbc.sql("""
                select d.revision, d.stage_name, coalesce((select w.name from person_ranked w where w.id = d.actor_person_id), d.actor_name) as actor_name, d.actor_role_name, d.actor_org_name, d.decision, d.note, d.decided_at, t.final
                from decision d left join task_assignment t on t.id = d.task_id where d.request_id = :r""").param("r", requestId).query().listOfRows()) {
            boolean now = ((Number) d.get("revision")).intValue() == revision;
            String what = String.valueOf(d.get("decision"));
            String state = what.startsWith("REJECT") ? "REJECTED" : what.startsWith("RETURN") ? "RETURNED" : "DONE";
            String result = switch (state) {
                case "REJECTED" -> "رُفض الطلب";
                case "RETURNED" -> "أُعيد للتعديل";
                default -> Boolean.TRUE.equals(d.get("final")) ? "اعتُمد وفُعِّل" + (granted.isEmpty() ? "" : ": " + granted)
                        : now && Boolean.TRUE.equals(r.get("recommend_reject")) ? "أوصى بالرفض"
                        : now && !advised.isEmpty() ? "أوصى بـ: " + advised : "أوصى بالموافقة";
            };
            log.add(entry(String.valueOf(d.get("stage_name")), joined(d.get("actor_role_name"), d.get("actor_org_name")), d.get("actor_name"), result, state,
                    d.get("decided_at"), d.get("note")));
        }
        if ("CANCELLED".equals(status)) {
            log.add(entry("إلغاء الطلب", "مقدم الطلب", r.get("person"), "أُلغي", "CANCELLED", r.get("decided_at"), null));
        }
        log.sort(java.util.Comparator.comparing(m -> Instant.parse(String.valueOf(m.get("at")))));
        for (Map<String, Object> s : closed ? List.<Map<String, Object>>of() : route) {
            String state = String.valueOf(s.get("state"));
            if (List.of("CURRENT", "UPCOMING").contains(state)) {
                boolean open = "CURRENT".equals(state);
                log.add(entry(String.valueOf(s.get("name")), joined(s.get("role"), s.get("unit")), open ? String.join("، ", holdersOf(s)) : null,
                        open ? "بانتظار القرار" : "بعد المرحلة السابقة", state, null, null));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("steps", steps);
        out.put("log", log);
        return out;
    }

    private static List<String> holdersOf(Map<String, Object> step) {
        return step.get("holders") instanceof List<?> l && !l.isEmpty() ? l.stream().map(String::valueOf).toList() : List.of("لا يوجد من يعتمدها الآن");
    }

    private static Map<String, Object> step(String title, String state, Object detail, Object at) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("state", state);
        m.put("detail", detail);
        m.put("at", at == null ? null : at instanceof String t ? t : Db.toInstant(at).toString());
        return m;
    }

    private List<String> scopeNames(Object text) {
        Scope s = storedScope(text);
        if (s == null || s.ids().isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select name from " + ("SITES".equals(s.mode()) ? "site" : "organization") + " where id = any(string_to_array(:i, ',')::uuid[]) order by name")
                .param("i", Db.ids(s.ids())).query(String.class).list();
    }

    /** A reviewer's decision advises; the final approver's grants. The engine checks who may decide this task, and rolls all of it back. */
    @Transactional
    public Map<String, Object> decide(AccessContext ctx, UUID requestId, Decide in) {
        if (in == null || in.taskId() == null || !List.of("APPROVE", "REJECT", "RETURN", "REROUTE").contains(String.valueOf(in.decision()))) {
            throw ApiException.validation("القرار يجب أن يكون اعتماداً أو رفضاً أو إرجاعاً.");
        }
        Map<String, Object> a = jdbc.sql("select person_id, unit_org_id, array_to_string(requested, ',') as asked, array_to_string(recommended, ',') as advised, requested_scope::text as asked_scope, recommended_scope::text as advised_scope from access_request where request_id = :r and open for update")
                .param("r", requestId).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        Map<String, Object> task = jdbc.sql("select final, role_code from task_assignment where id = cast(:t as uuid) and request_id = :r and status = 'OPEN'")
                .param("t", in.taskId()).param("r", requestId).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        boolean isFinal = (Boolean) task.get("final");
        Instant now = clock.instant();
        boolean rejectAdvice = !isFinal && Boolean.TRUE.equals(in.recommendReject());
        if (isFinal && "APPROVE".equals(in.decision())) {
            // HR is asked again when what it said is a day old: who left the service is stopped there, who moved is rerouted below
            try {
                hrPeople.refreshIfStale((UUID) a.get("person_id"));
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(AccessRequestService.class).info("HR refresh skipped at a final approval: {}", e.getClass().getSimpleName());
            }
        }
        if ("APPROVE".equals(in.decision()) || "REROUTE".equals(in.decision())) {
            UUID current = unitOf((UUID) a.get("person_id"));
            if (current != null && !current.equals(a.get("unit_org_id"))) {
                // re-read before anything is advised or granted (owner, LDAP first login §24): never the old unit's scope; the same
                // request starts over at the person's current unit, through that unit's route
                requireHolder(ctx, requestId, in.taskId());
                return reroute(ctx, requestId, (UUID) a.get("unit_org_id"), current, isFinal);
            }
            if ("REROUTE".equals(in.decision())) {
                throw ApiException.validation(current == null ? "لم يعد لمقدم الطلب وحدة؛ ارفض الطلب." : "وحدة مقدم الطلب لم تتغير؛ لا حاجة لإعادة التوجيه.");
            }
        }
        if ("APPROVE".equals(in.decision())) {
            // the final approval checks the person, the unit, the scope and each permission against today, not against the request
            String personStatus = jdbc.sql("select status from person where id = :p").param("p", a.get("person_id")).query(String.class).single();
            if (!"ACTIVE".equals(personStatus)) {
                throw ApiException.validation("مقدم الطلب لم يعد نشطاً في الموارد البشرية؛ لا يُعتمد الطلب.");
            }
            UUID current = unitOf((UUID) a.get("person_id"));
            if (current == null) {
                // nowhere to move it: nothing is granted, and the refusal is audited on its own
                Map<String, Object> changed = new LinkedHashMap<>();
                changed.put("requestedFor", String.valueOf(a.get("unit_org_id")));
                changed.put("now", null);
                changed.put("final", isFinal);
                apart.executeWithoutResult(t -> audit.recordAs(ctx.actor(), "ACCESS_REQUEST_UNIT_CHANGED", "REQUEST", requestId.toString(), null,
                        changed, UNIT_CHANGED));
                throw ApiException.validation("لم يعد لمقدم الطلب وحدة؛ ارفض الطلب ليقدّم طلباً جديداً حين تكون له وحدة.");
            }
            UUID unit = (UUID) a.get("unit_org_id");
            List<String> allowed = allowedRoles(a);
            if (isFinal) {
                requireHolder(ctx, requestId, in.taskId()); // before anything about the plan is answered
                List<GrantAdminService.AccessGrantSpec> specs = in.grants();
                Scope one = null;
                if (specs == null) {
                    List<String> chosen = in.roles() == null ? List.of() : in.roles().stream().distinct().toList();
                    if (chosen.isEmpty() || !allowed.containsAll(chosen)) {
                        throw ApiException.validation("اختر صلاحية واحدة على الأقل من القائمة.");
                    }
                    one = in.scope() != null ? checkScope(in.scope(), unit, ctx, true)
                            : checkScope(storedScope(a.get(a.get("advised_scope") != null ? "advised_scope" : "asked_scope")), unit, ctx, true);
                    GrantAdminService.ScopeInput each = scopeInput(one, unit);
                    specs = chosen.stream().map(role -> new GrantAdminService.AccessGrantSpec(role, each, null, null)).toList();
                }
                // one plan for every final approval: what it may give, how far, and what it replaces are checked here and written by it
                List<GrantAdminService.PlannedGrant> plan = grants.planAccessGrants(ctx, (String) task.get("role_code"), (UUID) a.get("person_id"), unit,
                        specs, new HashSet<>(allowed));
                List<String> refused = plan.stream().flatMap(p -> p.problems().stream()).distinct().toList();
                if (!refused.isEmpty()) {
                    throw ApiException.validation(String.join(" ", refused));
                }
                if (in.fingerprint() != null && !in.fingerprint().equals(fingerprint((UUID) a.get("person_id"), unit, plan))) {
                    throw new ApiException(ErrorCode.STALE_REVISION, "تغيرت الصلاحيات أو نطاقاتها بعد المعاينة؛ راجع «الصلاحيات التي ستصبح فعالة» مرة أخرى ثم اعتمد.");
                }
                List<String> given = plan.stream().map(p -> p.grant().roleCode()).toList();
                jdbc.sql("update access_request set granted = string_to_array(:roles, ','), granted_scope = cast(:scope as jsonb), granted_detail = cast(:d as jsonb) where request_id = :r")
                        .param("roles", String.join(",", given)).param("scope", scopeJson(one))
                        .param("d", json.write(plan.stream().map(GrantAdminService.PlannedGrant::spec).toList())).param("r", requestId).update();
                Map<String, Object> what = new LinkedHashMap<>();
                what.put("roles", given);
                what.put("grants", plan.stream().map(p -> {
                    Map<String, Object> g = new LinkedHashMap<>();
                    g.put("role", p.grant().roleCode());
                    g.put("scope", p.scopeText());
                    g.put("seat", p.seat());
                    g.put("validTo", p.grant().validTo() == null ? null : p.grant().validTo().toString());
                    g.put("held", p.held());
                    g.put("replaced", p.replaces().size());
                    return g;
                }).toList());
                audit.recordAs(ctx.actor(), "ACCESS_REQUEST_FINAL_APPROVED", "REQUEST", requestId.toString(), null, what, in.note());
                return close(ctx, requestId, in);
            }
            List<String> roles = in.roles() == null ? List.of() : in.roles().stream().distinct().toList();
            if (!rejectAdvice && (roles.isEmpty() || !allowed.containsAll(roles))) {
                throw ApiException.validation("اختر صلاحية واحدة على الأقل من القائمة.");
            }
            Scope scope = in.scope() != null ? checkScope(in.scope(), unit, ctx, false)
                    : checkScope(storedScope(a.get(a.get("advised_scope") != null ? "advised_scope" : "asked_scope")), unit, ctx, false);
            jdbc.sql("""
                    update access_request set recommended = string_to_array(:roles, ','), reviewed_name = :by, reviewed_at = :now, recommend_reject = :rej,
                           review_note = :note, recommended_scope = cast(:scope as jsonb) where request_id = :r""")
                    .param("roles", rejectAdvice ? "" : String.join(",", roles)).param("by", employment.rankedName(ctx.personId())).param("now", Db.ts(now))
                    .param("rej", rejectAdvice).param("note", in.note()).param("scope", scopeJson(scope)).param("r", requestId).update();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("roles", roles);
            detail.put("scope", scope == null ? "ROLE" : scope.mode());
            detail.put("recommendReject", rejectAdvice);
            audit.recordAs(ctx.actor(), "ACCESS_REQUEST_RECOMMENDED", "REQUEST", requestId.toString(), null, detail, in.note());
            Map<String, Object> passed = close(ctx, requestId, in);
            outbox.enqueue("REQUEST", requestId.toString(), "ACCESS_RECOMMENDED", Map.of("requestId", requestId.toString()));
            return passed;
        }
        return close(ctx, requestId, in);
    }

    /** One scope for all the roles as each grant states it; none: each role's own default reach. */
    private static GrantAdminService.ScopeInput scopeInput(Scope s, UUID unit) {
        if (s == null) {
            return null;
        }
        return switch (s.mode()) {
            case "ALL" -> new GrantAdminService.ScopeInput("CUSTOM", true, "AND", List.of());
            case "UNIT", "UNIT_TREE" -> new GrantAdminService.ScopeInput("CUSTOM", false, "AND",
                    List.of(new GrantAdminService.TargetInput("ORGANIZATION", unit.toString(), "UNIT_TREE".equals(s.mode()), null)));
            default -> new GrantAdminService.ScopeInput("CUSTOM", false, "AND", s.ids().stream().map(id -> new GrantAdminService.TargetInput(
                    "SITES".equals(s.mode()) ? "SITE" : "ORGANIZATION", id.toString(), false, null)).toList());
        };
    }

    /** The engine's decision on the task (who may decide it is checked there, and everything rolls back with it). */
    private Map<String, Object> close(AccessContext ctx, UUID requestId, Decide in) {
        int revision = jdbc.sql("select current_revision from request where id = :r").param("r", requestId).query(Integer.class).single();
        decisions.decideAccess(ctx, UUID.fromString(in.taskId()), new DecisionInput(in.decision(), in.note(), null, revision, null, null));
        String status = jdbc.sql("select status from request where id = :r").param("r", requestId).query(String.class).single();
        // returned stays open: it is the same request, sent again after the person changes it
        if (!"SUBMITTED".equals(status) && !"RETURNED".equals(status)) {
            jdbc.sql("update access_request set open = false where request_id = :r").param("r", requestId).update();
        }
        return Map.of("status", status);
    }

    static final String UNIT_CHANGED = "الوحدة تغيرت أثناء طلب الصلاحية";

    /** Everything the reviewer or the final approver may give for this request: what is offered, asked and advised. */
    private List<String> allowedRoles(Map<String, Object> a) {
        List<String> allowed = new ArrayList<>(offered(EVERYONE));
        allowed.addAll(offered(SHOWN));
        allowed.addAll(offered(MANAGER));
        allowed.addAll(list(a.get("asked")));
        allowed.addAll(list(a.get("advised")));
        return allowed;
    }

    /** Which of these roles are a responsibility of the unit (a seat its current holder occupies, ADR-066), for the page. */
    private List<String> seatRoles(List<String> a, List<String> b) {
        List<String> codes = new ArrayList<>(a);
        b.stream().filter(c -> !codes.contains(c)).forEach(codes::add);
        if (codes.isEmpty()) {
            return List.of();
        }
        String seatPermissions = String.join(",", Permission.STAGE_DECISIONS.stream().map(Enum::name).toList());
        return jdbc.sql("select code from role_def where code = any(string_to_array(:c, ',')) and permissions && string_to_array(:p, ',')::text[]")
                .param("c", String.join(",", codes)).param("p", seatPermissions).query(String.class).list();
    }

    /** The caller holds this open task now (the same list as «طلبات الصلاحية»), or the request is not theirs to act on. */
    private void requireHolder(AccessContext ctx, UUID requestId, String taskId) {
        if (decisions.accessTasks(ctx).stream().noneMatch(t -> t.id().equals(taskId) && t.requestId().equals(requestId.toString()))) {
            throw ApiException.notFound();
        }
    }

    /**
     * The person moved while their access request waited (owner, LDAP first login §24): nothing is advised or granted for the old
     * unit. The SAME request — its number, history and earlier revisions kept — starts over at the person's current unit as a
     * new revision: the old unit's open steps are cancelled, the advice and any scope tied to the old unit are cleared (a scope
     * of «وحدتي» or «وحدتي والتابعة» still reads the same), and the route is derived again from the current unit (its access
     * manager, or straight to the final approval when none covers it). Audited «الوحدة تغيرت أثناء طلب الصلاحية».
     */
    private Map<String, Object> reroute(AccessContext ctx, UUID requestId, UUID from, UUID to, boolean atFinal) {
        Map<String, Object> r = jdbc.sql("select number, type_code, current_revision, process_instance_id from request where id = :r for update")
                .param("r", requestId).query().singleRow();
        Map<String, Object> a = jdbc.sql("select array_to_string(requested, ',') as asked, reason, requested_scope::text as asked_scope from access_request where request_id = :r")
                .param("r", requestId).query().singleRow();
        String type = (String) r.get("type_code");
        WorkflowService.PublishedWorkflow wf = workflows.latestPublished(type);
        if (wf == null) {
            throw new ApiException(ErrorCode.WORKFLOW_NOT_PUBLISHED, "لم يُفعَّل بعد مسار طلب الصلاحيات؛ راجع مدير النظام.");
        }
        Scope asked = storedScope(a.get("asked_scope"));
        Scope kept = asked != null && List.of("UNIT", "UNIT_TREE").contains(asked.mode()) ? asked : null;
        List<String> roles = list(a.get("asked"));
        Instant now = clock.instant();
        int revision = ((Number) r.get("current_revision")).intValue() + 1;
        UUID form = forms.latestPublished(type).id();
        UUID policy = policies.current().id();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("roles", roles);
        values.put("reason", a.get("reason"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("subject", "طلب صلاحيات");
        Map<String, Object> noPeriod = new LinkedHashMap<>();
        noPeriod.put("start", null);
        noPeriod.put("end", null);
        data.put("period", noPeriod);
        data.put("ownerOrgId", to.toString());
        data.put("resourceIds", List.of());
        data.put("participantOrgIds", List.of());
        data.put("infoOrgIds", List.of());
        data.put("values", values);
        data.put("formVersionId", form.toString());
        data.put("workflowVersionId", wf.id().toString());
        jdbc.sql("""
                insert into request_revision(id, request_id, revision, data, form_version_id, workflow_version_id, policy_version_id,
                    submitted_by, submitted_at, content_sha256, carried_stages)
                values (:id, :req, :rev, cast(:data as jsonb), :form, :wf, :pol, :by, :now, :sha, '{}')""")
                .param("id", UUID.randomUUID()).param("req", requestId).param("rev", revision).param("data", json.write(data)).param("form", form)
                .param("wf", wf.id()).param("pol", policy).param("by", jdbc.sql("select created_by from request where id = :r").param("r", requestId).query(UUID.class).single())
                .param("now", Db.ts(now)).param("sha", Hashing.sha256(json.canonical(data))).update();
        jdbc.sql("""
                update access_request set unit_org_id = :u, requested_scope = cast(:scope as jsonb), recommended = null, recommended_scope = null,
                       recommend_reject = false, reviewed_name = null, reviewed_at = null, review_note = null, granted = null, granted_scope = null,
                       granted_detail = null where request_id = :r""")
                .param("u", to).param("scope", scopeJson(kept)).param("r", requestId).update();
        jdbc.sql("update task_assignment set status = 'CANCELLED', closed_at = :now where request_id = :r and status = 'OPEN'")
                .param("now", Db.ts(now)).param("r", requestId).update();
        if (r.get("process_instance_id") != null) {
            runtime.deleteProcessInstance((String) r.get("process_instance_id"), "UNIT_CHANGED");
        }
        // the route is derived when the process starts, from the request's owner: move it first
        jdbc.sql("update request set owner_org_id = :u, current_revision = :rev where id = :id")
                .param("u", to).param("rev", revision).param("id", requestId).update();
        Map<String, Object> vars = new HashMap<>();
        vars.put("requestId", requestId.toString());
        vars.put("revision", revision);
        ProcessInstance pi = runtime.startProcessInstanceById(wf.processDefinitionId(), requestId.toString(), vars);
        jdbc.sql("""
                update request set updated_at = :now, version = version + 1,
                       workflow_version_id = :wf, policy_version_id = :pol, process_instance_id = :pid where id = :id""")
                .param("now", Db.ts(now)).param("wf", wf.id()).param("pol", policy)
                .param("pid", pi.getId()).param("id", requestId).update();
        if (!pi.isEnded()) {
            taskSync.sync(requestId, revision, pi.getId(), wf.definition());
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("from", from.toString());
        detail.put("to", to.toString());
        detail.put("revision", revision);
        detail.put("rerouted", true);
        detail.put("atFinal", atFinal);
        audit.recordAs(ctx.actor(), "ACCESS_REQUEST_UNIT_CHANGED", "REQUEST", requestId.toString(), (String) r.get("number"), detail, UNIT_CHANGED);
        outbox.enqueue("REQUEST", requestId.toString(), "ACCESS_REROUTED", Map.of("requestId", requestId.toString(), "revision", revision));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "SUBMITTED");
        out.put("rerouted", true);
        out.put("unit", orgName(to));
        out.put("message", "نُقل مقدم الطلب إلى «" + orgName(to) + "»؛ أعيد توجيه الطلب نفسه إلى وحدته الحالية ولم يُمنح نطاق وحدته السابقة.");
        return out;
    }

    // ---- the final approval, role by role (ADR-069) ------------------------------------------------------------------

    /**
     * «الصلاحيات التي ستصبح فعالة» (owner §15): for each role, its anchor, scope in words, descendants, levels, units covered
     * today, validity, the unit's time routing for unit operations, and what blocks it — computed by the very plan the approval
     * writes. The fingerprint returned must come back with the approval; anything changed in between is refused.
     */
    public Map<String, Object> preview(AccessContext ctx, UUID requestId, Preview in) {
        if (in == null || in.taskId() == null) {
            throw ApiException.validation("حدد المهمة.");
        }
        requireHolder(ctx, requestId, in.taskId());
        Map<String, Object> a = jdbc.sql("""
                select person_id, unit_org_id, array_to_string(requested, ',') as asked, array_to_string(recommended, ',') as advised
                from access_request where request_id = :r and open""").param("r", requestId).query().listOfRows().stream().findFirst()
                .orElseThrow(ApiException::notFound);
        Map<String, Object> task = jdbc.sql("select final, role_code from task_assignment where id = cast(:t as uuid) and status = 'OPEN'")
                .param("t", in.taskId()).query().singleRow();
        if (!Boolean.TRUE.equals(task.get("final"))) {
            throw ApiException.validation("المعاينة للاعتماد النهائي؛ التوصية لا تفعّل شيئاً.");
        }
        UUID person = (UUID) a.get("person_id");
        UUID unit = (UUID) a.get("unit_org_id");
        List<GrantAdminService.PlannedGrant> plan = grants.planAccessGrants(ctx, (String) task.get("role_code"), person, unit, in.grants(),
                new HashSet<>(allowedRoles(a)));
        List<Map<String, Object>> lines = new ArrayList<>();
        for (GrantAdminService.PlannedGrant p : plan) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", p.grant().roleCode());
            m.put("roleName", p.roleName());
            m.put("seat", p.seat());
            m.put("kind", p.seat() ? "مسؤولية/مقعد الوحدة" : "صلاحية شخصية");
            m.put("home", Map.of("id", unit.toString(), "name", String.valueOf(orgName(unit))));
            m.put("mode", p.grant().scopeMode());
            m.put("all", p.grant().scopeAll());
            m.put("scopeText", p.scopeText());
            m.put("units", p.units());
            m.put("anchors", p.anchors());
            m.put("validFrom", p.spec().validFrom());
            m.put("validTo", p.spec().validTo());
            m.put("held", p.held());
            m.put("problems", p.problems());
            m.put("notes", p.notes());
            lines.add(m);
        }
        UUID current = unitOf(person);
        List<String> problems = new ArrayList<>(plan.stream().flatMap(p -> p.problems().stream()).toList());
        if (current != null && !current.equals(unit)) {
            problems.add(0, "نُقل مقدم الطلب إلى «" + orgName(current) + "» بعد تقديمه؛ يُعاد توجيه الطلب إلى وحدته الحالية ولا يُمنح نطاق وحدته السابقة.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("person", jdbc.sql("select display_name from person where id = :p").param("p", person).query(String.class).single());
        out.put("unit", orgName(unit));
        out.put("lines", lines);
        out.put("problems", problems);
        out.put("fingerprint", fingerprint(person, unit, plan));
        return out;
    }

    /** The approval's fingerprint: the person, the unit and every role with its normalised scope and validity. */
    private String fingerprint(UUID person, UUID unit, List<GrantAdminService.PlannedGrant> plan) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("person", person.toString());
        m.put("unit", unit.toString());
        m.put("grants", plan.stream().map(GrantAdminService.PlannedGrant::spec).toList());
        return Hashing.sha256(json.canonical(m));
    }

    /**
     * The units the final approver may anchor a role at, for the request's person: the branch of their main unit (MAIN_UNIT_ID
     * = ID, ADR-064), else of the top of their unit's path, with each unit's HR level — for whoever holds an open step of this
     * request (a final approver needs no other right to read the tree). At most 3,000 units.
     */
    public Map<String, Object> scopeTree(AccessContext ctx, UUID requestId) {
        if (decisions.accessTasks(ctx).stream().noneMatch(t -> t.requestId().equals(requestId.toString()))) {
            throw ApiException.notFound();
        }
        UUID unit = jdbc.sql("select unit_org_id from access_request where request_id = :r").param("r", requestId).query(UUID.class).single();
        List<Map<String, Object>> path = jdbc.sql("""
                with recursive up(id, parent_id, depth) as (
                  select id, parent_id, 0 from organization where id = :u
                  union all select o.id, o.parent_id, up.depth + 1 from organization o join up on o.id = up.parent_id)
                select up.id, up.depth, exists (select 1 from main_unit mu where mu.organization_id = up.id) as main from up
                order by up.depth""").param("u", unit).query().listOfRows();
        UUID root = path.stream().filter(p -> Boolean.TRUE.equals(p.get("main"))).map(p -> (UUID) p.get("id")).findFirst()
                .orElse((UUID) path.get(path.size() - 1).get("id"));
        List<Map<String, Object>> units = jdbc.sql("""
                with recursive t(id, name, parent_id, depth) as (
                  select id, name, parent_id, 0 from organization where id = :root
                  union all select o.id, o.name, o.parent_id, t.depth + 1 from organization o join t on o.parent_id = t.id where o.status = 'ACTIVE')
                select t.id, t.name, t.parent_id, t.depth, coalesce(h.level, o.level) as level, exists (select 1 from main_unit mu where mu.organization_id = t.id) as main from t join organization o on o.id = t.id
                  left join hr_unit h on h.external_id = o.source_external_id and h.snapshot_id = (select id from hr_snapshot where status = 'PUBLISHED')
                order by t.depth, t.name limit 3000""").param("root", root).query().listOfRows().stream().map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", r.get("id").toString());
                    m.put("name", r.get("name"));
                    m.put("parentId", r.get("id").equals(root) || r.get("parent_id") == null ? null : r.get("parent_id").toString());
                    m.put("depth", r.get("depth"));
                    m.put("level", r.get("level"));
                    m.put("main", r.get("main"));
                    return m;
                }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unitId", unit.toString());
        out.put("rootId", root.toString());
        out.put("path", path.stream().map(p -> p.get("id").toString()).toList());
        out.put("units", units);
        return out;
    }
}
