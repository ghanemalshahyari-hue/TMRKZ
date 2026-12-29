package ae.mover.system;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.access.StepStatus;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.hr.TaskRealignment;
import ae.mover.stationing.RestationingService;

/**
 * «إدارة الطلبات» (owner, 28 Dec 2026; ADR-143), first «صحة الطلبات» (20 Nov 2026): every open request of the three kinds —
 * stationing, facility and permission — where it waits, who can decide it there now, and in plain words why it is stuck when it
 * is. Reading changes nothing. One action: the system administrator directs the waiting step to a unit chosen from the
 * hierarchy ({@link #direct}); he never decides the request, and whoever directs a step does not decide it.
 */
@Service
public class RequestHealthService {

    private static final Logger log = LoggerFactory.getLogger(RequestHealthService.class);
    private static final Duration STAGE_WARN = Duration.ofHours(24);
    private static final Duration STAGE_STUCK = Duration.ofDays(3);
    private static final int MAX_LIST = 200;

    public enum Health { HEALTHY, WAITING_REQUESTER, WARNING, STUCK }

    public record HealthReason(String code, String message) {
    }

    public record RepairHint(String code, String label, String endpoint, String why) {
    }

    public record DirectInput(String stepId, String unitId, String reason) {
    }

    /** The family of a request, as the page filters and names it. */
    private static final String STATIONING = "STATIONING";

    public record Row(
            UUID id,
            String number,
            String family,
            String title,
            String state,
            String kind,
            String waitingAt,
            boolean directed,
            UUID requestingUnitId,
            String requestingUnitName,
            Instant updatedAt,
            Health health,
            HealthReason reason) {
    }

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final Clock clock;
    private final RestationingService restationing;
    private final TaskRealignment tasks;

    // The last scan result in memory: on an installation of a few thousand requests this is enough; a table comes with
    // the first real scale demand.
    private volatile Map<UUID, Row> lastScan = new ConcurrentHashMap<>();
    private volatile Instant lastScanAt = Instant.EPOCH;

