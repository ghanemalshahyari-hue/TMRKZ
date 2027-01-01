package ae.mover.requests;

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
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.access.Permission;
import ae.mover.access.RequestScope;
import ae.mover.access.SeparationOfDuties;
import ae.mover.access.ViewLevel;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.signing.ApprovalSigner;
import ae.mover.signing.SigningJobs;
import ae.mover.common.Db;
import ae.mover.common.Json;
import ae.mover.common.PageResult;
import ae.mover.common.Ref;
import ae.mover.facilities.BoundaryService;
import ae.mover.forms.FormService;
import ae.mover.workflow.WorkflowDefinition;
import ae.mover.workflow.WorkflowService;

/**
 * Read models for requests. SUMMARY viewers receive records in which occupant organisation, participants, values,
 * attachments, people and history are absent from the JSON altogether (not merely hidden by the UI).
 */
@Service
public class RequestViews {

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final AccessService access;
    private final WorkflowService workflows;
    private final FormService forms;

    private final BoundaryService boundaries;
    private final ApprovalSigner signer;
    private final SigningJobs signingJobs;
    private final SeparationOfDuties separation;
    /** Who a person is and where they serve, from the one source in force (ADR-152): the same words on every screen. */
    @org.springframework.beans.factory.annotation.Autowired
    private ae.mover.security.EmploymentContextResolver employment;

    public RequestViews(JdbcClient jdbc, Json json, Clock clock, AccessService access, WorkflowService workflows,
                        FormService forms, BoundaryService boundaries, ApprovalSigner signer, SigningJobs signingJobs,
                        SeparationOfDuties separation) {
        this.separation = separation;
        this.boundaries = boundaries;
        this.signer = signer;
        this.signingJobs = signingJobs;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.access = access;
        this.workflows = workflows;
        this.forms = forms;
    }

    public record TypeRef(String code, String name, String kind) {
    }

    public record ResourceRef(String id, String name, String siteId) {
    }

    public record Period(String start, String end) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RequestListItem(String id, String number, TypeRef type, String status, String subject, Ref ownerOrg,
                                  List<ResourceRef> resources, Period period, int revision, String view, String updatedAt,
                                  boolean createdByMe) {
    }

    public record TaskView(String id, String roleName, String orgName, String state, String decidedBy, String decidedAt) {
    }

    /**
     * skipped: the hierarchy units this step passed for having no hierarchy approver (ADR-062), as recorded for this revision —
     * a «hierarchy unit skipped», never the same as the whole step skipped (state SKIPPED).
     */
    public record StageView(String key, String name, String mode, int slaDays, String state, List<TaskView> tasks,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SkippedUnit> skipped) {
    }

    /** One hierarchy unit skipped in a climbing step, as recorded when the route was resolved (name and level then). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SkippedUnit(String organizationId, String organizationName, Integer level, int order, String reasonCode, String reason) {
    }

    public record HistoryItem(String event, String actor, String at, String note) {
    }

    /** boundaryVersions: the site boundary versions fixed by the signed document (absent for earlier documents). */
    /** signatures: the certificate signature and seal as validated when produced (PKI mode, full view only). */
    public record ApprovalDocumentView(int revision, String sha256, String signatureMode, String signatureLabel,
                                       String signerName, String signerRole, String signedAt,
                                       @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode boundaryVersions,
                                       @JsonInclude(JsonInclude.Include.NON_NULL) List<SigningJobs.Signature> signatures) {
    }

    public record ReservationRef(String id, String resourceName, Period period, String status) {
    }

    public record TargetReservation(String id, String resourceName, Period period, String status) {
    }

    public record ExecutionTaskView(String id, String key, String name, String roleName, String orgName, String dueAt,
                                    String status, boolean evidenceRequired, String completedBy, String completedAt,
                                    String note, boolean overdue, boolean canComplete) {
    }

    public record AttachmentView(String id, String fieldId, String fileName, String contentType, long size, String sha256,
                                 int version, String scanStatus, String scanDetail, String uploadedAt) {
    }

    public record MyTask(String taskId, String stageKey, String stageName, String roleName, boolean finalStage,
                         boolean requiresSignature) {
        @com.fasterxml.jackson.annotation.JsonProperty("final")
        public boolean isFinal() {
            return finalStage;
        }
    }

