package ae.mover.requests;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.access.Grant;
import ae.mover.access.Permission;
import ae.mover.access.RequestScope;
import ae.mover.access.SeparationOfDuties;
import ae.mover.access.ViewLevel;
import ae.mover.audit.AuditService;
import ae.mover.audit.AuditService.Capacity;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.common.Hashing;
import ae.mover.signing.ApprovalSigner;
import ae.mover.signing.SigningJobs;
import ae.mover.common.Json;
import ae.mover.common.Times;
import ae.mover.outbox.OutboxService;
import ae.mover.policy.PolicyService;
import ae.mover.requests.Commands.DecisionInput;
import ae.mover.reservations.ReservationService;
import ae.mover.system.IdempotencyService;
import ae.mover.workflow.TaskSync;
import ae.mover.workflow.WorkflowDefinition;
import ae.mover.workflow.WorkflowRuntime;
import ae.mover.workflow.WorkflowService;

/**
 * Review decisions. For the final approval, the active-task check, revision check, current authorisation,
 * signature, reservation commit (all resources or none), decision record, approval document, audit row and outbox
 * event all happen in one database transaction shared with the embedded Flowable engine.
 */
@Service
public class DecisionService {

    public static final Set<String> REASON_CODES = Set.of("INCOMPLETE_DATA", "PERIOD_CONFLICT", "WRONG_FACILITY",
            "MISSING_ATTACHMENT", "OTHER");

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final AccessService access;
    private final TaskService taskService;
    private final RuntimeService runtime;
    private final TaskSync taskSync;
    private final WorkflowService workflows;
    private final WorkflowRuntime workflowRuntime;
    private final ReservationService reservations;
    private final PolicyService policies;
    private final SignatureService signatures;
    private final AuditService audit;
    private final OutboxService outbox;
    private final IdempotencyService idempotency;
    private final RequestViews views;
    private final ApprovalSigner signer;
    private final SigningJobs signingJobs;
    private final RelocationService relocations;
    private final SeparationOfDuties separation;
    private final ae.mover.hr.TaskRealignment realignment;
    private final ae.mover.workflow.PlaceResolver places;
    private final ae.mover.stationing.PlaceInfo placeInfo;
    private final ae.mover.authz.GrantAdminService grantAdmin;

    public DecisionService(JdbcClient jdbc, Json json, Clock clock, AccessService access, TaskService taskService,
                           RuntimeService runtime, TaskSync taskSync, WorkflowService workflows,
                           WorkflowRuntime workflowRuntime, ReservationService reservations, PolicyService policies,
                           SignatureService signatures, AuditService audit, OutboxService outbox,
                           IdempotencyService idempotency, RequestViews views, ApprovalSigner signer, SigningJobs signingJobs,
                           RelocationService relocations, SeparationOfDuties separation,
                           ae.mover.hr.TaskRealignment realignment, ae.mover.workflow.PlaceResolver places,
                           ae.mover.stationing.PlaceInfo placeInfo, ae.mover.authz.GrantAdminService grantAdmin) {
        this.grantAdmin = grantAdmin;
        this.places = places;
        this.placeInfo = placeInfo;
        this.realignment = realignment;
        this.relocations = relocations;
        this.separation = separation;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.access = access;
        this.taskService = taskService;
        this.runtime = runtime;
        this.taskSync = taskSync;
        this.workflows = workflows;
        this.workflowRuntime = workflowRuntime;
        this.reservations = reservations;
        this.policies = policies;
        this.signatures = signatures;
        this.audit = audit;
        this.outbox = outbox;
        this.idempotency = idempotency;
        this.views = views;
        this.signer = signer;
        this.signingJobs = signingJobs;
    }

    public record TaskItem(String id, String requestId, String requestNumber, String requestType, String stageKey,
                           String stageName, String roleName, String orgName, String createdAt, String dueAt,
                           boolean overdue, boolean finalStage, boolean requiresSignature) {
        @com.fasterxml.jackson.annotation.JsonProperty("final")
        public boolean isFinal() {
            return finalStage;
        }
    }

    public record DocumentLine(String label, String value) {
    }

    public record ApprovalDocumentPreview(int revision, String sha256, String signatureMode, String signatureLabel,
                                          List<DocumentLine> lines) {
    }

    record TaskRow(UUID id, UUID requestId, int revision, String flowableTaskId, String stageKey, String stageName,
                   String roleCode, String roleName, UUID targetOrgId, boolean finalStage, boolean requiresSignature,
                   String status, Instant createdAt, Instant dueAt, UUID directedBy, boolean strictPlace,
                   boolean byScope, boolean independentOfEarlier, List<UUID> pinned) {

        /**
         * A chart's step going to a unit is for the approvers of that station (ADR-041, ADR-058): its own, or when it has none
         * the nearest approver above whose grant covers it, and a holder over everything.
         */
        boolean placeAllows(AccessContext ctx, ae.mover.workflow.PlaceResolver places) {
            return !strictPlace || targetOrgId == null || places.station(roleCode, targetOrgId).allows(ctx.personId());
        }
    }

    private static Set<UUID> plus(Set<UUID> a, Set<UUID> b) {
        Set<UUID> out = new java.util.HashSet<>(a);
        out.addAll(b);
        return out;
    }

    /** A step found by scope is for the nearest grant reaching the requesting unit (ADR-042). */
    private boolean nearest(AccessContext ctx, String role, UUID requestOrg, List<UUID> pinned, Set<UUID> requesters) {
        if (pinned != null) {
            return places.routedHolders(role, pinned).contains(ctx.personId());
        }
        return requestOrg != null && places.scope(role, requestOrg, requesters).people().contains(ctx.personId());
    }