    public RequestHealthService(JdbcClient jdbc, AuditService audit, Clock clock, RestationingService restationing, TaskRealignment tasks) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
        this.restationing = restationing;
        this.tasks = tasks;
    }

    /** The small summary for the admin's home widget. All reads, no writes. */
    public Map<String, Object> summary(AccessContext ctx) {
        ctx.require(Permission.CONFIGURE);
        refresh(Duration.ofMinutes(1));
        Map<Health, Long> byHealth = new LinkedHashMap<>();
        for (Health h : Health.values()) byHealth.put(h, 0L);
        for (Row r : lastScan.values()) byHealth.merge(r.health(), 1L, Long::sum);
        long outboxPending = jdbc.sql("select count(*) from stationing_outbox where state = 'PENDING'").query(Long.class).single();
        long outboxFailed = jdbc.sql("select count(*) from stationing_outbox where state = 'FAILED'").query(Long.class).single();
        // Only signed-in people (who have an identity_link) are counted; the rest of the HR mirror is intentional.
        long peopleWithoutLocalUnit = jdbc.sql("""
                select count(*) from person p
                where p.status = 'ACTIVE' and p.source in ('HR', 'DIRECTORY')
                  and exists (select 1 from identity_link il where il.person_id = p.id)
                  and not exists (select 1 from membership m where m.person_id = p.id
                                   and m.valid_from <= now() and (m.valid_to is null or m.valid_to > now()))
                """).query(Long.class).optional().orElse(0L);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("scannedAt", lastScanAt == Instant.EPOCH ? null : lastScanAt.toString());
        m.put("open", lastScan.size());
        m.put("healthy", byHealth.get(Health.HEALTHY));
        m.put("waitingRequester", byHealth.get(Health.WAITING_REQUESTER));
        m.put("warning", byHealth.get(Health.WARNING));
        m.put("stuck", byHealth.get(Health.STUCK));
        m.put("outboxPending", outboxPending);
        m.put("outboxFailed", outboxFailed);
        m.put("peopleWithoutLocalUnit", peopleWithoutLocalUnit);
        return m;
    }

    /** Admin search: the open requests that match, enriched with health, with no decision context exposed. */
    public List<Map<String, Object>> search(AccessContext ctx, String q, String stateFilter, String healthFilter, int limit) {
        ctx.require(Permission.CONFIGURE);
        refresh(Duration.ofSeconds(5));
        String like = q == null ? null : "%" + q.trim() + "%";
        List<Row> rows = new ArrayList<>(lastScan.values());
        // what is stuck first, then what waits longest
        rows.sort(java.util.Comparator.comparing((Row r) -> r.health()).reversed().thenComparing(Row::updatedAt));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Row r : rows) {
            if (healthFilter != null && !healthFilter.isBlank() && !healthFilter.equalsIgnoreCase(r.health().name())) continue;
            if (stateFilter != null && !stateFilter.isBlank() && !stateFilter.equalsIgnoreCase(r.state())) continue;
            if (like != null && !like.equals("%%") && !r.number().toLowerCase().contains(q.trim().toLowerCase())
                    && !(r.requestingUnitName() != null && r.requestingUnitName().contains(q.trim()))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id().toString());
            m.put("number", r.number());
            m.put("family", r.family());
            m.put("title", r.title());
            m.put("state", r.state());
            m.put("kind", r.kind());
            m.put("waitingAt", r.waitingAt());
            m.put("directed", r.directed());
            m.put("requestingUnit", r.requestingUnitName());
            m.put("updatedAt", r.updatedAt().toString());
            m.put("health", r.health().name());
            m.put("reasonCode", r.reason() == null ? null : r.reason().code());
            m.put("reasonText", r.reason() == null ? null : r.reason().message());
            out.add(m);
            if (out.size() >= Math.min(MAX_LIST, Math.max(10, limit))) break;
        }
        audit.recordAs(ctx.actor(), "SYSTEM_REQUEST_HEALTH_SEARCHED", "SYSTEM", "request-health", "إدارة الطلبات",
                Map.of("q", q == null ? "" : q, "state", stateFilter == null ? "" : stateFilter, "health",
                        healthFilter == null ? "" : healthFilter, "returned", out.size()), null);
        return out;
    }

    /** Diagnose one request by number or id. Writes nothing on the request itself. */
    public Map<String, Object> diagnose(AccessContext ctx, String identifier) {
        ctx.require(Permission.CONFIGURE);
        Map<String, Object> req = findRequest(identifier);
        if (req == null) {
            return diagnoseOther(ctx, other(identifier));
        }
        UUID requestId = (UUID) req.get("id");
        String state = (String) req.get("state");
        String number = (String) req.get("number");
        UUID requestingUnit = (UUID) req.get("requesting_unit_id");

        // Open stages: the undecided stages on the request's current route, in order.
        int routeNo = ((Number) req.get("route_no")).intValue();
        List<Map<String, Object>> stages = jdbc.sql("""
                select position, stage_key, permission, label, final_stage, decided_by, decided_at, mark
                from restationing_stage where request_id = :r and route_no = :n order by position
                """).param("r", requestId).param("n", routeNo).query().listOfRows();

        List<StepStatus> open = restationing.openStep(requestId).map(List::of).orElse(List.of());
        Instant lastDecidedAt = stages.stream()
                .map((s) -> Db.toInstant(s.get("decided_at")))
                .filter(java.util.Objects::nonNull)
                .max(Instant::compareTo).orElse(Db.toInstant(req.get("created_at")));
        Instant now = clock.instant();
        Duration sinceLast = lastDecidedAt == null ? Duration.ZERO : Duration.between(lastDecidedAt, now);

        // Outbox events for this request's unit (the sender keys by organization_id; the request's requesting unit is the correct lookup).
        List<Map<String, Object>> outboxFailed = jdbc.sql("""
                select event_id, event_type, state, attempts, last_error, available_at, created_at
                from stationing_outbox where organization_id = :o and state = 'FAILED' order by seq desc limit 10
                """).param("o", requestingUnit).query().listOfRows();
        List<Map<String, Object>> outboxPending = jdbc.sql("""
                select event_id, event_type, state, attempts, available_at, created_at
                from stationing_outbox where organization_id = :o and state = 'PENDING' order by seq desc limit 10
                """).param("o", requestingUnit).query().listOfRows();

        // Health is decided from the signals above and the request's state.
        Health h;
        HealthReason reason;
        List<RepairHint> hints = new ArrayList<>();
        if (!outboxFailed.isEmpty()) {
            h = Health.STUCK;
            reason = new HealthReason("FAILED_EVENT", "فشل حدث تمركز بعد " + outboxFailed.get(0).get("attempts")
                    + " محاولات: " + firstLine(outboxFailed.get(0).get("last_error")));
        } else if ("RETURNED_FOR_CHANGES".equals(state)) {
            h = Health.WAITING_REQUESTER;
            reason = new HealthReason("RETURNED", "الطلب مُعاد إلى مقدم الطلب بانتظار تعديله.");
        } else if ("PAUSED_HIERARCHY_CHANGED".equals(state)) {
            h = Health.STUCK;
            reason = new HealthReason("HIERARCHY_CHANGED", "تغيّرت السلسلة الهرمية منذ إنشاء المسار؛ يحتاج إعادة بناء المسار قبل الاستئناف.");
        } else if ("APPROVED_NOT_ACTIVATED".equals(state)) {
            h = Health.WARNING;
            reason = new HealthReason("NOT_ACTIVATED", "اكتملت الاعتمادات ولم يُفعَّل الطلب بعد.");
            if (!outboxPending.isEmpty()) {
                hints.add(new RepairHint("CHECK_OUTBOX", "فحص حالة إخراج أحداث التفعيل",
                        "/api/v1/stationing/outbox?state=PENDING", "لا يتطلب تعديل الطلب."));
            }
        } else if (open.isEmpty()) {
            h = Health.HEALTHY;
            reason = new HealthReason("OK", "كل المراحل مقررة؛ الطلب في حالة نهائية.");
        } else {
            Finding f = finding(open, now);
            h = f.health();
            reason = f.reason();
            hints.addAll(f.hints());
        }

        // Summary payload — no decision content, no request body — just the diagnosis.
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", requestId.toString());
        out.put("number", number);
        out.put("family", STATIONING);
        out.put("title", stationingTitle(req));
        out.put("state", state);
        out.put("kind", req.get("kind"));
        out.put("steps", stepViews(open));
        out.put("directable", !open.isEmpty());
        out.put("requestingUnit", req.get("requesting_unit_name"));
        out.put("createdAt", Db.toInstant(req.get("created_at")).toString());
        out.put("updatedAt", Db.toInstant(req.get("updated_at")).toString());
        out.put("lastDecidedAt", lastDecidedAt == null ? null : lastDecidedAt.toString());
        out.put("sinceLastHours", sinceLast.toHours());
        out.put("routeNo", routeNo);
        List<Map<String, Object>> stageView = new ArrayList<>();
        for (Map<String, Object> s : stages) {
            Map<String, Object> sv = new LinkedHashMap<>();
            sv.put("position", ((Number) s.get("position")).intValue());
            sv.put("stageKey", s.get("stage_key"));
            sv.put("label", s.get("label"));
            sv.put("permission", s.get("permission"));
            sv.put("final", s.get("final_stage"));
            sv.put("decided", s.get("mark") != null);
            sv.put("mark", s.get("mark"));
            sv.put("decidedAt", s.get("decided_at") == null ? null : Db.toInstant(s.get("decided_at")).toString());
            stageView.add(sv);
        }
        out.put("stages", stageView);
        out.put("health", h.name());
        out.put("reason", Map.of("code", reason.code(), "message", reason.message()));
        out.put("repairs", hints.stream().map(this::repairMap).toList());
        out.put("outboxFailed", outboxFailed.stream().map(this::outboxMap).toList());
        out.put("outboxPending", outboxPending.stream().map(this::outboxMap).toList());

        audit.recordAs(ctx.actor(), "SYSTEM_REQUEST_HEALTH_READ", "REQUEST", requestId.toString(), number,
                Map.of("health", h.name(), "reason", reason.code(), "state", state), null);
        return out;
    }

    /** The scanner ticks every five minutes (owner, 20 Nov 2026) and updates the in-memory map. Writes nothing. */
    @Scheduled(fixedDelayString = "${tmrkz.health.tick-seconds:300}000")
    public void scan() {
        try {
            lastScan = computeAll();
            lastScanAt = clock.instant();
        } catch (RuntimeException e) {
            log.warn("request health scan failed: {}", e.toString());
        }
    }

    /** Scans again when the last scan is older than {@code age}: an approver just added is seen without waiting for the tick. */
    private void refresh(Duration age) {
        if (Duration.between(lastScanAt, clock.instant()).compareTo(age) > 0) {
            scan();
        }
    }

    /** What an open step's state says about its request. */
    private record Finding(Health health, HealthReason reason, List<RepairHint> hints) {
    }

    /** The worst of the open steps: nobody can decide one, then one waiting long, then an ordinary wait. */
    private Finding finding(List<StepStatus> open, Instant now) {
        StepStatus stuck = open.stream().filter(s -> s.problem() != null).findFirst().orElse(null);
        if (stuck != null) {
            return new Finding(Health.STUCK, new HealthReason(stuck.problem(), "لا يتقدم الطلب عند «" + stuck.name() + "»: " + stuck.problemText()),
                    List.of(new RepairHint("ASSIGN_HOLDER", "منح الصلاحية لمعتمد في الجهة نفسها", "/#permissions",
                            "يصل إليه الطلب المنتظر فور منحه، دون إعادة إرسال.")));
        }
        StepStatus oldest = open.stream().min(java.util.Comparator.comparing(StepStatus::since)).orElseThrow();
        Duration since = Duration.between(oldest.since(), now);
        if (since.compareTo(STAGE_STUCK) > 0) {
            return new Finding(Health.WARNING, new HealthReason("NO_PROGRESS_LONG", "«" + oldest.name() + "» دون قرار منذ " + since.toDays() + " يوماً."), List.of());
        }
        if (since.compareTo(STAGE_WARN) > 0) {
            return new Finding(Health.WARNING, new HealthReason("NO_PROGRESS", "«" + oldest.name() + "» دون قرار منذ " + since.toHours() + " ساعة."), List.of());
        }
        return new Finding(Health.HEALTHY, new HealthReason("WAITING_DECISION", "ينتظر قرار «" + oldest.name() + "» (ليس عطلاً)."), List.of());
    }

    private static String stationingTitle(Map<String, Object> req) {
        if ("EXTENSION".equals(req.get("kind"))) {
            return "تمديد تمركز مؤقت";
        }
        return "DEPLOYMENT_AREAS".equals(req.get("purpose")) ? "مناطق الانتشار" : "إعادة التمركز";
    }

    private String unitName(UUID unit) {
        return unit == null ? null : jdbc.sql("select name from organization where id = :o").param("o", unit).query(String.class).optional().orElse(null);
    }

    private String waitingAt(List<StepStatus> open) {
        return open.isEmpty() ? null : open.stream().map(s -> unitName(s.unit() != null ? s.unit() : s.home()))
                .filter(java.util.Objects::nonNull).distinct().collect(java.util.stream.Collectors.joining("، "));
    }

    private List<Map<String, Object>> stepViews(List<StepStatus> open) {
        return open.stream().map(this::stepView).toList();
    }

    private Map<String, Object> stepView(StepStatus s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id().toString());
        m.put("name", s.name());
        m.put("capacity", s.capacity());
        m.put("unit", unitRef(s.unit()));
        m.put("directed", s.directed());
        m.put("home", unitRef(s.home()));
        m.put("since", s.since() == null ? null : s.since().toString());
        m.put("people", people(s.people()));
        m.put("problem", s.problem());
        m.put("problemText", s.problemText());
        return m;
    }

    private Map<String, Object> unitRef(UUID unit) {
        if (unit == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", unit.toString());
        m.put("name", unitName(unit));
        return m;
    }

    private List<String> people(List<UUID> ids) {
        return ids.isEmpty() ? List.of() : jdbc.sql("select display_name from person where id = any(string_to_array(:ids, ',')::uuid[]) order by display_name")
                .param("ids", Db.ids(ids)).query(String.class).list();
    }

    // ---- facility and permission requests -----------------------------------------------------------------------

    private static final String OTHERS = """
            select r.id, r.number, r.status as state, ty.name as title, ty.kind as family, r.owner_org_id as requesting_unit_id,
                   o.name as requesting_unit_name, r.updated_at, r.created_at
            from request r join request_type ty on ty.code = r.type_code join organization o on o.id = r.owner_org_id
            """;

    private Map<String, Object> other(String identifier) {
        String id = identifier == null ? "" : identifier.trim();
        boolean uuid = id.matches("^[0-9a-fA-F-]{36}$");
        return jdbc.sql(OTHERS + (uuid ? "where r.id = cast(:id as uuid) and r.status <> 'DRAFT'" : "where upper(r.number) = upper(:id) and r.status <> 'DRAFT'"))
                .param("id", id).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "لا يوجد طلب بهذا الرقم."));
    }

    private Finding otherFinding(String state, List<StepStatus> open, Instant now) {
        if ("RETURNED".equals(state)) {
            return new Finding(Health.WAITING_REQUESTER, new HealthReason("RETURNED", "الطلب مُعاد إلى مقدم الطلب بانتظار تعديله."), List.of());
        }
        if (open.isEmpty()) {
            return "SUBMITTED".equals(state)
                    ? new Finding(Health.STUCK, new HealthReason("NO_STEP", "الطلب مُرسل ولا توجد له خطوة مفتوحة؛ يحتاج فحص الدعم."), List.of())
                    : new Finding(Health.HEALTHY, new HealthReason("OK", "لا خطوة تنتظر قراراً في هذا الطلب."), List.of());
        }
        return finding(open, now);
    }

    private static String family(Map<String, Object> req) {
        return "ACCESS".equals(req.get("family")) ? "ACCESS" : "FACILITY";
    }

    private Map<String, Object> diagnoseOther(AccessContext ctx, Map<String, Object> req) {
        UUID id = (UUID) req.get("id");
        String state = (String) req.get("state");
        Instant now = clock.instant();
        List<StepStatus> open = tasks.steps(id);
        Finding f = otherFinding(state, open, now);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id.toString());
        out.put("number", req.get("number"));
        out.put("family", family(req));
        out.put("title", req.get("title"));
        out.put("state", state);
        out.put("kind", req.get("family"));
        out.put("steps", stepViews(open));
        out.put("directable", !open.isEmpty());
        out.put("requestingUnit", req.get("requesting_unit_name"));
        out.put("createdAt", Db.toInstant(req.get("created_at")).toString());
        out.put("updatedAt", Db.toInstant(req.get("updated_at")).toString());
        Instant last = jdbc.sql("select max(decided_at) as at from decision where request_id = :r").param("r", id)
                .query((rs, n) -> Db.instant(rs, "at")).optional().orElse(null);
        Instant since = last != null ? last : Db.toInstant(req.get("created_at"));
        out.put("lastDecidedAt", last == null ? null : last.toString());
        out.put("sinceLastHours", Duration.between(since, now).toHours());
        out.put("routeNo", 1);
        int[] n = {0};
        List<Map<String, Object>> stages = new ArrayList<>();
        for (Map<String, Object> t : jdbc.sql("""
                select stage_key, stage_name as name, final, status, closed_at, role_code, created_at from task_assignment
                where request_id = :r and status <> 'CANCELLED' and revision = (select current_revision from request where id = :r)
                union all select key, name, false, status, completed_at, role_code, created_at from execution_task where request_id = :r
                order by created_at""").param("r", id).query().listOfRows()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("position", ++n[0]);
            s.put("stageKey", t.get("stage_key"));
            s.put("label", t.get("name"));
            s.put("permission", null);
            s.put("final", t.get("final"));
            s.put("decided", !"OPEN".equals(t.get("status")));
            s.put("mark", "OPEN".equals(t.get("status")) ? null : t.get("status"));
            s.put("decidedAt", t.get("closed_at") == null ? null : Db.toInstant(t.get("closed_at")).toString());
            stages.add(s);
        }
        out.put("stages", stages);
        out.put("health", f.health().name());
        out.put("reason", Map.of("code", f.reason().code(), "message", f.reason().message()));
        out.put("repairs", f.hints().stream().map(this::repairMap).toList());
        out.put("outboxFailed", List.of());
        out.put("outboxPending", List.of());
        audit.recordAs(ctx.actor(), "SYSTEM_REQUEST_HEALTH_READ", "REQUEST", id.toString(), (String) req.get("number"),
                Map.of("health", f.health().name(), "reason", f.reason().code(), "state", state), null);
        return out;
    }

    // ---- directing (ADR-143) ------------------------------------------------------------------------------------

    /** Who would decide the waiting step at this unit, before the administrator directs it there. */
    public Map<String, Object> preview(AccessContext ctx, String identifier, String stepId, String unitId) {
        requireDirector(ctx);
        UUID unit = activeUnit(unitId);
        Map<String, Object> req = findRequest(identifier);
        StepStatus s = req != null ? restationing.previewStep((UUID) req.get("id"), unit, ctx.personId(), clock.instant())
                : tasks.preview((UUID) other(identifier).get("id"), uuid(stepId), unit, ctx.personId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unit", unitRef(unit));
        m.put("capacity", s.capacity());
        m.put("people", people(s.people()));
        m.put("ok", !s.people().isEmpty());
        m.put("message", s.people().isEmpty() ? s.problemText() : null);
        return m;
    }

    /** Directs the waiting step to a unit, or back to where it was when no unit is named; answers with the request as it is now. */
    public Map<String, Object> direct(AccessContext ctx, String identifier, DirectInput in) {
        requireDirector(ctx);
        String reason = in == null || in.reason() == null ? "" : in.reason().trim();
        if (reason.length() < 5 || reason.length() > 500) {
            throw ApiException.validation("اكتب سبب التوجيه (من 5 إلى 500 حرف).");
        }
        UUID unit = in.unitId() == null || in.unitId().isBlank() ? null : activeUnit(in.unitId());
        Map<String, Object> req = findRequest(identifier);
        if (req != null) {
            restationing.direct(ctx, (UUID) req.get("id"), uuid(in.stepId()), unit, reason, clock.instant());
        } else {
            tasks.direct(ctx, (UUID) other(identifier).get("id"), uuid(in.stepId()), unit, reason);
        }
        scan();
        return diagnose(ctx, identifier);
    }

    private static void requireDirector(AccessContext ctx) {
        if (!ctx.canEverywhere(Permission.CONFIGURE)) {
            throw ApiException.forbidden("توجيه الطلبات لمدير النظام.");
        }
    }

    private static UUID uuid(String text) {
        try {
            return UUID.fromString(text);
        } catch (RuntimeException e) {
            throw ApiException.validation("اختر الخطوة والجهة.");
        }
    }

    private UUID activeUnit(String id) {
        return jdbc.sql("select id from organization where id = :id and status = 'ACTIVE'").param("id", uuid(id)).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.validation("الجهة غير موجودة أو غير نشطة."));
    }

    private Map<UUID, Row> computeAll() {
        Map<UUID, Row> out = new ConcurrentHashMap<>();
        Instant now = clock.instant();
        for (Map<String, Object> req : jdbc.sql(OTHERS + """
                where r.status in ('SUBMITTED', 'RETURNED') or (r.status = 'APPROVED'
                  and exists (select 1 from execution_task e where e.request_id = r.id and e.status = 'OPEN'))""").query().listOfRows()) {
            UUID id = (UUID) req.get("id");
            List<StepStatus> open = "RETURNED".equals(req.get("state")) ? List.of() : tasks.steps(id);
            Finding f = otherFinding((String) req.get("state"), open, now);
            out.put(id, new Row(id, (String) req.get("number"), family(req), (String) req.get("title"), (String) req.get("state"),
                    (String) req.get("family"), waitingAt(open), open.stream().anyMatch(StepStatus::directed), (UUID) req.get("requesting_unit_id"),
                    (String) req.get("requesting_unit_name"), Db.toInstant(req.get("updated_at")), f.health(), f.reason()));
        }
        List<Map<String, Object>> open = jdbc.sql("""
                select r.id, r.number, r.state, r.kind, r.purpose, r.requesting_unit_id, o.name as requesting_unit_name,
                       r.updated_at, r.created_at, r.route_no
                from restationing_request r join organization o on o.id = r.requesting_unit_id
                where r.state in ('UNDER_REVIEW', 'RETURNED_FOR_CHANGES', 'PAUSED_HIERARCHY_CHANGED', 'APPROVED_NOT_ACTIVATED')
                """).query().listOfRows();
        for (Map<String, Object> req : open) {
            UUID id = (UUID) req.get("id");
            String state = (String) req.get("state");
            Instant updatedAt = Db.toInstant(req.get("updated_at"));
            Health h;
            HealthReason reason;
            List<StepStatus> steps = List.of();
            if ("RETURNED_FOR_CHANGES".equals(state)) {
                h = Health.WAITING_REQUESTER; reason = new HealthReason("RETURNED", "بانتظار تعديل مقدم الطلب.");
            } else if ("PAUSED_HIERARCHY_CHANGED".equals(state)) {
                h = Health.STUCK; reason = new HealthReason("HIERARCHY_CHANGED", "تغيّرت السلسلة الهرمية.");
            } else if ("APPROVED_NOT_ACTIVATED".equals(state)) {
                h = Health.WARNING; reason = new HealthReason("NOT_ACTIVATED", "اكتملت الاعتمادات ولم يُفعَّل.");
            } else {
                steps = restationing.openStep(id).map(List::of).orElse(List.of());
                Finding f = steps.isEmpty() ? new Finding(Health.HEALTHY, new HealthReason("OK", "كل المراحل مقررة."), List.of()) : finding(steps, now);
                h = f.health();
                reason = f.reason();
            }
            out.put(id, new Row(id, (String) req.get("number"), STATIONING, stationingTitle(req), state, (String) req.get("kind"),
                    waitingAt(steps), steps.stream().anyMatch(StepStatus::directed),
                    (UUID) req.get("requesting_unit_id"), (String) req.get("requesting_unit_name"),
                    updatedAt, h, reason));
        }
        return out;
    }

    private Map<String, Object> findRequest(String identifier) {
        String id = identifier == null ? "" : identifier.trim();
        if (id.isEmpty()) return null;
        if (id.matches("^[0-9a-fA-F-]{36}$")) {
            return jdbc.sql("""
                    select r.*, o.name as requesting_unit_name
                    from restationing_request r join organization o on o.id = r.requesting_unit_id
                    where r.id = :id""")
                    .param("id", UUID.fromString(id)).query().listOfRows().stream().findFirst().orElse(null);
        }
        return jdbc.sql("""
                select r.*, o.name as requesting_unit_name
                from restationing_request r join organization o on o.id = r.requesting_unit_id
                where upper(r.number) = upper(:n)""").param("n", id).query().listOfRows().stream().findFirst().orElse(null);
    }

    private Map<String, Object> outboxMap(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("eventId", row.get("event_id").toString());
        m.put("eventType", row.get("event_type"));
        m.put("state", row.get("state"));
        m.put("attempts", row.get("attempts"));
        m.put("lastError", row.get("last_error"));
        m.put("availableAt", row.get("available_at") == null ? null : Db.toInstant(row.get("available_at")).toString());
        m.put("createdAt", row.get("created_at") == null ? null : Db.toInstant(row.get("created_at")).toString());
        return m;
    }

    private Map<String, Object> repairMap(RepairHint h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", h.code());
        m.put("label", h.label());
        m.put("endpoint", h.endpoint());
        m.put("why", h.why());
        return m;
    }

    private static String firstLine(Object s) {
        if (s == null) return "";
        String t = s.toString();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }
}