    public record Actions(boolean canEditDraft, boolean canSubmit, boolean canClose, List<MyTask> myTasks) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RequestDetail(
            String id, String number, TypeRef type, String status, String subject, Ref ownerOrg,
            List<ResourceRef> resources, Period period, int revision, String view, String updatedAt, boolean createdByMe,
            int version, String unit, String origin, List<Ref> participantOrgs, List<Ref> infoOrgs,
            Map<String, Object> values, List<AttachmentView> attachments,
            @JsonInclude(JsonInclude.Include.ALWAYS) TargetReservation targetReservation,
            Map<String, Object> formVersion, @JsonInclude(JsonInclude.Include.ALWAYS) Map<String, Object> workflowVersion,
            Ref createdBy, String createdAt, @JsonInclude(JsonInclude.Include.ALWAYS) String submittedAt,
            @JsonInclude(JsonInclude.Include.ALWAYS) String lastNote,
            List<StageView> stages, List<HistoryItem> history,
            @JsonInclude(JsonInclude.Include.ALWAYS) ApprovalDocumentView approvalDocument,
            List<ReservationRef> reservations, List<ExecutionTaskView> executionTasks, Actions actions, List<FyiView> fyi) {
    }

    /** Who was told for information, why, and when they first read it (ADR-042). */
    public record FyiView(String person, String unit, String reason, String toldAt, String firstReadAt) {
    }

    // ---- list ---------------------------------------------------------------------------------------

    /** What narrows the requests list and its status counts. {@code from} and {@code to} are instants; a period overlapping them matches. */
    public record ListFilter(String q, boolean excludeDrafts, boolean mine, String type, String from, String to) {
    }

    private static final Map<String, String> SORTS = Map.of("updated", "r.updated_at", "number", "r.number", "period", "r.period_start");

    /** The person's scope and the filters, shared by the list and its counts. */
    private StringBuilder listWhere(AccessContext ctx, ListFilter f, Map<String, Object> params) {
        // permission requests have their own pages (ADR-044)
        StringBuilder where = new StringBuilder(access.requestPredicate(ctx, params)).append(" and t.kind <> 'ACCESS'");
        if (f.excludeDrafts()) {
            where.append(" and r.status <> 'DRAFT'");
        }
        if (f.mine()) {
            where.append(" and r.created_by = :me");
            params.put("me", ctx.personId());
        }
        if (f.type() != null && !f.type().isBlank()) {
            where.append(" and r.type_code = :type");
            params.put("type", f.type());
        }
        if (f.from() != null && !f.from().isBlank()) {
            where.append(" and (r.period_end is null or r.period_end >= :from)");
            params.put("from", instantParam(f.from()));
        }
        if (f.to() != null && !f.to().isBlank()) {
            where.append(" and r.period_start <= :to");
            params.put("to", instantParam(f.to()));
        }
        if (f.q() != null && !f.q().isBlank()) {
            where.append(" and (r.number ilike :q or coalesce(r.draft->>'subject', '') ilike :q or t.name ilike :q)");
            params.put("q", "%" + f.q().trim().replace("%", "") + "%");
        }
        return where;
    }

    private static java.sql.Timestamp instantParam(String v) {
        try {
            return java.sql.Timestamp.from(java.time.Instant.parse(v));
        } catch (java.time.format.DateTimeParseException e) {
            throw ae.mover.common.ApiException.validation("تاريخ غير صالح في فلتر الطلبات");
        }
    }

    public Map<String, Long> counts(AccessContext ctx, ListFilter f) {
        Map<String, Object> params = new HashMap<>();
        StringBuilder where = listWhere(ctx, f, params);
        Map<String, Long> out = new java.util.LinkedHashMap<>();
        jdbc.sql("select r.status, count(*) as n from request r join request_type t on t.code = r.type_code where " + where + " group by r.status")
                .params(params).query().listOfRows().forEach(m -> out.put((String) m.get("status"), ((Number) m.get("n")).longValue()));
        return out;
    }