    private static List<UUID> pinned(Object array) {
        try {
            return array == null ? null : java.util.Arrays.stream((Object[]) ((java.sql.Array) array).getArray()).map(x -> (UUID) x).toList();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private TaskRow task(UUID taskId, boolean lock) {
        return jdbc.sql("""
                select t.*, rd.name as role_name from task_assignment t join role_def rd on rd.code = t.role_code
                where t.id = :id""" + (lock ? " for update of t" : ""))
                .param("id", taskId)
                .query((rs, n) -> new TaskRow(Db.uuid(rs, "id"), Db.uuid(rs, "request_id"), rs.getInt("revision"),
                        rs.getString("flowable_task_id"), rs.getString("stage_key"), rs.getString("stage_name"),
                        rs.getString("role_code"), rs.getString("role_name"), Db.uuid(rs, "target_org_id"),
                        rs.getBoolean("final"), rs.getBoolean("requires_signature"), rs.getString("status"),
                        Db.instant(rs, "created_at"), Db.instant(rs, "due_at"), Db.uuid(rs, "directed_by"),
                        rs.getBoolean("strict_place"),
                        rs.getBoolean("by_scope"), rs.getBoolean("independent_of_earlier"), pinned(rs.getObject("scope_orgs"))))
                .optional().orElseThrow(ApiException::notFound);
    }

    /** Open tasks the actor may decide now (role + scope + separation of duties evaluated per task). */
    public List<TaskItem> myTasks(AccessContext ctx) {
        return tasks(ctx, false);
    }

    /** The permission requests waiting for this person (ADR-044): they have their own page, and no place among other requests. */
    public List<TaskItem> accessTasks(AccessContext ctx) {
        return tasks(ctx, true);
    }

    /** A decision on a permission request: same checks as any decision. Its reviewer may have no right to read other requests. */
    public void decideAccess(AccessContext ctx, UUID taskId, DecisionInput in) {
        doDecide(ctx, taskId, in);
    }

    /**
     * «تجاوز المراجعة المحلية» (owner, 17 Dec 2026, as the movement programme): whoever may give the final approval moves a
     * permission request on from a review nobody has done. Recorded on the request's route with who and why, and audited; never by
     * the applicant, nor by someone this very review waits for (skipping one's own step to decide alone is no bypass).
     */
    public void skipAccessReview(AccessContext ctx, UUID requestId, String reason) {
        Map<String, Object> req = jdbc.sql("""
                select r.number, r.status, r.current_revision, r.process_instance_id, r.workflow_version_id, r.owner_org_id
                from request r join access_request a on a.request_id = r.id where r.id = :id for update of r""")
                .param("id", requestId).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        int revision = ((Number) req.get("current_revision")).intValue();
        UUID unit = (UUID) req.get("owner_org_id");
        Set<UUID> requesters = separation.requester(requestId);
        if (requesters.contains(ctx.personId())) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, "لا يمكنك تجاوز مراجعة طلب صلاحية قدّمته بنفسك.");
        }
        if (!places.scope("ACCESS_FINAL_APPROVER", unit).people().contains(ctx.personId())) {
            throw ApiException.notFound();
        }
        TaskRow t = jdbc.sql("select id from task_assignment where request_id = :r and status = 'OPEN' and not final order by created_at limit 1")
                .param("r", requestId).query(UUID.class).optional().map(id -> task(id, true)).orElse(null);
        if (t == null || !"SUBMITTED".equals(req.get("status"))) {
            throw new ApiException(ErrorCode.TASK_ALREADY_COMPLETED, "هذا الطلب لم يعد بانتظار مراجعة الوحدة.");
        }
        if (nearest(ctx, t.roleCode(), t.targetOrgId(), t.pinned(), requesters) && !separation.directed(ctx, t.directedBy())) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, "أنت المراجع المحلي لهذا الطلب: قدّم توصيتك أو ارفضه. من راجع الطلب لا يعتمده نهائياً.");
        }
        String why = "تجاوز " + jdbc.sql("select name from person_ranked where id = :p").param("p", ctx.personId()).query(String.class).single() + " مراجعة الوحدة" + (reason == null || reason.isBlank() ? "" : ": " + reason.trim());
        if (why.length() > 500) {
            throw ApiException.validation("سبب التجاوز أطول من المسموح.");
        }
        Instant now = clock.instant();
        jdbc.sql("""
                insert into request_route_skip(request_id, revision, stage_key, organization_id, organization_name, organization_level,
                                               hierarchy_order, reason_code, reason_text, workflow_version_id, created_at)
                select :r, :v, :s, o.id, o.name, null, 0, 'REVIEW_BYPASSED', :text, :wf, :at from organization o where o.id = :o
                on conflict (request_id, revision, stage_key, organization_id) do nothing""")
                .param("r", requestId).param("v", revision).param("s", t.stageKey()).param("text", why).param("wf", req.get("workflow_version_id"))
                .param("at", Db.ts(now)).param("o", unit).update();
        jdbc.sql("update task_assignment set status = 'CLOSED_BY_POLICY', closed_at = :now where id = :id").param("now", Db.ts(now)).param("id", t.id()).update();
        audit.recordAs(ctx.actor(), "ACCESS_REVIEW_BYPASSED", "REQUEST", requestId.toString(), (String) req.get("number"),
                Map.of("stage", t.stageName(), "revision", revision), why);
        String pid = (String) req.get("process_instance_id");
        taskService.complete(t.flowableTaskId());
        if (runtime.createProcessInstanceQuery().processInstanceId(pid).count() == 0) {
            throw ApiException.validation("مسار هذا الطلب لا ينتهي باعتماد نهائي بعد المراجعة؛ لا يُتجاوز.");
        }
        taskSync.sync(requestId, revision, pid, workflows.definition((UUID) req.get("workflow_version_id")));
    }

    private List<TaskItem> tasks(AccessContext ctx, boolean accessRequests) {
        Set<String> roles = new java.util.HashSet<>();
        ctx.grants().stream().filter(g -> g.has(ae.mover.access.Permission.REVIEW)).forEach(g -> roles.add(g.roleCode()));
        if (roles.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.sql("""
                select t.id, t.request_id, r.number, ty.name as type_name, t.stage_key, t.stage_name, t.role_code,
                       rd.name as role_name, o.name as org_name, t.target_org_id, t.strict_place, t.by_scope, t.independent_of_earlier, t.scope_orgs, t.created_at, t.due_at, t.final, t.requires_signature,
                       t.directed_by
                from task_assignment t join request r on r.id = t.request_id join request_type ty on ty.code = r.type_code
                join role_def rd on rd.code = t.role_code left join organization o on o.id = t.target_org_id
                where t.status = 'OPEN' and r.status = 'SUBMITTED' and t.role_code = any(string_to_array(:roles, ','))
                  and (ty.kind = 'ACCESS') = :access
                order by t.due_at limit 500""")
                .param("roles", String.join(",", roles)).param("access", accessRequests).query().listOfRows();
        List<UUID> requestIds = rows.stream().map(m -> (UUID) m.get("request_id")).distinct().toList();
        Map<UUID, RequestScope> scopes = access.scopes(requestIds);
        Map<UUID, Set<UUID>> requesters = separation.requesters(requestIds);
        SeparationOfDuties.Independence independent = separation.of(ctx);
        Instant now = clock.instant();
        List<TaskItem> out = new ArrayList<>();
        Map<String, ae.mover.access.Stations.Station> stationsSeen = new java.util.HashMap<>();
        for (Map<String, Object> m : rows) {
            UUID requestId = (UUID) m.get("request_id");
            RequestScope scope = scopes.get(requestId);
            boolean fin = (Boolean) m.get("final");
            Set<UUID> excluded = (Boolean) m.get("independent_of_earlier")
                    ? plus(requesters.getOrDefault(requestId, Set.of()), separation.earlierApprovers(requestId, (String) m.get("stage_key")))
                    : requesters.getOrDefault(requestId, Set.of());
            if (independent.taskGrant((String) m.get("role_code"), (UUID) m.get("target_org_id"), scope, fin, excluded).isEmpty()
                    || ((Boolean) m.get("by_scope") && !nearest(ctx, (String) m.get("role_code"), (UUID) m.get("target_org_id"), pinned(m.get("scope_orgs")),
                        requesters.getOrDefault(requestId, Set.of())))
                    || separation.directed(ctx, (UUID) m.get("directed_by"))
                    || ((Boolean) m.get("strict_place") && m.get("target_org_id") != null
                        && !stationsSeen.computeIfAbsent(m.get("role_code") + "|" + m.get("target_org_id"),
                                k -> places.station((String) m.get("role_code"), (UUID) m.get("target_org_id"))).allows(ctx.personId()))) {
                continue;
            }
            Instant due = Db.toInstant(m.get("due_at"));
            out.add(new TaskItem(m.get("id").toString(), m.get("request_id").toString(), (String) m.get("number"),
                    (String) m.get("type_name"), (String) m.get("stage_key"), (String) m.get("stage_name"),
                    (String) m.get("role_name"), (String) m.get("org_name"), Db.toInstant(m.get("created_at")).toString(),
                    due.toString(), due.isBefore(now), fin, (Boolean) m.get("requires_signature")));
        }
        return out;
    }

    // ---- approval document ----------------------------------------------------------------------------

    record Canonical(Map<String, Object> document, String sha256, List<DocumentLine> lines) {
    }

    private Canonical canonical(UUID requestId, int revision) {
        Map<String, Object> rev = jdbc.sql("""
                select rv.data::text as data, rv.content_sha256, r.number, r.type_code, t.name as type_name, o.name as owner_name
                from request_revision rv join request r on r.id = rv.request_id join request_type t on t.code = r.type_code
                join organization o on o.id = r.owner_org_id where rv.request_id = :id and rv.revision = :rev""")
                .param("id", requestId).param("rev", revision).query().singleRow();
        JsonNode data = json.tree((String) rev.get("data"));
        List<String> resourceNames = jdbc.sql("select name from resource where id = any(string_to_array(:ids, ',')::uuid[]) order by code")
                .param("ids", String.join(",", json.convert(data.path("resourceIds"), String[].class))).query(String.class).list();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("requestNumber", rev.get("number"));
        doc.put("requestType", rev.get("type_code"));
        doc.put("revision", revision);
        doc.put("revisionSha256", rev.get("content_sha256"));
        doc.put("ownerOrganization", rev.get("owner_name"));
        doc.put("resources", resourceNames);
        doc.put("period", json.map(data.path("period")));
        doc.put("subject", data.path("subject").asText());
        StringBuilder boundaryLine = new StringBuilder();
        if (data.path("boundaries").isArray()) {
            List<Map<String, Object>> versions = new ArrayList<>();
            for (JsonNode b : data.path("boundaries")) {
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("siteCode", b.path("siteCode").asText());
                v.put("version", b.path("version").isNumber() ? b.path("version").asInt() : null);
                v.put("type", b.path("type").asText());
                versions.add(v);
                if (!boundaryLine.isEmpty()) {
                    boundaryLine.append("، ");
                }
                boolean registered = "Polygon".equals(b.path("type").asText()) || "MultiPolygon".equals(b.path("type").asText());
                boundaryLine.append(b.path("siteName").asText()).append(registered
                        ? " — الإصدار " + b.path("version").asInt() : " — حدود غير مسجلة");
            }
            doc.put("boundaryVersions", versions);
        }
        String sha = Hashing.sha256(json.canonical(doc));
        List<DocumentLine> lines = List.of(
                new DocumentLine("رقم الطلب", (String) rev.get("number")),
                new DocumentLine("نوع الطلب", (String) rev.get("type_name")),
                new DocumentLine("المراجعة", String.valueOf(revision)),
                new DocumentLine("الجهة", (String) rev.get("owner_name")),
                new DocumentLine("المرافق", String.join("، ", resourceNames)),
                new DocumentLine("بداية الفترة", day(data.path("period").path("start"), "")),
                new DocumentLine("نهاية الفترة", day(data.path("period").path("end"), "مفتوحة")),
                new DocumentLine("نسخ الحدود", boundaryLine.isEmpty() ? "غير مسجلة في هذه المراجعة" : boundaryLine.toString()),
                new DocumentLine("بصمة المراجعة SHA-256", (String) rev.get("content_sha256")));
        return new Canonical(doc, sha, lines);
    }

    /** What the approver reads is local time; the hashed document keeps the exact instant. */
    static String day(JsonNode value, String none) {
        if (!value.isTextual()) {
            return none;
        }
        try {
            return Times.display(Instant.parse(value.asText()));
        } catch (DateTimeException e) {
            return value.asText();
        }
    }

    public ApprovalDocumentPreview approvalDocument(AccessContext ctx, UUID taskId) {
        TaskRow t = task(taskId, false);
        RequestScope scope = access.requestScope(t.requestId());
        Set<UUID> requesters = separation.requester(t.requestId());
        SeparationOfDuties.Independence independent = separation.of(ctx);
        if (independent.isRequester(requesters)) {
            throw SeparationOfDuties.refusal();
        }
        Set<UUID> excluded = t.independentOfEarlier() ? plus(requesters, separation.earlierApprovers(t.requestId(), t.stageKey())) : requesters;
        if (independent.taskGrant(t.roleCode(), t.targetOrgId(), scope, t.finalStage(), excluded).isEmpty()
                || separation.directed(ctx, t.directedBy()) || !t.placeAllows(ctx, places)
                || (t.byScope() && !nearest(ctx, t.roleCode(), t.targetOrgId(), t.pinned(), requesters))) {
            throw ApiException.notFound();
        }
        Canonical c = canonical(t.requestId(), t.revision());
        String mode = policies.settings().signatureMode();
        return new ApprovalDocumentPreview(t.revision(), c.sha256(), mode, RequestViews.signatureLabel(mode), c.lines());
    }

    // ---- certificate signing (PKI mode, ADR-020) ----------------------------------------------------

    /**
     * Freezes the approval document of the task's current revision in a signing job, has the approver's certificate and
     * the organisation's seal sign it, and validates both — outside any database transaction. Nothing is decided here:
     * the decision publishes the signature later, after checking permission, revision and availability again.
     * Repeating the call for the same frozen document returns the job already signed.
     */
    public SigningJobs.JobView signForTask(AccessContext ctx, UUID taskId, Integer expectedRevision) {
        String mode = policies.settings().signatureMode();
        if (!"PKI".equals(mode)) {
            throw ApiException.validation("التوقيع بالشهادة غير مفعل؛ وضع التوثيق الحالي: " + RequestViews.signatureLabel(mode) + ".");
        }
        TaskRow t = task(taskId, false);
        Map<String, Object> req = jdbc.sql("select status, current_revision from request where id = :id")
                .param("id", t.requestId()).query().singleRow();
        RequestScope scope = access.requestScope(t.requestId());
        if (ctx.viewLevel(scope) == ViewLevel.NONE && ctx.taskGrant(t.roleCode(), t.targetOrgId(), scope, t.finalStage()).isEmpty()) {
            throw ApiException.notFound();
        }
        if (!"OPEN".equals(t.status()) || !"SUBMITTED".equals(req.get("status"))) {
            throw new ApiException(ErrorCode.TASK_ALREADY_COMPLETED, "هذه المهمة لم تعد مفتوحة؛ ربما أُنجزت أو أُغلقت وفق سياسة المرحلة.");
        }
        if (!t.finalStage() || !t.requiresSignature() || !policies.settings().signatureRequired()) {
            throw ApiException.validation("هذه المرحلة لا تتطلب توقيعاً بالشهادة.");
        }
        Grant grant = separation.of(ctx).require(t.roleCode(), t.targetOrgId(), scope, t.finalStage(), separation.requester(t.requestId()));
        if (!t.placeAllows(ctx, places)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "هذه الخطوة لمن يحمل الدور في الجهة المحددة لها.");
        }
        if (t.byScope() && !nearest(ctx, t.roleCode(), t.targetOrgId(), t.pinned(), separation.requester(t.requestId()))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "هذه الخطوة لأقرب معتمد يشمل نطاقه وحدة مقدم الطلب.");
        }
        if (t.independentOfEarlier() && separation.of(ctx).taskGrant(t.roleCode(), t.targetOrgId(), scope, t.finalStage(),
                separation.earlierApprovers(t.requestId(), t.stageKey())).isEmpty()) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, SeparationOfDuties.EARLIER_REFUSAL);
        }
        if (separation.directed(ctx, t.directedBy())) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, SeparationOfDuties.DIRECTOR_REFUSAL);
        }
        ctx.confirmTask(t.roleCode(), t.targetOrgId(), scope, Permission.REVIEW, Permission.APPROVE);
        int current = ((Number) req.get("current_revision")).intValue();
        if (expectedRevision == null || expectedRevision != current || t.revision() != current) {
            throw ApiException.staleRevision();
        }
        if (!signer.provider().available()) {
            throw new ApiException(ErrorCode.SIGNATURE_PROVIDER_UNAVAILABLE,
                    "مزود التوقيع بالشهادة غير متاح: " + signer.provider().problem() + " لم يُوقع شيء ولم يُسجل اعتماد.",
                    Map.of("provider", signer.provider().name()));
        }
        Canonical doc = canonical(t.requestId(), current);
        java.util.Optional<SigningJobs.Job> existing = signingJobs.live(taskId, ctx.personId(), current, doc.sha256());
        if (existing.isPresent() && !"PENDING".equals(existing.get().status())) {
            return signingJobs.view(existing.get().id());
        }
        String employeeNo = jdbc.sql("select employee_no from person where id = :id").param("id", ctx.personId()).query(String.class).single();
        String orgCode = jdbc.sql("select code from organization where id = :id").param("id", grant.orgId()).query(String.class).single();
        UUID jobId = existing.map(SigningJobs.Job::id).orElseGet(() -> signingJobs.create(t.requestId(), current, taskId,
                ctx.personId(), grant.orgId(), doc.sha256(), doc.document(), signer.provider().name()));
        Instant now = clock.instant();
        ApprovalSigner.Outcome outcome = signer.sign(json.canonical(doc.document()).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                employeeNo, orgCode, now);
        signingJobs.record(jobId, outcome, ctx.personId());
        audit.recordAs(ctx.actor(), outcome.ok() ? "APPROVAL_DOCUMENT_SIGNED" : "APPROVAL_SIGNING_REFUSED", "REQUEST",
                t.requestId().toString(), null, outcome.ok()
                        ? Map.of("signingJobId", jobId.toString(), "sha256", doc.sha256(), "revision", current)
                        : Map.of("signingJobId", jobId.toString(), "failure", outcome.failureCode()), null);
        if (!outcome.ok()) {
            ErrorCode code = "PROVIDER_UNAVAILABLE".equals(outcome.failureCode()) || "SIGNING_FAILED".equals(outcome.failureCode())
                    ? ErrorCode.SIGNATURE_PROVIDER_UNAVAILABLE : ErrorCode.SIGNATURE_CERTIFICATE_REJECTED;
            throw new ApiException(code, outcome.failureMessage() + " لم يُسجل اعتماد.",
                    Map.of("signingJobId", jobId.toString(), "failure", outcome.failureCode()));
        }
        return signingJobs.view(jobId);
    }

    /** The certificate signature of this task's document, checked inside the decision transaction before publication. */
    private SigningJobs.Job signedJob(AccessContext ctx, TaskRow t, int revision, Canonical doc, String jobId) {
        if (!signer.provider().available()) {
            throw new ApiException(ErrorCode.SIGNATURE_PROVIDER_UNAVAILABLE,
                    "مزود التوقيع بالشهادة غير متاح: " + signer.provider().problem() + " لم يُسجل الاعتماد.",
                    Map.of("provider", signer.provider().name()));
        }
        if (jobId == null || jobId.isBlank()) {
            throw new ApiException(ErrorCode.SIGNATURE_REQUIRED, "وقّع مستند الاعتماد بشهادتك أولاً، ثم أكد الاعتماد.");
        }
        SigningJobs.Job job;
        try {
            job = signingJobs.lock(UUID.fromString(jobId));
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("معرف التوقيع غير صحيح.");
        }
        if (!job.signerPersonId().equals(ctx.personId()) || !job.taskId().equals(t.id())) {
            throw ApiException.forbidden("هذا التوقيع لا يخص هذه المهمة أو هذا المعتمد.");
        }
        if (job.revision() != revision || !job.documentSha256().equals(doc.sha256())) {
            throw new ApiException(ErrorCode.STALE_REVISION,
                    "تغير مستند الاعتماد بعد التوقيع؛ لا يُنشر التوقيع على نسخة أخرى. وقّع النسخة الحالية من جديد.");
        }
        if (!"SIGNED".equals(job.status())) {
            throw new ApiException(ErrorCode.SIGNATURE_REQUIRED, "التوقيع غير صالح للنشر (" + job.status() + ").");
        }
        return job;
    }

    // ---- decide -----------------------------------------------------------------------------------

    @Transactional
    public RequestViews.RequestDetail decide(AccessContext ctx, UUID taskId, DecisionInput in, String idemKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("decision", in.decision());
        body.put("note", in.note());
        body.put("reasonCode", in.reasonCode());
        body.put("expectedRevision", in.expectedRevision());
        body.put("signed", in.signature() != null && Boolean.TRUE.equals(in.signature().confirm()));
        UUID[] requestId = new UUID[1];
        return idempotency.run(ctx.actor(), idemKey, "decision:" + taskId, body, () -> {
            requestId[0] = doDecide(ctx, taskId, in);
            return views.detail(ctx, requestId[0]);
        }, () -> views.detail(ctx, task(taskId, false).requestId()));
    }

    private UUID doDecide(AccessContext ctx, UUID taskId, DecisionInput in) {
        String decision = in.decision() == null ? "" : in.decision();
        if (!Set.of("APPROVE", "REFER", "RETURN", "REJECT").contains(decision)) {
            throw ApiException.validation("القرار يجب أن يكون APPROVE أو REFER أو RETURN أو REJECT.");
        }
        TaskRow peek = task(taskId, false);
        // Lock the request first, then the task: all decisions on one request are serialised.
        Map<String, Object> req = jdbc.sql("""
                select id, number, status, current_revision, process_instance_id, workflow_version_id, type_code, owner_org_id,
                       target_reservation_id, created_by
                from request where id = :id for update""").param("id", peek.requestId()).query().singleRow();
        TaskRow t = task(taskId, true);
        RequestScope scope = access.requestScope(t.requestId());
        if (ctx.viewLevel(scope) == ViewLevel.NONE && ctx.taskGrant(t.roleCode(), t.targetOrgId(), scope, t.finalStage()).isEmpty()) {
            throw ApiException.notFound();
        }
        if (!"OPEN".equals(t.status()) || !"SUBMITTED".equals(req.get("status"))) {
            throw new ApiException(ErrorCode.TASK_ALREADY_COMPLETED, "هذه المهمة لم تعد مفتوحة؛ ربما أُنجزت أو أُغلقت وفق سياسة المرحلة.");
        }
        // Separation of duties (ADR-027): the requester — any record of the same human — never decides, nor does a grant
        // delegated by them; checked before the assignment, so a task assigned to the requester still refuses them.
        Grant grant = separation.of(ctx).require(t.roleCode(), t.targetOrgId(), scope, t.finalStage(), separation.requester(t.requestId()));
        if (!t.placeAllows(ctx, places)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "هذه الخطوة لمن يحمل الدور في الجهة المحددة لها.");
        }
        if (t.byScope() && !nearest(ctx, t.roleCode(), t.targetOrgId(), t.pinned(), separation.requester(t.requestId()))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "هذه الخطوة لأقرب معتمد يشمل نطاقه وحدة مقدم الطلب.");
        }
        if (t.independentOfEarlier() && separation.of(ctx).taskGrant(t.roleCode(), t.targetOrgId(), scope, t.finalStage(),
                separation.earlierApprovers(t.requestId(), t.stageKey())).isEmpty()) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, SeparationOfDuties.EARLIER_REFUSAL);
        }
        if (separation.directed(ctx, t.directedBy())) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, SeparationOfDuties.DIRECTOR_REFUSAL);
        }
        ctx.confirmTask(t.roleCode(), t.targetOrgId(), scope,
                t.finalStage() ? new Permission[] {Permission.REVIEW, Permission.APPROVE} : new Permission[] {Permission.REVIEW});
        // REFER sends the request onward for study; only a non-final stage can refer, only the final stage approves it
        if ("REFER".equals(decision) && t.finalStage()) {
            throw ApiException.validation("هذه مرحلة القرار النهائي: اعتمد أو ارفض أو اطلب التصحيح؛ الإحالة للدراسة في المراحل السابقة لها.");
        }
        boolean forward = "APPROVE".equals(decision) || "REFER".equals(decision);
        int currentRevision = ((Number) req.get("current_revision")).intValue();
        if (in.expectedRevision() == null || in.expectedRevision() != currentRevision || t.revision() != currentRevision) {
            throw ApiException.staleRevision();
        }
        String note = in.note() == null ? null : in.note().trim();
        if (!forward && (note == null || note.length() < 5)) {
            throw ApiException.validation("اكتب سبب " + ("RETURN".equals(decision) ? "الإرجاع" : "الرفض") + " بخمسة أحرف على الأقل.");
        }
        if (note != null && note.length() > 2000) {
            throw ApiException.validation("الملاحظة أطول من المسموح.");
        }
        String reasonCode = in.reasonCode();
        if ("RETURN".equals(decision)) {
            reasonCode = reasonCode == null ? "OTHER" : reasonCode;
            if (!REASON_CODES.contains(reasonCode)) {
                throw ApiException.validation("رمز سبب الإرجاع غير معروف.");
            }
        } else {
            reasonCode = null;
        }
        UUID requestIdValue = t.requestId();
        String number = (String) req.get("number");
        String pid = (String) req.get("process_instance_id");
        Instant now = clock.instant();
        Capacity capacity = new Capacity(grant.roleName(), grant.orgName(), grant.delegationId());
        UUID decisionId = UUID.randomUUID();

        // Signature is produced before anything is written, so a provider failure leaves no trace of approval.
        Canonical doc = null;
        SignatureService.Signed signed = null;
        SigningJobs.Job signingJob = null;
        String mode = policies.settings().signatureMode();
        // a permission request is decided without a signature, as in the movement programme (ADR-044)
        boolean accessRequest = jdbc.sql("select count(*) from access_request where request_id = :r").param("r", t.requestId()).query(Long.class).single() > 0;
        if (!accessRequest && "APPROVE".equals(decision) && t.finalStage() && t.requiresSignature() && policies.settings().signatureRequired()) {
            doc = canonical(requestIdValue, currentRevision);
            if ("PKI".equals(mode)) {
                if (in.signature() == null || !Boolean.TRUE.equals(in.signature().confirm())) {
                    throw new ApiException(ErrorCode.SIGNATURE_REQUIRED, "أكد الاعتماد لإتمام التوثيق.");
                }
                signingJob = signedJob(ctx, t, currentRevision, doc, in.signingJobId());
                signed = new SignatureService.Signed("PKI", "signing-job:" + signingJob.id());
            } else {
                signed = signatures.sign(mode, ctx.personId(), ctx.actor().sessionId(), grant.roleName(), doc.sha256(), now, in.signature());
            }
        }

        jdbc.sql("""
                insert into decision(id, request_id, revision, task_id, stage_key, stage_name, actor_person_id, actor_name,
                    actor_role_code, actor_role_name, actor_org_id, actor_org_name, via_delegation_id, decision, reason_code,
                    note, decided_at, by_requester)
                values (:id, :req, :rev, :task, :sk, :sn, :pid, :pname, :rc, :rn, :oid, :oname, :del, :dec, :rcode, :note, :now, :self)""")
                .param("id", decisionId).param("req", requestIdValue).param("rev", currentRevision).param("task", t.id())
                .param("sk", t.stageKey()).param("sn", t.stageName()).param("pid", ctx.personId())
                .param("pname", ctx.actor().displayName()).param("rc", grant.roleCode()).param("rn", grant.roleName())
                .param("oid", grant.orgId()).param("oname", grant.orgName()).param("del", grant.delegationId())
                .param("dec", decision).param("rcode", reasonCode).param("note", note).param("now", Db.ts(now))
                .param("self", false).update(); // kept for decisions recorded before ADR-027

        WorkflowDefinition flow = workflows.definition((UUID) req.get("workflow_version_id"));
        boolean routedRejection = "REJECT".equals(decision) && flow.graph() != null && flow.graph().rejectEdge(t.stageKey());
        if (!forward && !routedRejection) {
            String status = "RETURN".equals(decision) ? "RETURNED" : "REJECTED";
            jdbc.sql("update task_assignment set status = :s, closed_at = :now where id = :id")
                    .param("s", status).param("now", Db.ts(now)).param("id", t.id()).update();
            jdbc.sql("update task_assignment set status = 'CANCELLED', closed_at = :now where request_id = :r and status = 'OPEN'")
                    .param("now", Db.ts(now)).param("r", requestIdValue).update();
            runtime.deleteProcessInstance(pid, status);
            jdbc.sql("""
                    update request set status = :s, last_note = :note, decided_at = :now, updated_at = :now, version = version + 1,
                           process_instance_id = null where id = :id""")
                    .param("s", status).param("note", note).param("now", Db.ts(now)).param("id", requestIdValue).update();
            audit.record(ctx.actor(), capacity, "RETURN".equals(decision) ? "REQUEST_RETURNED" : "REQUEST_REJECTED",
                    "REQUEST", requestIdValue.toString(), number,
                    reasonCode == null ? Map.of("stage", t.stageName())
                            : Map.of("stage", t.stageName(), "reasonCode", reasonCode),
                    note, currentRevision);
            outbox.enqueue("REQUEST", requestIdValue.toString(), "REQUEST_" + status,
                    Map.of("requestId", requestIdValue.toString(), "revision", currentRevision));
            return requestIdValue;
        }

        if (routedRejection) {
            // the chart has a line for this rejection: the step closes and the flow continues along it
            jdbc.sql("update task_assignment set status = 'REJECTED', closed_at = :now where id = :id")
                    .param("now", Db.ts(now)).param("id", t.id()).update();
            runtime.setVariable(pid, "outcome_" + t.stageKey(), "REJECTED");
        } else {
            jdbc.sql("update task_assignment set status = 'APPROVED', closed_at = :now where id = :id")
                    .param("now", Db.ts(now)).param("id", t.id()).update();
        }
        if (note != null && !note.isEmpty()) {
            jdbc.sql("update request set last_note = :note where id = :id").param("note", note).param("id", requestIdValue).update();
        }
        audit.record(ctx.actor(), capacity, routedRejection ? "TASK_REJECTED_ROUTED" : "REFER".equals(decision) ? "TASK_REFERRED" : "TASK_APPROVED", "REQUEST",
                requestIdValue.toString(), number,
                Map.of("stage", t.stageName()), note, currentRevision);
        taskService.complete(t.flowableTaskId());
        WorkflowDefinition def = workflows.definition((UUID) req.get("workflow_version_id"));
        boolean ended = runtime.createProcessInstanceQuery().processInstanceId(pid).count() == 0;
        if (!ended) {
            taskSync.sync(requestIdValue, currentRevision, pid, def);
            return requestIdValue;
        }
        var flowRejected = workflowRuntime.rejectedEnd(requestIdValue, currentRevision);
        if (flowRejected.isPresent()) {
            // the flow reached a rejected end: the request closes as rejected, nothing is approved or signed
            jdbc.sql("update task_assignment set status = 'CANCELLED', closed_at = :now where request_id = :r and status = 'OPEN'")
                    .param("now", Db.ts(now)).param("r", requestIdValue).update();
            jdbc.sql("""
                    update request set status = 'REJECTED', last_note = :note, decided_at = :now, updated_at = :now, version = version + 1,
                           process_instance_id = null where id = :id""")
                    .param("note", note == null || note.isBlank() ? flowRejected.get() : note).param("now", Db.ts(now)).param("id", requestIdValue).update();
            audit.record(ctx.actor(), capacity, "REQUEST_REJECTED", "REQUEST", requestIdValue.toString(), number,
                    Map.of("stage", t.stageName(), "end", flowRejected.get()), note, currentRevision);
            outbox.enqueue("REQUEST", requestIdValue.toString(), "REQUEST_REJECTED",
                    Map.of("requestId", requestIdValue.toString(), "revision", currentRevision));
            return requestIdValue;
        }
        if (doc == null) {
            // Final stage did not require a signature (policy): still bind the decision to the revision hash.
            doc = canonical(requestIdValue, currentRevision);
            signed = new SignatureService.Signed(mode, "NO_SIGNATURE_REQUIRED_BY_POLICY");
        }
        jdbc.sql("""
                insert into approval_document(id, request_id, revision, decision_id, canonical, sha256, signature_mode,
                    signer_person_id, signer_name, signer_role, signed_at, evidence, signing_job_id)
                values (:id, :req, :rev, :dec, cast(:doc as jsonb), :sha, :mode, :pid, :pname, :role, :now, :ev, :job)""")
                .param("id", UUID.randomUUID()).param("req", requestIdValue).param("rev", currentRevision)
                .param("dec", decisionId).param("doc", json.write(doc.document())).param("sha", doc.sha256())
                .param("mode", signed.mode()).param("pid", ctx.personId()).param("pname", ctx.actor().displayName())
                .param("role", grant.roleName()).param("now", Db.ts(now)).param("ev", signed.evidence())
                .param("job", signingJob == null ? null : signingJob.id()).update();
        if (signingJob != null) {
            // published only if the rest of this transaction (reservations included) commits
            signingJobs.published(signingJob.id(), decisionId, now);
        }
        audit.record(ctx.actor(), capacity, "APPROVAL_SIGNED", "REQUEST", requestIdValue.toString(), number,
                Map.of("sha256", doc.sha256(), "signatureMode", signed.mode(),
                        "label", RequestViews.signatureLabel(signed.mode())), null, currentRevision);
        finalizeApproval(ctx, requestIdValue, number, currentRevision, req, def, capacity, now);
        return requestIdValue;
    }

    /** Applies the approved revision to reservations. Any conflict aborts the whole transaction. */
    private void finalizeApproval(AccessContext ctx, UUID requestId, String number, int revision, Map<String, Object> req,
                                  WorkflowDefinition def, Capacity capacity, Instant now) {
        String kind = jdbc.sql("select kind from request_type where code = :c").param("c", req.get("type_code"))
                .query(String.class).single();
        WorkflowRuntime.RevisionContext rc = workflowRuntime.load(requestId, revision);
        Map<String, Object> rev = jdbc.sql("select period_start, period_end from request_revision where request_id = :r and revision = :v")
                .param("r", requestId).param("v", revision).query().singleRow();
        Instant start = Db.toInstant(rev.get("period_start"));
        Instant end = Db.toInstant(rev.get("period_end"));
        UUID owner = (UUID) req.get("owner_org_id");
        UUID targetId = (UUID) req.get("target_reservation_id");
        List<String> effects = new ArrayList<>();
        switch (kind) {
            case "NEW_RESERVATION" -> {
                reservations.lockTrees(rc.resourceIds()); // all trees at once, in one order (no deadlock between approvals)
                for (UUID resourceId : rc.resourceIds()) {
                    UUID rid = reservations.create(resourceId, owner, requestId, revision, "APPROVAL", start, end,
                            number, ctx.personId());
                    effects.add(rid.toString());
                }
            }
            case "ACCESS" -> effects.addAll(grantAdmin.applyAccessRequest(ctx, requestId));
            case "RELOCATION" -> {
                // administrative decision only: nothing is booked and the site register is not changed; the
                // requester records the move and the request is closed with a completion statement. The distance
                // rule and occupancy are checked once more at the decision (ADR-025): a site booked since submission
                // refuses the approval instead of approving an occupied place.
                ae.mover.facilities.PlacementService.Check c = relocations.recheck(ctx, requestId, start);
                if (c != null && !c.ok()) {
                    throw ApiException.validation("لا يمكن اعتماد الطلب الآن: " + c.refusal());
                }
            }
            case "EXTENSION" -> {
                ReservationService.Reservation r = reservations.lock(targetId);
                reservations.changePeriod(r, r.start(), end, requestId, "EXTENSION", ctx.personId());
                effects.add(r.id().toString());
            }
            case "MODIFICATION" -> {
                ReservationService.Reservation r = reservations.lock(targetId);
                reservations.changePeriod(r, start, end, requestId, "MODIFICATION", ctx.personId());
                effects.add(r.id().toString());
            }
            case "CANCELLATION" -> {
                ReservationService.Reservation r = reservations.lock(targetId);
                reservations.end(r, start, "CANCELLED", requestId, "CANCELLATION", ctx.personId());
                effects.add(r.id().toString());
            }
            case "EVACUATION" -> {
                // The reservation is released only when the handover evidence task is completed.
                ReservationService.Reservation r = reservations.lock(targetId);
                if (!"ACTIVE".equals(r.status())) {
                    throw ApiException.validation("الحجز المرتبط لم يعد نشطاً.");
                }
            }
            default -> throw new IllegalStateException(kind);
        }
        List<WorkflowDefinition.ExecTemplate> templates = new ArrayList<>(def.execution());
        if ("EVACUATION".equals(kind) && templates.stream().noneMatch(WorkflowDefinition.ExecTemplate::evidenceRequired)) {
            templates.add(new WorkflowDefinition.ExecTemplate("handover", "تسليم المرفق وإثبات الإخلاء",
                    "FACILITIES_REVIEWER", "RESOURCE_ORG", 1, true, "HANDOVER"));
        }
        List<UUID> steps = new ArrayList<>();
        for (WorkflowDefinition.ExecTemplate e : templates) {
            List<UUID> targets = switch (e.orgFrom()) {
                case "REQUEST_ORG" -> List.of(owner);
                case "RESOURCE_ORG" -> workflowRuntime.resourceOrgs(rc.resourceIds());
                default -> java.util.Collections.singletonList((UUID) null);
            };
            if (targets.isEmpty()) {
                targets = java.util.Collections.singletonList(null);
            }
            for (UUID org : targets) {
                UUID stepId = UUID.randomUUID();
                steps.add(stepId);
                jdbc.sql("""
                        insert into execution_task(id, request_id, key, name, role_code, target_org_id, due_at, evidence_required,
                                                   status, created_at, purpose)
                        values (:id, :req, :k, :n, :role, :org, :due, :ev, 'OPEN', :now, :purpose)""")
                        .param("purpose", e.purpose())
                        .param("id", stepId).param("req", requestId).param("k", e.key()).param("n", e.name())
                        .param("role", e.role()).param("org", org).param("due", Db.ts(now.plus(Duration.ofDays(e.dueDays()))))
                        .param("ev", e.evidenceRequired()).param("now", Db.ts(now)).update();
            }
        }
        jdbc.sql("update request set status = 'APPROVED', decided_at = :now, updated_at = :now, version = version + 1 where id = :id")
                .param("now", Db.ts(now)).param("id", requestId).update();
        // no handover or receipt is left to the requester or silently without a party (ADR-028)
        realignment.separateExecution(requestId, steps, now);
        audit.record(ctx.actor(), capacity, "REQUEST_APPROVED", "REQUEST", requestId.toString(), number,
                Map.of("kind", kind, "reservations", effects, "period", Times.iso(start) + " → " + (end == null ? "مفتوحة" : Times.iso(end))),
                null, revision);
        // for information, once finally approved: the units at the place and the main units, as parties of the request (ADR-042)
        List<String> informed = "ACCESS".equals(kind) ? List.of() : placeInfo.route(requestId);
        if (!informed.isEmpty()) {
            audit.record(ctx.actor(), capacity, "REQUEST_INFO_ROUTED", "REQUEST", requestId.toString(), number, Map.of("organizations", informed), null, revision);
        }
        outbox.enqueue("REQUEST", requestId.toString(), "REQUEST_APPROVED",
                Map.of("requestId", requestId.toString(), "revision", revision));
    }
}