    public PageResult<RequestListItem> list(AccessContext ctx, String status, Integer page, Integer size, ListFilter f, String sort, String dir) {
        int p = PageResult.page(page);
        int s = PageResult.size(size);
        Map<String, Object> params = new HashMap<>();
        StringBuilder where = listWhere(ctx, f, params);
        if (status != null && !status.isBlank()) {
            where.append(" and r.status = :status");
            params.put("status", status);
        }
        // only named columns reach the statement; anything else keeps the default order
        String order = SORTS.getOrDefault(sort == null ? "updated" : sort, "r.updated_at") + ("asc".equalsIgnoreCase(dir) ? " asc" : " desc");
        long total = jdbc.sql("select count(*) from request r join request_type t on t.code = r.type_code where " + where)
                .params(params).query(Long.class).single();
        params.put("limit", s);
        params.put("offset", p * s);
        return new PageResult<>(items(ctx, where + " order by " + order + ", r.id limit :limit offset :offset", params), p, s, total);
    }

    /** These requests as the list shows them, without any that this person may not see (ADR-173). */
    public List<RequestListItem> rows(AccessContext ctx, List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, Object> params = new HashMap<>();
        String where = access.requestPredicate(ctx, params) + " and t.kind <> 'ACCESS' and r.id = any(string_to_array(:ids, ',')::uuid[])";
        params.put("ids", Db.ids(ids));
        return items(ctx, where, params);
    }

    private List<RequestListItem> items(AccessContext ctx, String where, Map<String, Object> params) {
        List<Map<String, Object>> rows = jdbc.sql("""
                select r.id, r.number, r.status, r.type_code, t.name as type_name, t.kind, r.draft->>'subject' as subject,
                       r.owner_org_id, o.name as owner_name, r.period_start, r.period_end, r.current_revision, r.updated_at,
                       r.created_by
                from request r join request_type t on t.code = r.type_code join organization o on o.id = r.owner_org_id
                where""" + " " + where)
                .params(params).query().listOfRows();
        List<UUID> ids = rows.stream().map(m -> (UUID) m.get("id")).toList();
        Map<UUID, RequestScope> scopes = access.scopes(ids);
        Map<UUID, List<ResourceRef>> resources = resources(ids);
        List<RequestListItem> items = new ArrayList<>();
        for (Map<String, Object> m : rows) {
            UUID id = (UUID) m.get("id");
            ViewLevel level = ctx.viewLevel(scopes.get(id));
            if (level == ViewLevel.NONE) {
                continue; // defensive: predicate and evaluator must agree
            }
            boolean full = level == ViewLevel.FULL;
            items.add(new RequestListItem(id.toString(), (String) m.get("number"),
                    new TypeRef((String) m.get("type_code"), (String) m.get("type_name"), (String) m.get("kind")),
                    (String) m.get("status"), subject(m, full), full ? Ref.of((UUID) m.get("owner_org_id"), (String) m.get("owner_name")) : null,
                    resources.getOrDefault(id, List.of()),
                    new Period(iso(m.get("period_start")), iso(m.get("period_end"))),
                    ((Number) m.get("current_revision")).intValue(), level.name(), iso(m.get("updated_at")),
                    ctx.personId().equals(m.get("created_by"))));
        }
        return items;
    }

    private static String subject(Map<String, Object> m, boolean full) {
        if (!full) {
            return m.get("type_name") + " — " + m.get("number");
        }
        Object s = m.get("subject");
        return s == null || String.valueOf(s).isBlank() ? (String) m.get("type_name") : String.valueOf(s);
    }

    private static String iso(Object ts) {
        Instant i = Db.toInstant(ts);
        return i == null ? null : i.toString();
    }

    private Map<UUID, List<ResourceRef>> resources(List<UUID> requestIds) {
        Map<UUID, List<ResourceRef>> out = new HashMap<>();
        if (requestIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                select rr.request_id, r.id, r.name, r.site_id from request_resource rr join resource r on r.id = rr.resource_id
                where rr.request_id = any(string_to_array(:ids, ',')::uuid[]) order by r.code""")
                .param("ids", Db.ids(requestIds)).query((rs, n) -> {
                    out.computeIfAbsent(Db.uuid(rs, "request_id"), k -> new ArrayList<>())
                            .add(new ResourceRef(rs.getString("id"), rs.getString("name"), rs.getString("site_id")));
                    return null;
                }).list();
        return out;
    }

    // ---- boundaries pinned in a revision ---------------------------------------------------------------

    /**
     * The site boundaries a revision was submitted with (immutable version rows), so reviewers and the approval document
     * see what was decided even after the site record changes. A draft shows the current versions, marked as not pinned.
     */
    public Map<String, Object> boundaries(AccessContext ctx, UUID id, Integer revision) {
        RequestScope scope = access.requestScope(id);
        if (scope == null || ctx.viewLevel(scope) == ViewLevel.NONE) {
            throw ApiException.notFound();
        }
        ctx.confirmView(scope, ctx.viewLevel(scope));
        int current = jdbc.sql("select current_revision from request where id = :id").param("id", id).query(Integer.class).single();
        int rev = revision == null ? current : revision;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requestId", id.toString());
        out.put("revision", rev);
        List<Map<String, Object>> snapshot;
        if (rev <= 0) {
            List<UUID> resources = jdbc.sql("select resource_id from request_resource where request_id = :id").param("id", id)
                    .query(UUID.class).list();
            snapshot = boundaries.snapshot(resources);
            out.put("pinned", false);
            out.put("recorded", true);
        } else {
            String data = jdbc.sql("select data::text from request_revision where request_id = :id and revision = :v")
                    .param("id", id).param("v", rev).query(String.class).optional().orElseThrow(ApiException::notFound);
            JsonNode node = json.tree(data).path("boundaries");
            snapshot = new ArrayList<>();
            node.forEach(b -> snapshot.add(json.map(b)));
            out.put("pinned", true);
            out.put("recorded", node.isArray());
        }
        out.put("boundaries", boundaries.pinned(snapshot));
        return out;
    }

    // ---- detail -------------------------------------------------------------------------------------

    /** A task of this request going to a unit, open now or decided by this person, that this person's grants let them hold. */
    private String[] stationTask(AccessContext ctx, UUID requestId, RequestScope scope) {
        if (ctx.personId() == null) {
            return null;
        }
        return jdbc.sql("""
                select t.role_code, t.target_org_id::text, t.final from task_assignment t
                 where t.request_id = :id and t.target_org_id is not null
                   and (t.status = 'OPEN' or exists (select 1 from decision d where d.task_id = t.id and d.actor_person_id = :me))""")
                .param("id", requestId).param("me", ctx.personId())
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), String.valueOf(rs.getBoolean(3))}).list().stream()
                .filter(t -> ctx.taskGrant(t[0], UUID.fromString(t[1]), scope, Boolean.parseBoolean(t[2])).isPresent())
                .findFirst().orElse(null);
    }

    public RequestDetail detail(AccessContext ctx, UUID id) {
        RequestScope scope = access.requestScope(id);
        ViewLevel level = ctx.viewLevel(scope);
        if (level == ViewLevel.NONE) {
            // the approver of a station sees the request they are asked to decide there, or decided (ADR-062, as TNQL's): a
            // grant on «هذا المستوى فقط» above the requesting unit does not cover the request itself, only its station
            String[] station = stationTask(ctx, id, scope);
            if (station == null) {
                throw ApiException.notFound();
            }
            ctx.confirmTask(station[0], UUID.fromString(station[1]), scope, ae.mover.access.Permission.REVIEW);
            level = ViewLevel.FULL;
        } else {
            ctx.confirmView(scope, level);
        }
        boolean full = level == ViewLevel.FULL;
        if (scope.fyi().containsKey(ctx.personId())) {
            jdbc.sql("update request_fyi set first_read_at = now() where request_id = :r and person_id = :p and first_read_at is null")
                    .param("r", id).param("p", ctx.personId()).update();
        }
        Map<String, Object> r = jdbc.sql("""
                select r.*, r.draft::text as draft_text, t.name as type_name, t.kind, o.name as owner_name,
                       p.display_name as creator_name
                from request r join request_type t on t.code = r.type_code join organization o on o.id = r.owner_org_id
                join person p on p.id = r.created_by where r.id = :id""")
                .param("id", id).query().listOfRows().get(0);
        String status = (String) r.get("status");
        int revision = ((Number) r.get("current_revision")).intValue();
        JsonNode draft = json.tree((String) r.get("draft_text"));
        UUID wfVersionId = (UUID) r.get("workflow_version_id");
        WorkflowDefinition def = null;
        Map<String, Object> wfRef = null;
        if (wfVersionId != null) {
            def = workflows.definition(wfVersionId);
            wfRef = Map.of("id", wfVersionId.toString(), "version", workflows.versionNumber(wfVersionId), "name", def.name());
        } else {
            WorkflowService.PublishedWorkflow wf = workflows.latestPublished((String) r.get("type_code"));
            if (wf != null) {
                def = wf.definition(); // route preview for drafts (not pinned until submission)
            }
        }
        UUID formVersionId = (UUID) r.get("form_version_id");
        Map<String, Object> formRef = new LinkedHashMap<>();
        formRef.put("id", formVersionId.toString());
        formRef.put("version", forms.versionNumber(formVersionId));
        if (full) {
            formRef.put("schema", forms.schema(formVersionId));
        }

        List<StageView> stages = def == null ? List.of() : stages(id, revision, status, def, r.get("process_instance_id") != null
                || !"DRAFT".equals(status));
        if (!full) {
            // a summary view names no unit, for skipped ones neither (no new visibility from this record)
            stages = stages.stream().map(s -> new StageView(s.key(), s.name(), s.mode(), s.slaDays(), s.state(),
                    s.tasks().stream().map(t -> new TaskView(t.id(), t.roleName(), null, t.state(), null, null)).toList(),
                    s.skipped() == null ? null : s.skipped().stream().map(k -> new SkippedUnit(null, null, k.level(), k.order(), k.reasonCode(), k.reason())).toList())).toList();
        }
        List<MyTask> myTasks = new ArrayList<>();
        if ("SUBMITTED".equals(status)) {
            // separation of duties (ADR-027): the requester and their delegations are never offered a decision
            Set<UUID> requesters = separation.requester(id);
            SeparationOfDuties.Independence independent = separation.of(ctx);
            jdbc.sql("select t.*, rd.name as role_name from task_assignment t join role_def rd on rd.code = t.role_code where t.request_id = :id and t.status = 'OPEN' order by t.created_at")
                    .param("id", id).query((rs, n) -> {
                        UUID target = Db.uuid(rs, "target_org_id");
                        if (independent.taskGrant(rs.getString("role_code"), target, scope, rs.getBoolean("final"), requesters).isPresent()
                                && !separation.directed(ctx, Db.uuid(rs, "directed_by"))) {
                            myTasks.add(new MyTask(rs.getString("id"), rs.getString("stage_key"), rs.getString("stage_name"),
                                    rs.getString("role_name"), rs.getBoolean("final"), rs.getBoolean("requires_signature")));
                        }
                        return null;
                    }).list();
        }
        boolean creator = ctx.personId().equals(r.get("created_by"));
        boolean editable = ctx.mayModify((UUID) r.get("created_by"), (UUID) r.get("owner_org_id"), status);
        List<ExecutionTaskView> exec = executionTasks(ctx, id, scope);
        boolean canClose = "APPROVED".equals(status) && exec.stream().allMatch(e -> "DONE".equals(e.status()))
                && separation.of(ctx).mayClose(scope, separation.requester(id));

        UUID targetId = (UUID) r.get("target_reservation_id");
        TargetReservation target = targetId == null ? null : jdbc.sql("""
                select v.id, v.period_start, v.period_end, v.status, res.name from reservation v join resource res on res.id = v.resource_id
                where v.id = :id""").param("id", targetId)
                .query((rs, n) -> new TargetReservation(rs.getString("id"), rs.getString("name"),
                        new Period(Db.iso(rs, "period_start"), Db.iso(rs, "period_end")), rs.getString("status"))).single();

        return new RequestDetail(id.toString(), (String) r.get("number"),
                new TypeRef((String) r.get("type_code"), (String) r.get("type_name"), (String) r.get("kind")), status,
                subject(Map.of("type_name", r.get("type_name"), "number", r.get("number"),
                        "subject", draft.path("subject").isTextual() ? draft.path("subject").asText() : ""), full),
                full ? Ref.of((UUID) r.get("owner_org_id"), (String) r.get("owner_name")) : null,
                resources(List.of(id)).getOrDefault(id, List.of()),
                new Period(iso(r.get("period_start")), iso(r.get("period_end"))), revision, level.name(),
                iso(r.get("updated_at")), creator, ((Number) r.get("version")).intValue(),
                draft.path("unit").asText("DAYS"), (String) r.get("origin"),
                full ? orgs(id, "PARTICIPANT") : null, full ? orgs(id, "INFO") : null,
                full ? json.map(draft.path("values")) : null, full ? attachments(id) : null, target,
                formRef, wfRef,
                full ? Ref.of((UUID) r.get("created_by"), ranked((UUID) r.get("created_by"), (String) r.get("creator_name"))) : null,
                iso(r.get("created_at")), iso(r.get("submitted_at")), full ? (String) r.get("last_note") : null,
                stages, full ? history(id) : List.of(), approvalDocument(id, full),
                reservations(id, full), full ? exec : List.of(),
                new Actions(editable, editable, canClose, myTasks), full ? fyiOf(id) : List.of());
    }

    /** The person's rank before the name, when the source in force states one. */
    private String ranked(UUID person, String name) {
        Object rank = employment.who(person).get("rank");
        return rank == null ? name : rank + " " + name;
    }

    private List<FyiView> fyiOf(UUID requestId) {
        return jdbc.sql("""
                select p.display_name, o.name, f.reason, f.told_at, f.first_read_at from request_fyi f
                join person p on p.id = f.person_id join organization o on o.id = f.organization_id
                where f.request_id = :r order by o.name, p.display_name""")
                .param("r", requestId)
                .query((rs, n) -> new FyiView(rs.getString(1), rs.getString(2), rs.getString(3), iso(rs.getObject(4)), iso(rs.getObject(5)))).list();
    }

    private List<StageView> stages(UUID requestId, int revision, String status, WorkflowDefinition def, boolean started) {
        Map<String, List<TaskView>> tasks = new LinkedHashMap<>();
        Map<String, Boolean> open = new HashMap<>();
        if (started) {
            jdbc.sql("""
                    select t.id, t.stage_key, t.status, rd.name as role_name, o.name as org_name,
                           (select d.actor_name from decision d where d.task_id = t.id order by d.decided_at desc limit 1) as decided_by,
                           (select d.decided_at from decision d where d.task_id = t.id order by d.decided_at desc limit 1) as decided_at
                    from task_assignment t join role_def rd on rd.code = t.role_code left join organization o on o.id = t.target_org_id
                    where t.request_id = :id and t.revision = :rev order by t.created_at""")
                    .param("id", requestId).param("rev", revision).query((rs, n) -> {
                        String key = rs.getString("stage_key");
                        tasks.computeIfAbsent(key, k -> new ArrayList<>()).add(new TaskView(rs.getString("id"),
                                rs.getString("role_name"), rs.getString("org_name"), rs.getString("status"),
                                rs.getString("decided_by"), Db.iso(rs, "decided_at")));
                        if ("OPEN".equals(rs.getString("status"))) {
                            open.put(key, true);
                        }
                        return null;
                    }).list();
        }
        List<String> carried = started ? jdbc.sql("select unnest(carried_stages) from request_revision where request_id = :id and revision = :rev")
                .param("id", requestId).param("rev", revision).query(String.class).list() : List.of();
        Map<String, String> roleNames = new HashMap<>();
        jdbc.sql("select code, name from role_def").query((rs, n) -> roleNames.put(rs.getString("code"), rs.getString("name"))).list();
        boolean decided = List.of("APPROVED", "CLOSED").contains(status);
        // the hierarchy units each step skipped for this revision, as recorded when the route was resolved (ADR-062)
        Map<String, List<SkippedUnit>> skips = new LinkedHashMap<>();
        if (started) {
            jdbc.sql("""
                    select stage_key, organization_id, organization_name, organization_level, hierarchy_order, reason_code
                      from request_route_skip where request_id = :id and revision = :rev order by stage_key, hierarchy_order""")
                    .param("id", requestId).param("rev", revision).query((rs, n) -> {
                        skips.computeIfAbsent(rs.getString("stage_key"), k -> new ArrayList<>()).add(new SkippedUnit(
                                rs.getString("organization_id"), rs.getString("organization_name"), (Integer) rs.getObject("organization_level"),
                                rs.getInt("hierarchy_order"), rs.getString("reason_code"), "لا يوجد معتمد للسلسلة الهرمية"));
                        return null;
                    }).list();
        }
        List<StageView> out = new ArrayList<>();
        for (WorkflowDefinition.Stage s : def.stages()) {
            List<TaskView> t = tasks.get(s.key());
            String state;
            List<SkippedUnit> skipped = skips.get(s.key());
            if (carried.contains(s.key())) {
                state = "CARRIED";
            } else if (t == null && skipped != null) {
                state = "COMPLETE"; // every unit of the climb skipped: the step ended without anyone approving, and the flow went on
            } else if (t == null) {
                state = decided ? "SKIPPED" : "PENDING";
            } else if (open.containsKey(s.key())) {
                state = "SUBMITTED".equals(status) ? "ACTIVE" : "PENDING";
            } else {
                state = t.stream().anyMatch(x -> "APPROVED".equals(x.state()) || "REJECTED".equals(x.state())) ? "COMPLETE" : "PENDING";
            }
            if (t == null && skipped != null) {
                t = List.of();
            } else if (t == null) {
                t = s.assignees().stream().map(a -> new TaskView(null, roleNames.getOrDefault(a.role(), a.role()), null,
                        "CARRIED".equals(state) ? "APPROVED" : "PENDING", null, null)).toList();
            }
            out.add(new StageView(s.key(), s.name(), s.mode(), s.slaDays(), state, t, skipped));
        }
        return out;
    }

    private List<Ref> orgs(UUID requestId, String relation) {
        return jdbc.sql("""
                select o.id, o.name, o.code from request_participant p join organization o on o.id = p.organization_id
                where p.request_id = :id and p.relation = :rel order by o.code""")
                .param("id", requestId).param("rel", relation)
                .query((rs, n) -> Ref.of(Db.uuid(rs, "id"), rs.getString("name"), rs.getString("code"))).list();
    }

    public List<AttachmentView> attachments(UUID requestId) {
        return jdbc.sql("""
                select * from attachment where request_id = :id and superseded_by is null order by field_id, version""")
                .param("id", requestId)
                .query((rs, n) -> new AttachmentView(rs.getString("id"), rs.getString("field_id"), rs.getString("file_name"),
                        rs.getString("content_type"), rs.getLong("size_bytes"), rs.getString("sha256"), rs.getInt("version"),
                        rs.getString("scan_status"), rs.getString("scan_detail"), Db.iso(rs, "uploaded_at"))).list();
    }

    private List<HistoryItem> history(UUID requestId) {
        return jdbc.sql("""
                select action, actor_name, actor_role, occurred_at, reason, detail->>'note' as note,
                       coalesce((detail->>'byRequester')::boolean, false) as by_requester from audit_event
                where entity_type = 'REQUEST' and entity_id = :id and action <> 'SYSTEM_REQUEST_HEALTH_READ' order by id""")
                .param("id", requestId.toString())
                .query((rs, n) -> new HistoryItem(AuditService.label(rs.getString("action")),
                        (rs.getString("actor_role") == null ? rs.getString("actor_name") : rs.getString("actor_name") + " — " + rs.getString("actor_role"))
                                + (rs.getBoolean("by_requester") ? " (مقدم الطلب)" : ""),
                        Db.iso(rs, "occurred_at"), rs.getString("reason") != null ? rs.getString("reason") : rs.getString("note")))
                .list();
    }

    private ApprovalDocumentView approvalDocument(UUID requestId, boolean full) {
        return jdbc.sql("select *, canonical::text as doc from approval_document where request_id = :id order by revision desc limit 1")
                .param("id", requestId)
                .query((rs, n) -> {
                    JsonNode versions = json.tree(rs.getString("doc")).path("boundaryVersions");
                    UUID job = Db.uuid(rs, "signing_job_id");
                    return new ApprovalDocumentView(rs.getInt("revision"), rs.getString("sha256"),
                            rs.getString("signature_mode"), signatureLabel(rs.getString("signature_mode")),
                            full ? rs.getString("signer_name") : "صاحب الاعتماد", rs.getString("signer_role"), Db.iso(rs, "signed_at"),
                            versions.isArray() ? versions : null, full && job != null ? signingJobs.view(job).signatures() : null);
                })
                .optional().orElse(null);
    }

    /** Re-validates the published certificate signature and seal of a request's approval document now (full view). */
    public Map<String, Object> verifyApprovalDocument(AccessContext ctx, UUID requestId) {
        RequestScope scope = access.requestScope(requestId);
        if (ctx.viewLevel(scope) != ViewLevel.FULL) {
            throw ApiException.notFound();
        }
        ctx.confirmView(scope, ViewLevel.FULL);
        Map<String, Object> d = jdbc.sql("""
                select id, revision, sha256, signature_mode, signing_job_id from approval_document where request_id = :id
                order by revision desc limit 1""").param("id", requestId).query().listOfRows().stream().findFirst()
                .orElseThrow(ApiException::notFound);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("revision", d.get("revision"));
        out.put("sha256", d.get("sha256"));
        out.put("signatureMode", d.get("signature_mode"));
        UUID jobId = (UUID) d.get("signing_job_id");
        if (jobId == null) {
            out.put("verifiable", false);
            out.put("message", "المستند موثق داخلياً وليس موقعاً بشهادة؛ لا توجد توقيعات للتحقق منها.");
            return out;
        }
        byte[] signed = jdbc.sql("select signed_document from signing_job where id = :id").param("id", jobId).query(byte[].class).single();
        Map<String, String> certs = signingJobs.certificates(jobId);
        List<ApprovalSigner.Check> checks = signer.validate(signed, certs.get("PERSON"), certs.get("SEAL"));
        signingJobs.report(jobId, checks, ctx.personId(), clock.instant());
        out.put("verifiable", true);
        out.put("validatedAt", clock.instant().toString());
        out.put("passed", checks.size() == 2 && checks.stream().allMatch(ApprovalSigner.Check::passed));
        out.put("signatures", checks.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", c.role());
            m.put("subject", c.subject());
            m.put("issuer", c.issuer());
            m.put("signingTime", c.signingTime() == null ? null : c.signingTime().toString());
            m.put("indication", c.indication());
            m.put("subIndication", c.subIndication());
            m.put("passed", c.passed());
            m.put("reason", c.reason());
            return m;
        }).toList());
        return out;
    }

    public static String signatureLabel(String mode) {
        return "PKI".equals(mode)
                ? "توقيع رقمي بشهادة المعتمد وختم الجهة (JAdES)"
                : "توثيق داخلي بإعادة التحقق من هوية المعتمد — ليس توقيعاً رقمياً بشهادة";
    }

    private List<ReservationRef> reservations(UUID requestId, boolean full) {
        return jdbc.sql("""
                select v.id, res.name, v.period_start, v.period_end, v.status from reservation v join resource res on res.id = v.resource_id
                where v.request_id = :id
                   or v.id in (select target_reservation_id from request where id = :id and status in ('APPROVED', 'CLOSED'))
                order by res.code""")
                .param("id", requestId)
                .query((rs, n) -> new ReservationRef(rs.getString("id"), rs.getString("name"),
                        new Period(Db.iso(rs, "period_start"), Db.iso(rs, "period_end")), rs.getString("status"))).list();
    }

    public List<ExecutionTaskView> executionTasks(AccessContext ctx, UUID requestId, RequestScope scope) {
        Instant now = clock.instant();
        Set<UUID> requesters = separation.requester(requestId);
        SeparationOfDuties.Independence independent = separation.of(ctx);
        return jdbc.sql("""
                select e.*, rd.name as role_name, o.name as org_name, p.display_name as completer
                from execution_task e join role_def rd on rd.code = e.role_code left join organization o on o.id = e.target_org_id
                left join person p on p.id = e.completed_by where e.request_id = :id order by e.created_at, e.key""")
                .param("id", requestId)
                .query((rs, n) -> {
                    boolean open = "OPEN".equals(rs.getString("status"));
                    Instant due = Db.instant(rs, "due_at");
                    // offered only when the server would accept it: role, assignment and independence by purpose (ADR-028)
                    SeparationOfDuties.StepRule rule = open ? separation.step(rs.getString("purpose"), requestId, requesters) : null;
                    boolean can = open && rule.waiting() == null
                            && independent.executionGrant(rs.getString("role_code"), Db.uuid(rs, "target_org_id"), scope, rule.excluded()).isPresent()
                            && !separation.directed(ctx, Db.uuid(rs, "directed_by"));
                    return new ExecutionTaskView(rs.getString("id"), rs.getString("key"), rs.getString("name"),
                            rs.getString("role_name"), rs.getString("org_name"), due.toString(), rs.getString("status"),
                            rs.getBoolean("evidence_required"), rs.getString("completer"), Db.iso(rs, "completed_at"),
                            rs.getString("note"), open && due.isBefore(now), can);
                }).list();
    }
}
