package ae.mover.stationing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ae.mover.access.AccessContext;
import ae.mover.access.Grant;
import ae.mover.access.Permission;
import ae.mover.access.SeparationOfDuties;
import ae.mover.access.StepStatus;
import ae.mover.access.PersonKeys;
import ae.mover.access.SeparationOfDuties;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.common.Json;
import ae.mover.common.RequestNumbers;
import ae.mover.stationing.RestationingChecks.Result;
import ae.mover.stationing.RouteDerivation.RouteStage;
import ae.mover.stationing.StationingPolicyStore.PolicyVersion;

/**
 * The re-stationing request lifecycle of Model V3 (docs/STATIONING_MODEL_V3_AR.md §1, §3, §7; ADR-033), on the server:
 *
 * <ul>
 *   <li>a draft belongs to its requester and its requesting unit; submission pins the policy version in force, takes
 *       the requesting unit's hierarchy snapshot and derives the route from that unit upward (O-07, O-09, O-03b);</li>
 *   <li>a stage is decided through the permission of its kind — a hierarchy level through APPROVE_HIERARCHY held in the
 *       stage unit's own approver seat, unit operations and the final approval by the nearest holder — confirmed by OpenFGA,
 *       never by the requester or on the requester's delegation, and one human decides at most one stage of a request; a
 *       request whose deployment areas lie beyond the policy's range is flagged on every stage and its final stage decides
 *       the excess with the request (ADR-078, no exception stage of its own);</li>
 *   <li>a return for changes keeps the request; resubmission takes again only the decisions resting on a changed fact
 *       (V2 D18); a hierarchy change pauses the request, and confirmation rebuilds the route from the same unit with
 *       every stage decided again, the earlier route kept with its decisions (O-10, O-10b);</li>
 *   <li>activation is a separate act by a human who is neither the requester nor the final approver (D1), refused on
 *       a drifted hierarchy (O-16) and on geography occupied since approval; it registers the site, writes the
 *       stationing and the deployment areas and the outbound events in one transaction and never touches site links
 *       (O-14);</li>
 *   <li>a temporary stationing overlays the preserved permanent base (V2 D7), starts at its approved start and returns
 *       automatically at its end.</li>
 * </ul>
 */
@Service
public class RestationingService {

    public static final Set<String> EDITABLE = Set.of("DRAFT", "RETURNED_FOR_CHANGES", "PAUSED_HIERARCHY_CHANGED");

    public record SiteInput(Map<String, Object> geometry, UUID copiedFrom, String shape) {
    }

    public record ContentInput(String kind, String start, String end, List<UUID> scope, Map<UUID, String> occupants,
                               SiteInput site, Map<String, Object> primary, Map<String, Object> alternative,
                               Map<String, String> exceptions, String reason, UUID existingSite, RestationingContent.SiteInfo siteInfo) {
        RestationingContent toContent() {
            Map<UUID, RestationingContent.OccupantDecision> occ = new LinkedHashMap<>();
            if (occupants != null) {
                occupants.forEach((k, v) -> {
                    if (v != null && !v.isBlank()) {
                        try {
                            occ.put(k, RestationingContent.OccupantDecision.valueOf(v));
                        } catch (IllegalArgumentException e) {
                            throw ApiException.validation("قرار غير معروف لوحدة من فرع آخر: " + v);
                        }
                    }
                });
            }
            return new RestationingContent(kind, time(start), time(end), scope, occ,
                    site == null || site.geometry() == null ? null
                            : new RestationingContent.ProposedSite(site.geometry(), site.copiedFrom(), site.shape()),
                    primary, alternative, exceptions, reason, existingSite, siteInfo);
        }

        private static Instant time(String s) {
            if (s == null || s.isBlank()) {
                return null;
            }
            try {
                return Instant.parse(s);
            } catch (RuntimeException e) {
                throw ApiException.validation("تاريخ غير مقروء: " + s);
            }
        }
    }

    public record CreateInput(UUID requestingUnitId, ContentInput content, String purpose) {
    }

    /** The units informed after final approval (ADR-045): none is a recorded choice too. */
    public record FyiInput(List<UUID> units, String note) {
    }

    public record ReasonInput(String reason) {
    }

    /**
     * APPROVE, RETURN or REJECT — or, with {@code parts} (part → APPROVE or CHANGES), the stage's decision part by part
     * («الاعتماد الجزئي», ADR-090): RETURN when a part needs changes, APPROVE when every part is approved. {@code version} is the
     * request as the approver read it: a decision on one that changed since is refused, so nothing unseen is approved.
     */
    public record DecisionInput(String decision, String reason, Map<String, String> parts, Map<String, String> partNotes, Integer version) {
        public DecisionInput(String decision, String reason) {
            this(decision, reason, null, null, null);
        }

        boolean byParts() {
            return parts != null && !parts.isEmpty();
        }
    }

    /** A request as stored. */
    record Req(UUID id, String number, UUID requester, UUID unit, String state, RestationingContent content, Integer policyVersion,
               int routeNo, List<UUID> routePath, HierarchySnapshot snapshot, Map<String, Object> returned, Map<String, Object> paused,
               UUID finalApprover, UUID activatedBy, Instant activatedAt, UUID siteId, Instant createdAt, Instant updatedAt,
               String kind, UUID parentId, String purpose, UUID routeVersion) {
        boolean extension() {
            return "EXTENSION".equals(kind);
        }
    }

    /** A stage as stored. */
    record StageRow(UUID id, int routeNo, int position, String key, String kind, UUID unit, String permission, String label,
                    List<Map<String, Object>> satisfies, Set<Fact> dependsOn, boolean finalStage, String independentOf, String mark,
                    UUID decidedBy, UUID viaDelegation, Instant decidedAt, UUID directedTo, UUID directedBy, Instant directedAt,
                    String directedReason) {
        /** Where the stage waits: the unit it was directed to (ADR-143), else its own; null for one decided by the nearest scope. */
        UUID at() {
            return directedTo != null ? directedTo : unit;
        }

        /** The unit whose approvers decide it: {@link #at}, else the requesting unit. */
        UUID scope(UUID requesting) {
            return at() != null ? at() : requesting;
        }

        StageRow directed(UUID to, UUID by, Instant when, String why) {
            return new StageRow(id, routeNo, position, key, kind, unit, permission, label, satisfies, dependsOn, finalStage, independentOf, mark,
                    decidedBy, viaDelegation, decidedAt, to, by, when, why);
        }

        boolean marked() {
            return mark != null;
        }

        /** Decided by a person (approved, or carried from an earlier decision) — a skipped hierarchy stage is not (ADR-062). */
        boolean decided() {
            return mark != null && !SKIPPED.equals(mark);
        }

        StageRow withMark(String m) {
            return new StageRow(id, routeNo, position, key, kind, unit, permission, label, satisfies, dependsOn, finalStage, independentOf, m,
                    decidedBy, viaDelegation, decidedAt, directedTo, directedBy, directedAt, directedReason);
        }
    }

    /** The states in which a request's checks are computed now; past them, the checks it was sent with are shown. */
    static final Set<String> CHECKED_LIVE = Set.of("DRAFT", "UNDER_REVIEW", "RETURNED_FOR_CHANGES", "PAUSED_HIERARCHY_CHANGED");

    /** The stages inside the requesting unit, whose approver may correct an area himself (ADR-117; owner, 29 Nov 2026). */
    static final Set<String> EDITS_IN_UNIT = Set.of("HIERARCHY", "UNIT_OPERATIONS");

    /** A stage inside the unit that is not the final approval, whatever its kind. */
    static boolean editsInUnit(StageRow stage) {
        return EDITS_IN_UNIT.contains(stage.kind()) && !stage.finalStage();
    }

    /** A hierarchy stage whose level has no approver, own or inherited (ADR-058), is passed and recorded (owner, 16 Nov 2026, ADR-062). */
    static final String SKIPPED = "SKIPPED";
    static final String NO_HIERARCHY_APPROVER = "NO_HIERARCHY_APPROVER";
    static final String NO_HIERARCHY_APPROVER_TEXT = "تم تجاوز هذه الجهة لعدم وجود معتمد للسلسلة الهرمية";

    private final JdbcClient jdbc;
    private final Json json;
    private final AuditService audit;
    private final StationingPolicyStore policies;
    private final RestationingChecks checks;
    private final OrgHierarchy hierarchy;
    private final StationingOutbox outbox;
    private final PersonKeys keys;
    @org.springframework.beans.factory.annotation.Autowired
    private PartReviews partReviews;
    private final TransactionTemplate tx;
    private final PlaceInfo placeInfo;
    private final StationingRoutes routes;
    private final ae.mover.access.Stations stations;
    /** Who a person is and where they serve, from the one source in force (ADR-152): the same words on every screen. */
    @org.springframework.beans.factory.annotation.Autowired
    private ae.mover.security.EmploymentContextResolver employment;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<LandParts> land;

    /** The units whose requesters may approve stages of their own requests (ADR-171). */
    private final SelfApprovals selfApprovals;

    public RestationingService(JdbcClient jdbc, Json json, AuditService audit, StationingPolicyStore policies, RestationingChecks checks,
                               OrgHierarchy hierarchy, StationingOutbox outbox, PersonKeys keys, TransactionTemplate tx, PlaceInfo placeInfo,
                               StationingRoutes routes, ae.mover.access.Stations stations, SelfApprovals selfApprovals) {
        this.selfApprovals = selfApprovals;
        this.stations = stations;
        this.routes = routes;
        this.placeInfo = placeInfo;
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.policies = policies;
        this.checks = checks;
        this.hierarchy = hierarchy;
        this.outbox = outbox;
        this.keys = keys;
        this.tx = tx;
    }

    // ---- draft ----------------------------------------------------------------------------------------------

    public UUID create(AccessContext ctx, CreateInput in, Instant now) {
        if (in == null || in.requestingUnitId() == null || in.content() == null) {
            throw ApiException.validation("حدد الوحدة الطالبة ومحتوى الطلب.");
        }
        String purpose = in.purpose() == null || in.purpose().isBlank() ? RestationingChecks.RESTATIONING : in.purpose();
        if (RestationingChecks.INITIAL_STATIONING.equals(purpose)) {
            throw ApiException.validation(INITIAL_IN_SETUP);
        }
        Permission create = createPermission(purpose);
        if (!ctx.canFor(create, in.requestingUnitId())) {
            throw ApiException.forbidden(RestationingChecks.RESTATIONING.equals(purpose)
                    ? "إنشاء طلب إعادة تمركز يحتاج صلاحية «طلب إعادة التمركز» للوحدة الطالبة."
                    : "هذا الطلب يحتاج صلاحيته الخاصة للوحدة الطالبة.");
        }
        RestationingContent c = in.content().toContent();
        return tx.execute(s -> {
            refuseDuplicate(purpose, c.scope(), null);
            String number = RequestNumbers.draft(jdbc, true);
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                    insert into restationing_request(id, number, requester_id, requesting_unit_id, state, kind, start_at, end_at, reason,
                                                     content, created_at, updated_at, purpose)
                    values (:id, :n, :by, :unit, 'DRAFT', :kind, :start, :end, :reason, cast(:c as jsonb), :now, :now, :purpose)""")
                    .param("id", id).param("n", number).param("by", ctx.personId()).param("unit", in.requestingUnitId())
                    .param("kind", c.kind()).param("start", Db.ts(c.start() == null ? now : c.start()))
                    .param("end", c.end() == null ? null : Db.ts(c.end())).param("reason", c.reason())
                    .param("c", json.write(c.stored())).param("now", Db.ts(now)).param("purpose", purpose).update();
            Map<String, Object> created = new LinkedHashMap<>(c.summary());
            created.put("purpose", purpose);
            audit.recordAs(ctx.actor(), "RESTATIONING_CREATED", "RESTATIONING_REQUEST", id.toString(), number, created, null);
            return id;
        });
    }

    /**
     * «تعديل وإعادة الإرسال» (owner, 28 Dec 2026; ADR-139): a rejected request is not built again from the start. A new draft with
     * the same content opens in the editor, for whoever may make this request for the requesting unit; the rejected one stays in
     * the record as it was decided. Asked twice, the draft (or the request) already made from it is given back.
     */
    public UUID resend(AccessContext ctx, UUID id, Instant now) {
        return tx.execute(s -> {
            Req r = lock(id);
            requireVisible(ctx, r);
            if (!ctx.canFor(createPermission(r.purpose()), r.unit())) {
                throw ApiException.forbidden("يحتاج صلاحية هذا الطلب للوحدة الطالبة.");
            }
            if (!resendable(r)) {
                throw ApiException.validation("يُعاد إرسال الطلب المرفوض وحده.");
            }
            Map<String, Object> made = resentAs(id);
            if (made != null) {
                return UUID.fromString(made.get("id").toString());
            }
            refuseDuplicate(r.purpose(), r.content().scope(), null);
            String number = RequestNumbers.draft(jdbc, true);
            UUID copy = UUID.randomUUID();
            jdbc.sql("""
                    insert into restationing_request(id, number, requester_id, requesting_unit_id, state, kind, start_at, end_at, reason,
                                                     content, created_at, updated_at, purpose)
                    select :copy, :n, :by, requesting_unit_id, 'DRAFT', kind, start_at, end_at, reason, content, :now, :now, purpose
                      from restationing_request where id = :id""")
                    .param("copy", copy).param("n", number).param("by", ctx.personId()).param("now", Db.ts(now)).param("id", id).update();
            Map<String, Object> created = new LinkedHashMap<>(r.content().summary());
            created.put("purpose", r.purpose());
            created.put("copiedFromId", id.toString());
            created.put("copiedFrom", r.number());
            audit.recordAs(ctx.actor(), "RESTATIONING_CREATED", "RESTATIONING_REQUEST", copy.toString(), number, created, null);
            return copy;
        });
    }

    /** A rejected request that may be asked for again: an initial stationing is no longer asked for, an extension has its own way. */
    private static boolean resendable(Req r) {
        return "REJECTED".equals(r.state()) && !r.extension() && !RestationingChecks.INITIAL_STATIONING.equals(r.purpose());
    }

    /** The request made again from this rejected one, unless it was itself rejected or cancelled since; or null. */
    private Map<String, Object> resentAs(UUID id) {
        return jdbc.sql("""
                select q.id::text as id, q.number from audit_event a join restationing_request q on q.id::text = a.entity_id
                 where a.action = 'RESTATIONING_CREATED' and a.detail->>'copiedFromId' = :id
                   and q.state not in ('REJECTED', 'CANCELLED_BEFORE_ACTIVATION')
                 order by q.created_at desc limit 1""").param("id", id.toString()).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("id"));
            m.put("number", rs.getString("number"));
            return m;
        }).optional().orElse(null);
    }

    /** Who rejected the request, on which stage, why and when: from the decision's own record. */
    private Map<String, Object> rejection(UUID id) {
        return jdbc.sql("""
                select occurred_at, actor_name, reason, detail::text as detail from audit_event
                 where entity_id = :id and action = 'RESTATIONING_REJECTED' order by occurred_at desc limit 1""")
                .param("id", id.toString()).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("by", rs.getString("actor_name"));
                    m.put("reason", rs.getString("reason"));
                    m.put("at", Db.instant(rs, "occurred_at").toString());
                    m.put("stageKey", rs.getString("detail") == null ? null : json.map(rs.getString("detail")).get("stage"));
                    return m;
                }).optional().orElse(null);
    }

    /** {@link #rejection} with the stage named as the route names it. */
    private Map<String, Object> rejection(UUID id, List<StageRow> route) {
        Map<String, Object> m = rejection(id);
        if (m != null) {
            Object key = m.remove("stageKey");
            m.put("stage", route.stream().filter(x -> x.key().equals(key)).findFirst().map(this::stageLabel).orElse(null));
        }
        return m;
    }

    /** The default policy's generic label is shown as the unit's level (owner, 29 Nov 2026). */
    private String stageLabel(StageRow x) {
        Integer level = x.unit() == null ? null : unitLevel(x.unit());
        return level != null && StationingPolicyDefault.GENERIC_LABEL.equals(x.label()) ? "اعتماد المستوى " + level : x.label();
    }

    /**
     * Which right opens a request of this purpose — and so whose request it is, for the requesting unit (RULE A, ADR-069):
     * «طلب إعادة التمركز ومناطق الانتشار» for a re-stationing and a deployment-area request (one right since ADR-078), «طلب
     * اعتماد موقع» for a site. An initial stationing can no longer be asked for; an old one belongs to the same requesters as a
     * re-stationing, who may follow it and cancel it.
     */
    static Permission createPermission(String purpose) {
        return switch (purpose) {
            case RestationingChecks.RESTATIONING, RestationingChecks.DEPLOYMENT_AREAS, RestationingChecks.INITIAL_STATIONING -> Permission.CREATE_RESTATIONING;
            case RestationingChecks.SITE_REGISTRATION -> Permission.REQUEST_SITE_REGISTRATION;
            default -> throw ApiException.validation("نوع طلب غير معروف.");
        };
    }

    /** Initial stationing is recorded with its site in «تهيئة المواقع» (ADR-067, ADR-076), never asked for (ADR-078). */
    static final String INITIAL_IN_SETUP = "طلب التمركز الأولي أُلغي بقرار المالك: يُسجَّل التمركز الأولي للوحدة مع موقعها من «تهيئة المواقع».";

    /**
     * The path a request follows (ADR-046): the version it was pinned to when first sent; a draft takes the one in force now. A
     * request sent while its type had none stays on the policy's route, as does a type with none.
     */
    private StationingRoutes.RouteRule pathOf(Req r) {
        if (r.routeVersion() != null) {
            return routes.byId(r.routeVersion()).orElse(null);
        }
        return "DRAFT".equals(r.state()) ? routes.published(r.purpose()).map(Map.Entry::getValue).orElse(null) : null;
    }

    /** One open initial-stationing or deployment request at a time for a unit: another would overwrite what the first decides. */
    private void refuseDuplicate(String purpose, List<UUID> units, UUID self) {
        if (!RestationingChecks.INITIAL_STATIONING.equals(purpose) && !RestationingChecks.DEPLOYMENT_AREAS.equals(purpose)) {
            return;
        }
        for (UUID unit : units) {
            String open = openRequest(purpose, unit, self);
            if (open != null) {
                throw ApiException.validation("يوجد طلب مفتوح لهذه الوحدة (" + open + "). أكمله أو انتظر القرار فيه.");
            }
        }
    }

    /** The number of a sent and still open request of this purpose covering a unit, or null; a draft holds nothing back (ADR-141). */
    String openRequest(String purpose, UUID unit, UUID self) {
        return jdbc.sql("""
                select number from restationing_request
                 where purpose = :p and jsonb_exists(content->'scope', :u) and (cast(:self as uuid) is null or id <> cast(:self as uuid))
                   and state in ('UNDER_REVIEW', 'RETURNED_FOR_CHANGES', 'PAUSED_HIERARCHY_CHANGED', 'APPROVED_NOT_ACTIVATED', 'CANCELLATION_PENDING')
                 order by created_at desc limit 1""")
                .param("p", purpose).param("u", unit.toString()).param("self", self == null ? null : self.toString())
                .query(String.class).optional().orElse(null);
    }

    public void edit(AccessContext ctx, UUID id, ContentInput in, Instant now) {
        edit(ctx, id, in, null, false, now);
    }

    /**
     * {@code expected}: the version the editor holds; another person's save since then is not overwritten. {@code auto}: a save
     * the editor makes by itself (ADR-141) — the first one after anything else is one audit row, the following ones by the same
     * person add none; what is sent is kept in full in its revision.
     */
    public void edit(AccessContext ctx, UUID id, ContentInput in, Integer expected, boolean auto, Instant now) {
        if (in == null) {
            throw ApiException.validation("محتوى الطلب مطلوب.");
        }
        RestationingContent c = in.toContent();
        tx.executeWithoutResult(s -> {
            Req r = lock(id);
            requireOwnerEditable(ctx, r);
            if (expected != null && !expected.equals(version(id))) {
                throw ApiException.staleRevision();
            }
            if (r.extension()) {
                editExtension(ctx, r, c, now);
                return;
            }
            // a save that changes nothing (the editor saves before every sending) is not an edit (owner, 29 Nov 2026: one
            // correction showed as fifteen «تعديل الطلب» rows)
            boolean same = Boolean.TRUE.equals(jdbc.sql("select content = cast(:c as jsonb) from restationing_request where id = :id")
                    .param("c", json.write(c.stored())).param("id", id).query(Boolean.class).single());
            if (same) {
                return;
            }
            jdbc.sql("""
                    update restationing_request set content = cast(:c as jsonb), kind = :kind, start_at = :start, end_at = :end,
                           reason = :reason, updated_at = :now, version = version + 1 where id = :id""")
                    .param("c", json.write(c.stored())).param("kind", c.kind()).param("start", Db.ts(c.start() == null ? now : c.start()))
                    .param("end", c.end() == null ? null : Db.ts(c.end())).param("reason", c.reason()).param("now", Db.ts(now))
                    .param("id", id).update();
            if (auto && lastActionIsEditBy(ctx, id)) {
                return;
            }
            Map<String, Object> edited = new LinkedHashMap<>(c.summary());
            edited.put("site", siteFacts(c));
            audit.recordAs(ctx.actor(), "RESTATIONING_EDITED", "RESTATIONING_REQUEST", id.toString(), r.number(), edited, null);
        });
    }

    private int version(UUID id) {
        return jdbc.sql("select version from restationing_request where id = :id").param("id", id).query(Integer.class).single();
    }

    private boolean lastActionIsEditBy(AccessContext ctx, UUID id) {
        return jdbc.sql("select action, actor_person_id from audit_event where entity_id = :id and action <> 'SYSTEM_REQUEST_HEALTH_READ' order by id desc limit 1")
                .param("id", id.toString()).query((rs, n) -> "RESTATIONING_EDITED".equals(rs.getString("action"))
                        && ctx.personId().equals(Db.uuid(rs, "actor_person_id"))).optional().orElse(false);
    }

    /**
     * «حذف المسودة» (owner, 29 Nov 2026; ADR-125): a request never sent is removed by whoever may edit it for the requesting unit,
     * so it no longer holds the unit's place for its next request. Only a draft — once sent, a request stays for the record and is
     * cancelled instead. The deletion is audited with the draft's number and content.
     */
    public void deleteDraft(AccessContext ctx, UUID id, Instant now) {
        tx.executeWithoutResult(s -> {
            Req r = lock(id);
            if (!ctx.canFor(createPermission(r.purpose()), r.unit())) {
                throw ApiException.forbidden("يحتاج صلاحية هذا الطلب للوحدة الطالبة.");
            }
            if (!"DRAFT".equals(r.state())) {
                throw ApiException.validation("لا تُحذف إلا مسودة لم تُرسل؛ الطلب المرسل يبقى في السجل ويُلغى عند الحاجة.");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("purpose", r.purpose());
            detail.put("unitId", r.unit().toString());
            detail.put("content", jdbc.sql("select content::text from restationing_request where id = :id").param("id", id).query(String.class).single());
            for (String child : List.of("restationing_action", "restationing_route_skip", "restationing_stage", "restationing_revision", "restationing_fyi")) {
                jdbc.sql("delete from " + child + " where request_id = :id").param("id", id).update();
            }
            jdbc.sql("delete from restationing_request where id = :id and state = 'DRAFT'").param("id", id).update();
            audit.recordAs(ctx.actor(), "RESTATIONING_DRAFT_DELETED", "RESTATIONING_REQUEST", id.toString(), r.number(), detail, null);
        });
    }

    /** A deployment area corrected by the approver deciding the current stage (owner, 29 Nov 2026; ADR-117). */
    public record ApproverEditInput(String part, Map<String, Object> geometry, String note) {
    }

    /**
     * «تعديل بنفسي» (owner, 29 Nov 2026; ADR-117): the person deciding the current stage corrects the main or the sub deployment
     * area himself instead of returning the request — one valid polygon, re-checked at once; the change is audited with the
     * stage, his capacity and his note, and the requester and every later stage see that this area was changed by him. The
     * the stages that approved before him are reopened and decide again; he decides when the request reaches him again.
     */
    public void approverEdit(AccessContext ctx, UUID id, ApproverEditInput in, Instant now) {
        if (in == null || !("primary".equals(in.part()) || "alternative".equals(in.part())) || in.geometry() == null) {
            throw ApiException.validation("اختر المنطقة التي تعدّلها وارسم حدودها.");
        }
        String geo = json.write(in.geometry());
        String problem = checks.polygonProblem(geo);
        if (problem != null) {
            throw ApiException.validation("الحدود الجديدة: " + problem);
        }
        tx.executeWithoutResult(s -> {
            Req r = lock(id);
            if (!"UNDER_REVIEW".equals(r.state())) {
                throw ApiException.validation("يُعدَّل الطلب أثناء الاعتماد فقط.");
            }
            List<StageRow> route = stages(id, r.routeNo());
            StageRow stage = route.stream().filter(x -> !x.marked()).findFirst().orElseThrow();
            Grant g = requireDecider(ctx, r, stage, route);
            if (!editsInUnit(stage)) {
                // the final approval and a branch outside the unit return the request; they do not draw on it (owner, 29 Nov 2026)
                throw ApiException.validation("التعديل بنفسك لمعتمدي الوحدة فقط. أعد الطلب إلى مقدمه ليعدّله.");
            }
            RestationingContent c = r.content();
            if (("primary".equals(in.part()) ? c.primary() : c.alternative()) == null) {
                throw ApiException.validation("لا توجد هذه المنطقة في الطلب لتعديلها.");
            }
            // occupied ground is a hard block here as on every sending (O-08; owner, 29 Nov 2026): the request's own units are free
            List<String> taken = checks.takenOrReserved(geo, c.scope(), now);
            if (!taken.isEmpty()) {
                throw ApiException.validation(("primary".equals(in.part()) ? "منطقة الانتشار الرئيسية" : "منطقة الانتشار الفرعية")
                        + " تتداخل مع أرض مشغولة: " + String.join("، ", taken) + " — انقلها إلى أرض خالية.");
            }
            // «مسافة الأمان» (ADR-149): an approver may not draw it nearer than a request may be sent
            List<String> tooNear = new ArrayList<>();
            policies.byVersion(r.policyVersion()).ifPresent(pv -> checks.near(in.part(),
                    "primary".equals(in.part()) ? "منطقة الانتشار الرئيسية" : "منطقة الانتشار الفرعية", geo, c.scope(), pv.values(), now, tooNear));
            if (!tooNear.isEmpty()) {
                throw ApiException.validation(tooNear.get(0));
            }
            double before = geoArea(json.write("primary".equals(in.part()) ? c.primary() : c.alternative()));
            RestationingContent next = new RestationingContent(c.kind(), c.start(), c.end(), c.scope(), c.occupants(), c.site(),
                    "primary".equals(in.part()) ? in.geometry() : c.primary(), "alternative".equals(in.part()) ? in.geometry() : c.alternative(),
                    c.exceptions(), c.reason(), c.existingSite(), c.siteInfo());
            jdbc.sql("update restationing_request set content = cast(:c as jsonb), updated_at = :now, version = version + 1 where id = :id")
                    .param("c", json.write(next.stored())).param("now", Db.ts(now)).param("id", id).update();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("part", in.part());
            detail.put("stage", stage.key());
            detail.put("stageLabel", stage.label());
            detail.put("areaBeforeM2", Math.round(before));
            detail.put("areaAfterM2", Math.round(geoArea(geo)));
            // the stages that approved before him decide again on what changed (owner, 29 Nov 2026): their approvals are
            // reopened — a level passed for want of an approver stays passed — and the request goes back to the first of them;
            // a part they approved and that did not change stays approved there (PartReviews keeps it by its fingerprint)
            List<String> reopened = route.stream().filter(x -> x.position() < stage.position()
                    && ("APPROVED".equals(x.mark()) || "CARRIED".equals(x.mark()))).map(StageRow::label).toList();
            jdbc.sql("""
                    update restationing_stage set mark = null, decided_by = null, via_delegation = null, decided_at = null
                     where request_id = :id and route_no = :r and position < :p and mark in ('APPROVED', 'CARRIED')""")
                    .param("id", id).param("r", r.routeNo()).param("p", stage.position()).update();
            detail.put("stagesReopened", reopened);
            audit.record(ctx.actor(), new AuditService.Capacity(g.roleName(), g.orgName(), g.delegationId()),
                    "RESTATIONING_APPROVER_EDITED", "RESTATIONING_REQUEST", id.toString(), r.number(), detail,
                    in.note() == null || in.note().isBlank() ? null : in.note().trim(), null);
        });
    }

    private double geoArea(String geoJson) {
        return jdbc.sql("select ST_Area(ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326)::geography)").param("g", geoJson).query(Double.class).single();
    }

    /** The checks of the current content against the pinned policy version, or the one in force for a draft. */
    public Map<String, Object> checks(AccessContext ctx, UUID id, Instant now) {
        Req r = load(id).orElseThrow(ApiException::notFound);
        requireVisible(ctx, r);
        // past its review the request is history: its checks are those it was sent with, not a check of its own result against
        // the register (owner, 29 Nov 2026: an activated request said «للوحدة منطقتا انتشار نافذتان بالفعل» about its own areas)
        if (!CHECKED_LIVE.contains(r.state())) {
            String sent = jdbc.sql("select checks::text from restationing_revision where request_id = :id order by n desc limit 1")
                    .param("id", id).query(String.class).optional().orElse(null);
            if (sent != null) {
                return named(ctx, json.map(sent));
            }
        }
        Optional<PolicyVersion> pv = r.policyVersion() == null ? policies.inForce(now) : policies.byVersion(r.policyVersion());
        if (pv.isEmpty()) {
            Map<String, Object> none = new LinkedHashMap<>();
            none.put("ok", false);
            none.put("problems", List.of("لا توجد سياسة تمركز نافذة؛ ينشرها مسؤول النظام قبل إرسال أي طلب."));
            none.put("policyVersion", null);
            return none;
        }
        Result res = r.extension() ? extensionChecks(r, pv.get().values(), now)
                : checks.evaluate(r.purpose(), r.unit(), r.content(), pv.get().values(), pv.get().version(), now, pathOf(r));
        return named(ctx, json.map(json.write(checkView(res, pv.get().version()))));
    }

    /** Near ground is measured for everyone and named by its number; the unit's name goes only to who may see that unit (ADR-149). */
    private Map<String, Object> named(AccessContext ctx, Map<String, Object> view) {
        if (!(view.get("near") instanceof List<?> near) || near.isEmpty()) {
            return view;
        }
        Set<UUID> mine = reach(ctx, Permission.VIEW);
        Map<String, Object> out = new LinkedHashMap<>(view);
        out.put("near", near.stream().map(x -> {
            Map<String, Object> m = new LinkedHashMap<>();
            ((Map<?, ?>) x).forEach((k, v) -> m.put(String.valueOf(k), v));
            List<String> names = !(m.remove("units") instanceof List<?> ids) ? List.of()
                    : ids.stream().map(i -> UUID.fromString(String.valueOf(i))).filter(mine::contains)
                            .map(i -> hierarchy.unit(i).map(OrgUnit::name).orElse(null)).filter(java.util.Objects::nonNull).toList();
            m.put("unit", names.isEmpty() ? null : String.join("، ", names));
            return m;
        }).toList());
        return out;
    }

    // ---- submission -----------------------------------------------------------------------------------------

    public void submit(AccessContext ctx, UUID id, ReasonInput in, Instant now) {
        String reason = in == null || in.reason() == null ? "" : in.reason().trim();
        tx.executeWithoutResult(s -> {
            Req r = lock(id);
            requireOwnerEditable(ctx, r);
            String number = r.number();
            boolean first = "DRAFT".equals(r.state());
            boolean wasPaused = "PAUSED_HIERARCHY_CHANGED".equals(r.state());
            PolicyVersion pv = first
                    ? policies.inForce(now).orElseThrow(() -> ApiException.validation("لا توجد سياسة تمركز نافذة؛ ينشرها مسؤول النظام قبل إرسال أي طلب."))
                    : policies.byVersion(r.policyVersion()).orElseThrow();
            refuseDuplicate(r.purpose(), r.content().scope(), r.id());
            Result res = r.extension() ? extensionChecks(r, pv.values(), now) : checks.evaluate(r.purpose(), r.unit(), r.content(), pv.values(), pv.version(), now, pathOf(r));
            if (!res.ok()) {
                throw ApiException.validation(res.problems().get(0), Map.of("problems", res.problems()));
            }
            if (!first && reason.length() < 5) {
                throw ApiException.validation(wasPaused ? "أكّد الطلب بسبب مكتوب لإعادة بناء المسار (5 أحرف على الأقل)."
                        : "اذكر ما عدّلته عند إعادة الإرسال (5 أحرف على الأقل).");
            }
            // the official number is given on the first sending that passes the checks (ADR-141)
            if (first && RequestNumbers.isDraft(number)) {
                number = RequestNumbers.stationing(jdbc, r.unit(), now);
                jdbc.sql("update restationing_request set number = :n where id = :id").param("n", number).param("id", id).update();
            }
            List<RouteStage> fresh = res.route();
            Map<String, Object> prev = lastRevision(id);
            Set<Fact> changed = prev == null ? EnumSet.allOf(Fact.class)
                    : RestationingContent.changed(RestationingContent.fromStored(json.map(prev.get("content").toString())), r.content());
            List<StageRow> old = stages(id, r.routeNo());
            int routeNo;
            List<StageRow> next = new ArrayList<>();
            List<Map<String, Object>> invalidated = new ArrayList<>();
            List<String> carried = new ArrayList<>();
            if (first || wasPaused) {
                routeNo = r.routeNo() + 1;
                // O-10b: after a hierarchy change every stage is decided again; the earlier route stays as route_no - 1
                old.stream().filter(StageRow::decided).forEach(o -> invalidated.add(decisionOf(o)));
                for (int i = 0; i < fresh.size(); i++) {
                    next.add(row(fresh.get(i), routeNo, i, null, null, null, null));
                }
            } else {
                routeNo = r.routeNo();
                // owner, 29 Nov 2026 (ADR-118): corrected after a return, the request goes straight back to the stage that
                // returned it; the stages decided before it stay decided and their deciders are told what changed
                String backTo = r.returned() == null ? null : (String) r.returned().get("stage");
                if (backTo != null && fresh.stream().anyMatch(st -> st.key().equals(backTo))) {
                    straightBack(old, fresh, backTo, routeNo, next, carried);
                } else {
                    reconcile(old, fresh, changed, routeNo, next, invalidated, carried);
                }
                jdbc.sql("delete from restationing_stage where request_id = :id and route_no = :r").param("id", id).param("r", routeNo).update();
            }
            // ADR-062: every hierarchy stage is looked at again for this submission; nobody there, own or inherited → skipped
            List<StageRow> resolved = new ArrayList<>();
            List<StageRow> skippedNow = new ArrayList<>();
            Set<UUID> asker = requesters(r);
            asker.addAll(humans(ctx.personId()));
            // a level already passed on this route is not recorded again when the request is sent back to it (owner, 29 Nov 2026)
            Set<String> passedBefore = first || wasPaused ? Set.of()
                    : old.stream().filter(o -> SKIPPED.equals(o.mark())).map(StageRow::key).collect(java.util.stream.Collectors.toSet());
            // a stage directed to another unit stays there when the request comes back to it on the same route (ADR-143)
            Map<String, StageRow> directed = first || wasPaused ? Map.of()
                    : old.stream().filter(o -> o.directedTo() != null).collect(java.util.stream.Collectors.toMap(StageRow::key, o -> o));
            for (StageRow made : next) {
                StageRow was = directed.get(made.key());
                StageRow st = was == null ? made : made.directed(was.directedTo(), was.directedBy(), was.directedAt(), was.directedReason());
                StageRow x = st;
                if (was == null && "HIERARCHY".equals(st.kind()) && (st.mark() == null || SKIPPED.equals(st.mark()))) {
                    var at = stations.byPermission(Permission.parse(st.permission()).orElse(Permission.APPROVE_HIERARCHY), st.unit());
                    // covered from above only by the requester, who never decides his own request: nobody covers it (ADR-132)
                    boolean nobody = at.empty() || (!selfApprovals.allows(r.unit(), st.kind(), st.finalStage()) && at.via() == ae.mover.access.Stations.Via.INHERITED && asker.containsAll(at.appointed()));
                    x = st.withMark(nobody ? SKIPPED : null);
                    if (nobody && !passedBefore.contains(st.key())) {
                        skippedNow.add(x);
                    }
                }
                resolved.add(x);
            }
            next = resolved;
            for (StageRow st : next) {
                insertStage(id, st);
            }
            HierarchySnapshot snap = HierarchySnapshot.take(hierarchy, r.unit(), now);
            jdbc.sql("""
                    update restationing_request set state = 'UNDER_REVIEW', policy_version = :pv, route_no = :route,
                           route_path = string_to_array(:path, ',')::uuid[], hierarchy_snapshot = cast(:snap as jsonb), returned = null,
                           paused = null, updated_at = :now, version = version + 1, route_version_id = :rv where id = :id""")
                    .param("rv", first ? routes.published(r.purpose()).map(Map.Entry::getKey).orElse(null) : r.routeVersion())
                    .param("pv", pv.version()).param("route", routeNo).param("path", Db.ids(snap.path()))
                    .param("snap", json.write(snapshot(snap))).param("now", Db.ts(now)).param("id", id).update();
            int n = prev == null ? 1 : ((Number) prev.get("n")).intValue() + 1;
            Map<String, Object> view = checkView(res, pv.version());
            jdbc.sql("""
                    insert into restationing_revision(request_id, n, submitted_by, submitted_at, content, changed, reason, invalidated,
                                                      carried, route_no, policy_version, checks)
                    values (:id, :n, :by, :now, cast(:c as jsonb), string_to_array(:changed, ',')::text[], :reason, cast(:inv as jsonb),
                            string_to_array(:carried, ',')::text[], :route, :pv, cast(:checks as jsonb))""")
                    .param("id", id).param("n", n).param("by", ctx.personId()).param("now", Db.ts(now))
                    .param("c", json.write(r.content().stored())).param("changed", String.join(",", RestationingContent.names(changed)))
                    .param("reason", first ? null : reason).param("inv", json.write(invalidated)).param("carried", String.join(",", carried))
                    .param("route", routeNo).param("pv", pv.version()).param("checks", json.write(view)).update();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("policyVersion", pv.version());
            detail.put("purpose", r.purpose());
            detail.put("revision", n);
            detail.put("route", routeNo);
            detail.put("stages", next.size());
            detail.put("changed", RestationingContent.names(changed));
            detail.put("invalidated", invalidated.size());
            detail.put("carried", carried.size());
            detail.put("terrain", view.get("terrain"));
            detail.put("site", siteFacts(r.content()));
            if (res.areaOverMax()) {
                // the area beyond the maximum, sent for the final approver to decide (ADR-087)
                detail.put("areaOverMax", Map.of("areaM2", Math.round(res.siteAreaM2()), "maxM2", Math.round(res.maxFootprintAreaM2())));
            }
            List<RestationingChecks.Near> close = res.near().stream().filter(x -> "WARN".equals(x.level())).toList();
            if (!close.isEmpty()) {
                // inside the warning distance, sent for the final approver to decide (ADR-149)
                detail.put("near", close.stream().map(x -> Map.of("part", x.part(), "name", x.name(), "distanceM", x.distanceM())).toList());
            }
            if (res.needsDistanceException()) {
                // O-17: the written reason of every distance exception, with the submission it belongs to; the final approver
                // decides the excess with the request (ADR-078)
                detail.put("distanceExceptions", r.content().exceptions());
                detail.put("exceedsPolicy", exceeds(view, r.content()));
            }
            audit.recordAs(ctx.actor(), first ? "RESTATIONING_SUBMITTED" : wasPaused ? "RESTATIONING_RECONFIRMED" : "RESTATIONING_RESUBMITTED",
                    "RESTATIONING_REQUEST", id.toString(), number, detail, first ? null : reason);
            if (!first && !wasPaused && r.returned() != null) {
                String backLabel = String.valueOf(r.returned().getOrDefault("stageLabel", ""));
                String what = changesText(prev == null ? null : RestationingContent.fromStored(json.map(prev.get("content").toString())), r.content());
                tellDeciders(id, old, r.returned().get("stage"), "RESTATIONING_CORRECTED", "عُدّل الطلب " + r.number() + " وأُعيد إلى «" + backLabel + "»",
                        what + (reason.isBlank() ? "" : " — ملاحظة مقدم الطلب: " + reason), now);
            }
            // the levels passed for want of an approver follow the sending that built the route (owner, 29 Nov 2026)
            recordSkipped(id, number, n, routeNo, pv.version(), r.unit(), skippedNow, now);
            settle(ctx, id, number, routeNo, now);
        });
    }

    /** V2 D18: decisions resting on a changed fact are taken again; later decided stages wait as CARRIED. */
    private static void reconcile(List<StageRow> old, List<RouteStage> fresh, Set<Fact> changed, int routeNo, List<StageRow> next,
                                  List<Map<String, Object>> invalidated, List<String> carried) {
        Map<String, StageRow> prev = new LinkedHashMap<>();
        old.forEach(o -> prev.put(o.key(), o));
        int reopen = -1;
        for (int i = 0; i < fresh.size(); i++) {
            StageRow p = prev.get(fresh.get(i).key());
            if (hits(fresh.get(i), changed) || p == null || !p.decided()) {
                reopen = i;
                break;
            }
        }
        for (int i = 0; i < fresh.size(); i++) {
            RouteStage s = fresh.get(i);
            StageRow p = prev.get(s.key());
            if (p == null || !p.decided()) {
                next.add(row(s, routeNo, i, null, null, null, null));
            } else if (hits(s, changed)) {
                invalidated.add(decisionOf(p));
                next.add(row(s, routeNo, i, null, null, null, null));
            } else if (reopen >= 0 && i > reopen) {
                carried.add(s.key());
                next.add(row(s, routeNo, i, "CARRIED", p.decidedBy(), p.viaDelegation(), p.decidedAt()));
            } else {
                next.add(row(s, routeNo, i, p.mark(), p.decidedBy(), p.viaDelegation(), p.decidedAt()));
            }
        }
    }

    /**
     * A request corrected after a return goes straight back to the stage that returned it (owner, 29 Nov 2026; ADR-118): every
     * stage decided before it stays decided — carried, whatever changed — a passed level stays passed, and that stage and the
     * ones after it decide. Replaces the carry-over by facts (ADR-046) for a resending after a return.
     */
    private static void straightBack(List<StageRow> old, List<RouteStage> fresh, String backTo, int routeNo, List<StageRow> next,
                                     List<String> carried) {
        Map<String, StageRow> prev = new LinkedHashMap<>();
        old.forEach(o -> prev.put(o.key(), o));
        boolean before = true;
        for (int i = 0; i < fresh.size(); i++) {
            RouteStage s = fresh.get(i);
            if (s.key().equals(backTo)) {
                before = false;
            }
            StageRow p = prev.get(s.key());
            if (before && p != null && p.decided()) {
                carried.add(s.key());
                next.add(row(s, routeNo, i, "CARRIED", p.decidedBy(), p.viaDelegation(), p.decidedAt()));
            } else {
                next.add(row(s, routeNo, i, null, null, null, null));
            }
        }
    }

    /** The refused areas leave the request's content; what the final approval approves is what remains (owner, 29 Nov 2026). */
    private void dropParts(UUID id, RestationingContent c, List<String> refused, Instant now) {
        RestationingContent next = new RestationingContent(c.kind(), c.start(), c.end(), c.scope(), c.occupants(), c.site(),
                refused.contains("PRIMARY") ? null : c.primary(), refused.contains("ALTERNATIVE") ? null : c.alternative(),
                c.exceptions(), c.reason(), c.existingSite(), c.siteInfo());
        jdbc.sql("update restationing_request set content = cast(:c as jsonb), updated_at = :now, version = version + 1 where id = :id")
                .param("c", json.write(next.stored())).param("now", Db.ts(now)).param("id", id).update();
    }

    /** What the requester changed, numbered, in words: the parts of the request whose content differs from the last sending. */
    private String changesText(RestationingContent was, RestationingContent now) {
        List<String> parts = new ArrayList<>();
        if (was == null) {
            return "";
        }
        if (!json.write(was.site() == null ? Map.of() : was.site()).equals(json.write(now.site() == null ? Map.of() : now.site()))) {
            parts.add("الموقع المقترح");
        }
        if (!json.write(was.primary() == null ? Map.of() : was.primary()).equals(json.write(now.primary() == null ? Map.of() : now.primary()))) {
            parts.add("منطقة الانتشار الرئيسية");
        }
        if (!json.write(was.alternative() == null ? Map.of() : was.alternative()).equals(json.write(now.alternative() == null ? Map.of() : now.alternative()))) {
            parts.add("منطقة الانتشار الفرعية");
        }
        if (!java.util.Objects.equals(was.start(), now.start()) || !java.util.Objects.equals(was.end(), now.end()) || !java.util.Objects.equals(was.kind(), now.kind())) {
            parts.add("المدة");
        }
        if (!java.util.Objects.equals(was.scope(), now.scope())) {
            parts.add("الوحدات");
        }
        if (parts.isEmpty()) {
            return "لم تتغير الأشكال";
        }
        StringBuilder out = new StringBuilder("ما عُدّل: ");
        for (int i = 0; i < parts.size(); i++) {
            out.append(i == 0 ? "" : "، ").append(i + 1).append(") ").append(parts.get(i));
        }
        return out.toString();
    }

    /**
     * The people who decided the stages before {@code stageKey} are told (owner, 29 Nov 2026): when the request is returned for
     * changes from a later stage, and what changed when it comes back — it is not theirs to decide again (ADR-118).
     */
    void tellDeciders(UUID requestId, List<StageRow> route, Object stageKey, String kind, String title, String body, Instant now) {
        Set<UUID> people = new java.util.LinkedHashSet<>();
        for (StageRow st : route) {
            if (st.key().equals(stageKey)) {
                break;
            }
            if (st.decided() && st.decidedBy() != null) {
                people.add(st.decidedBy());
            }
        }
        for (UUID person : people) {
            jdbc.sql("""
                    insert into notification(id, person_id, kind, title, body, created_at, link)
                    values (:id, :p, :k, :t, :b, :now, :l)""")
                    .param("id", UUID.randomUUID()).param("p", person).param("k", kind).param("t", title).param("b", body)
                    .param("now", Db.ts(now)).param("l", "#restationing/" + requestId).update();
        }
    }

    private static boolean hits(RouteStage s, Set<Fact> changed) {
        return s.dependsOn().stream().anyMatch(changed::contains);
    }

    // ---- decisions ------------------------------------------------------------------------------------------

    public void decide(AccessContext ctx, UUID id, DecisionInput in, Instant now) {
        boolean byParts = in != null && in.byParts();
        String asked = in == null || in.decision() == null ? "" : in.decision();
        String given = in == null || in.reason() == null ? "" : in.reason().trim();
        if (!byParts && !Set.of("APPROVE", "RETURN", "REJECT").contains(asked)) {
            throw ApiException.validation("القرار اعتماد أو إرجاع أو رفض.");
        }
        if (!byParts && !"APPROVE".equals(asked) && given.length() < 5) {
            throw ApiException.validation("اكتب سبب القرار (5 أحرف على الأقل).");
        }
        // O-10: a drifted hierarchy pauses the request before anyone decides on it (committed on its own)
        if (pauseIfDrifted(id, now)) {
            throw ApiException.validation("الطلب موقوف: " + HierarchyDrift.MESSAGE);
        }
        tx.executeWithoutResult(s -> {
            Req r = lock(id);
            requireVisible(ctx, r);
            if (!"UNDER_REVIEW".equals(r.state())) {
                throw ApiException.validation("PAUSED_HIERARCHY_CHANGED".equals(r.state()) ? "الطلب موقوف: " + HierarchyDrift.MESSAGE
                        : "تغيّر الطلب منذ فتحته، ولم يعد قيد المراجعة.");
            }
            if (in != null && in.version() != null && in.version() != version(id)) {
                throw new ApiException(ErrorCode.STALE_REVISION, "تغيّر الطلب منذ فتحته. راجعه كما هو الآن ثم اتخذ قرارك.", Map.of());
            }
            List<StageRow> route = stages(id, r.routeNo());
            StageRow stage = route.stream().filter(x -> !x.marked()).findFirst().orElseThrow();
            Grant g = requireDecider(ctx, r, stage, route);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("stage", stage.key());
            detail.put("stageLabel", stage.label());
            detail.put("stageKind", stage.kind());
            detail.put("purpose", r.purpose());
            detail.put("route", r.routeNo());
            List<Map<String, Object>> excess = exceeds(r);
            if (stage.finalStage() && !excess.isEmpty()) {
                // the final approver decides the excess with the request (ADR-078): the decision records what it covered
                detail.put("exceedsPolicy", excess);
            }
            // «الاعتماد الجزئي» (ADR-090): the stage decides each part; a part it approved and that is unchanged is kept
            String decision = asked;
            String reason = given;
            List<String> returnedParts = List.of();
            if (byParts) {
                PartReviews.Outcome o = partReviews.apply(id, r.purpose(), r.content(), stage.key(), stage.label(), stage.finalStage(),
                        in.parts(), in.partNotes(), ctx.personId(), ctx.actor().displayName(), now);
                decision = o.decision();
                returnedParts = o.changes();
                detail.put("parts", o.parts());
                if ("RETURN".equals(decision) && reason.length() < 5) {
                    reason = PartReviews.reasonOf(o.changes(), in.partNotes());
                }
                if ("REJECT".equals(decision) && reason.length() < 5) {
                    reason = "رُفضت كل أجزاء الطلب في «" + stage.label() + "»";
                }
                // the final approval refused an area (owner, 29 Nov 2026): it leaves the request, which goes on with the rest;
                // the requester may ask for it alone
                if (!o.rejected().isEmpty() && !"REJECT".equals(decision)) {
                    dropParts(id, r.content(), o.rejected(), now);
                    detail.put("partsRefused", o.rejected());
                    String names = String.join("، ", o.rejected().stream().map(PartReviews.LABEL::get).toList());
                    String why = in.partNotes() == null ? null : o.rejected().stream().map(p -> in.partNotes().get(p))
                            .filter(n -> n != null && !n.isBlank()).findFirst().orElse(null);
                    tellRequester(id, "RESTATIONING_PART_REFUSED", "رُفضت " + names + " في طلبك " + r.number(),
                            stage.label() + (why == null ? "" : ": " + why.trim()) + " — يمكنك طلبها وحدها بطلب جديد.", now);
                }
            }
            if (intersects(humans(ctx.personId()), requesters(r))) {
                // «يُكتب باسمه»: he approved his own request because the unit allows it (ADR-171)
                detail.put("ownRequest", true);
            }
            clearWaiting(id, now);
            switch (decision) {
                case "APPROVE" -> {
                    jdbc.sql("""
                            update restationing_stage set mark = 'APPROVED', decided_by = :by, via_delegation = :via, decided_at = :now
                             where id = :sid and mark is null""")
                            .param("by", ctx.personId()).param("via", g.delegationId()).param("now", Db.ts(now)).param("sid", stage.id()).update();
                    detail.put("satisfies", stage.satisfies().stream().map(m -> m.get("label")).toList());
                    detail.put("viaDelegation", g.delegationId() == null ? null : g.delegationId().toString());
                    audit.record(ctx.actor(), new AuditService.Capacity(g.roleName(), g.orgName(), g.delegationId()),
                            "RESTATIONING_STAGE_APPROVED", "RESTATIONING_REQUEST", id.toString(), r.number(), detail, null, null);
                    touch(id, now);
                    settle(ctx, id, r.number(), r.routeNo(), now);
                }
                case "RETURN" -> {
                    Map<String, Object> ret = new LinkedHashMap<>();
                    ret.put("by", ctx.personId().toString());
                    ret.put("byName", ctx.actor().displayName());
                    ret.put("stage", stage.key());
                    ret.put("stageLabel", stage.label());
                    ret.put("reason", reason);
                    ret.put("at", now.toString());
                    if (!returnedParts.isEmpty()) {
                        ret.put("parts", returnedParts);
                    }
                    jdbc.sql("""
                            update restationing_request set state = 'RETURNED_FOR_CHANGES', returned = cast(:ret as jsonb), updated_at = :now,
                                   version = version + 1 where id = :id""")
                            .param("ret", json.write(ret)).param("now", Db.ts(now)).param("id", id).update();
                    audit.record(ctx.actor(), new AuditService.Capacity(g.roleName(), g.orgName(), g.delegationId()),
                            "RESTATIONING_RETURNED", "RESTATIONING_REQUEST", id.toString(), r.number(), detail, reason, null);
                    tellRequester(id, "RESTATIONING_RETURNED", "أُعيد طلبك " + r.number() + " للتعديل",
                            stage.label() + ": " + reason, now);
                    tellDeciders(id, route, stage.key(), "RESTATIONING_RETURNED_INFO", "أُعيد الطلب " + r.number() + " للتعديل من «" + stage.label() + "»",
                            reason + " — يعود بعد تعديله إلى «" + stage.label() + "» مباشرة، ولا يُطلب منك قرار جديد.", now);
                }
                default -> {
                    jdbc.sql("update restationing_request set state = 'REJECTED', updated_at = :now, version = version + 1 where id = :id")
                            .param("now", Db.ts(now)).param("id", id).update();
                    audit.record(ctx.actor(), new AuditService.Capacity(g.roleName(), g.orgName(), g.delegationId()),
                            "RESTATIONING_REJECTED", "RESTATIONING_REQUEST", id.toString(), r.number(), detail, reason, null);
                    tellRequester(id, "RESTATIONING_REJECTED", "رُفض طلبك " + r.number(), stage.label() + ": " + reason, now);
                }
            }
        });
    }

    /**
     * The grant through which the actor decides this stage, or a refusal. Separation of duties by the human
     * (PersonKeys): never the requester or someone acting on the requester's delegation, and never a human who decided
     * another stage of the current route — which also gives the independence O-03b requires.
     */
    private Grant requireDecider(AccessContext ctx, Req r, StageRow stage, List<StageRow> route) {
        Set<UUID> actor = humans(ctx.personId());
        Set<UUID> requester = requesters(r);
        boolean own = intersects(actor, requester);
        // nobody approves his own request, except where the administrator named the unit (ADR-171)
        if (own && !selfApprovals.allows(r.unit(), stage.kind(), stage.finalStage())) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, "مقدم الطلب لا يقرر مراحل طلبه.", Map.of());
        }
        if (intersects(actor, humans(stage.directedBy()))) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, SeparationOfDuties.DIRECTOR_REFUSAL, Map.of());
        }
        if (!own && intersects(actor, deciders(stage, route))) {
            throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES,
                    "قرر هذا الشخص مرحلة أخرى في الطلب نفسه؛ يقرر «" + stage.label() + "» إنسان آخر.", Map.of());
        }
        Set<UUID> excluded = barred(r, stage, route);
        // his own request is approved with a right he holds himself, and nobody approves it on his behalf
        Set<UUID> notFrom = new HashSet<>(excluded);
        notFrom.addAll(requester);
        Map<UUID, UUID> delegators = delegators(ctx);
        // a stage of an old request routed to an action removed since (an undecided distance-exception stage, ADR-078) has nobody
        Permission p = Permission.parse(stage.permission()).orElseThrow(() -> ApiException.forbidden(
                "مرحلة «" + stage.label() + "» من مسار قديم لم تعد تُقرر؛ يقرر المعتمد النهائي الطلب، أو أعد إرساله."));
        ae.mover.access.Stations.Station station = stage.unit() == null ? null : stations.byPermission(p, stage.at());
        // unit operations and the final approval: the nearest scope covering the requesting unit decides (owner, 16 Nov 2026)
        Set<UUID> nearest = NEAREST_SCOPE.contains(stage.kind()) ? stations.nearestGrants(p, stage.scope(r.unit()), excluded) : null;
        Optional<Grant> g = ctx.grants().stream()
                .filter(x -> x.has(p) && seat(x, stage, r, station, ctx.personId()) && (nearest == null || nearest.contains(x.grantId())))
                .filter(x -> x.delegationId() == null || !own && !notFrom.contains(delegators.get(x.delegationId())))
                .findFirst();
        if (g.isEmpty() || !ctx.canFor(p, stage.scope(r.unit()))) {
            throw ApiException.forbidden("ليس صاحب قرار المرحلة الحالية («" + stage.label() + "»).");
        }
        return g.get();
    }

    /** Who decided another stage of the route and so does not decide this one, except a level the same approver covers. */
    private Set<UUID> deciders(StageRow stage, List<StageRow> route) {
        Set<UUID> others = new HashSet<>();
        // the approver who signed a lower station because it had nobody of its own still signs the next one he covers, and his
        // own, each one its own decision (ADR-058 and ADR-132, as in TNQL)
        route.stream().filter(x -> x.decided() && !x.key().equals(stage.key()) && !inheritedBy(x, stage))
                .forEach(x -> others.addAll(humans(x.decidedBy())));
        return others;
    }

    /** Everyone separation of duties keeps from this stage: the requester, other stages' deciders, and whoever directed it. */
    private Set<UUID> barred(Req r, StageRow stage, List<StageRow> route) {
        Set<UUID> asked = requesters(r);
        Set<UUID> out = new HashSet<>(deciders(stage, route));
        if (selfApprovals.allows(r.unit(), stage.kind(), stage.finalStage())) {
            // there the requester signs each stage whose right he holds, one after the other (ADR-171)
            out.removeAll(asked);
        } else {
            out.addAll(asked);
        }
        out.addAll(humans(stage.directedBy()));
        return out;
    }

    // ---- directing a stage to another unit (ADR-143) ---------------------------------------------------------

    /**
     * The stage a request under review waits at, with who can decide it there now by the decision's own rules, for «إدارة
     * الطلبات»; empty in any other state.
     */
    public Optional<StepStatus> openStep(UUID id) {
        Req r = load(id).orElseThrow(ApiException::notFound);
        if (!"UNDER_REVIEW".equals(r.state())) {
            return Optional.empty();
        }
        List<StageRow> route = stages(id, r.routeNo());
        return route.stream().filter(x -> !x.marked()).findFirst().map(x -> stepStatus(r, x, route));
    }

    /** The same stage as it would be at {@code unit}, directed there by {@code by}. */
    public StepStatus previewStep(UUID id, UUID unit, UUID by, Instant now) {
        Req r = load(id).orElseThrow(ApiException::notFound);
        List<StageRow> route = stages(id, r.routeNo());
        return stepStatus(r, waitingStage(r, route).directed(unit, by, now, null), route);
    }

    private static StageRow waitingStage(Req r, List<StageRow> route) {
        if (!"UNDER_REVIEW".equals(r.state())) {
            throw ApiException.validation(switch (r.state()) {
                case "PAUSED_HIERARCHY_CHANGED" -> "الطلب موقوف: " + HierarchyDrift.MESSAGE;
                case "RETURNED_FOR_CHANGES" -> "الطلب عند مقدمه للتعديل؛ لا يُوجّه حتى يعيد إرساله.";
                default -> "الطلب لم يعد قيد المراجعة، فلا يُوجّه.";
            });
        }
        return route.stream().filter(x -> !x.marked()).findFirst().orElseThrow();
    }

    private StepStatus stepStatus(Req r, StageRow x, List<StageRow> route) {
        Set<UUID> people = new java.util.LinkedHashSet<>();
        String problem = null;
        Optional<Permission> p = Permission.parse(x.permission());
        if (p.isEmpty()) {
            problem = StepStatus.OLD_ROUTE;
        } else {
            Set<UUID> barred = barred(r, x, route);
            boolean held;
            if (x.unit() != null) {
                var station = stations.byPermission(p.get(), x.at());
                people.addAll(station.people());
                people.removeAll(barred);
                held = !station.people().isEmpty();
                problem = station.away() ? StepStatus.ALL_AWAY : null;
            } else {
                people.addAll(stations.nearestPeople(p.get(), x.scope(r.unit()), barred));
                held = !people.isEmpty() || !stations.nearestPeople(p.get(), x.scope(r.unit())).isEmpty();
            }
            if (people.isEmpty() && problem == null) {
                problem = held ? StepStatus.ONLY_BARRED : StepStatus.NO_HOLDER;
            }
        }
        UUID home = x.unit() != null ? x.unit() : r.unit();
        String capacity = switch (x.kind()) {
            case "UNIT_OPERATIONS" -> "اعتماد عمليات الوحدة";
            case "FINAL" -> "الاعتماد النهائي للتمركز";
            default -> "اعتماد السلسلة الهرمية";
        };
        return new StepStatus(x.id(), stageLabel(x), capacity, x.at(), x.directedTo() != null, home,
                Instant.parse(waitingSince(r, route)), List.copyOf(people), problem);
    }

    /**
     * The system administrator directs the waiting stage to a unit (null: back to where it was): the approvers of that unit decide
     * it, the rest of the route stays. Refused for whoever made the request and when nobody at that unit could decide it.
     */
    public void direct(AccessContext ctx, UUID id, UUID stageId, UUID unit, String reason, Instant now) {
        if (pauseIfDrifted(id, now)) {
            throw ApiException.validation("الطلب موقوف: " + HierarchyDrift.MESSAGE);
        }
        tx.executeWithoutResult(s -> {
            Req r = lock(id);
            if (intersects(humans(ctx.personId()), requesters(r))) {
                throw new ApiException(ErrorCode.SEPARATION_OF_DUTIES, StepStatus.OWN_REQUEST, Map.of());
            }
            List<StageRow> route = stages(id, r.routeNo());
            StageRow stage = waitingStage(r, route);
            if (stageId != null && !stageId.equals(stage.id())) {
                throw ApiException.validation("تغيّر الطلب منذ فتحته، ولم تعد هذه الخطوة مفتوحة؛ حدّث الصفحة.");
            }
            UUID home = stage.unit() != null ? stage.unit() : r.unit();
            boolean back = unit == null || unit.equals(home);
            if (back ? stage.directedTo() == null : unit.equals(stage.directedTo())) {
                throw ApiException.validation(StepStatus.ALREADY_THERE);
            }
            StepStatus at = back ? null : stepStatus(r, stage.directed(unit, ctx.personId(), now, reason), route);
            if (at != null && at.people().isEmpty()) {
                throw ApiException.validation(at.problemText());
            }
            jdbc.sql("""
                    update restationing_stage set directed_to = :to, directed_by = :by, directed_at = :at, directed_reason = :r
                     where id = :id and mark is null""")
                    .param("to", back ? null : unit).param("by", back ? null : ctx.personId()).param("at", back ? null : Db.ts(now))
                    .param("r", back ? null : reason).param("id", stage.id()).update();
            touch(id, now);
            UUID to = back ? home : unit;
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("stage", stage.key());
            detail.put("stageLabel", stage.label());
            detail.put("route", r.routeNo());
            detail.put("from", stage.scope(r.unit()).toString());
            detail.put("fromName", ref(stage.scope(r.unit())).get("name"));
            detail.put("to", to.toString());
            detail.put("toName", ref(to).get("name"));
            audit.recordAs(ctx.actor(), "RESTATIONING_DIRECTED", "RESTATIONING_REQUEST", id.toString(), r.number(), detail, reason);
            if (back) {
                return;
            }
            for (UUID person : at.people()) {
                jdbc.sql("""
                        insert into notification(id, person_id, kind, title, body, created_at, link)
                        values (:id, :p, 'RESTATIONING_DIRECTED', :t, :b, :now, :l)""")
                        .param("id", UUID.randomUUID()).param("p", person).param("t", "وُجّه الطلب " + r.number() + " إلى جهتك")
                        .param("b", "بانتظار قرار جهتك «" + ref(unit).get("name") + "»: " + reason).param("now", Db.ts(now))
                        .param("l", "#restationing/" + id).update();
            }
            tellRequester(id, "RESTATIONING_DIRECTED_INFO", "وُجّه طلبك " + r.number() + " إلى «" + ref(unit).get("name") + "»",
                    "ينتظر الآن قرار هذه الجهة: " + reason, now);
        });
    }

    /** Stages with no unit of their own decided by the nearest scope covering the requesting unit (owner, 16 Nov 2026). */
    private static final Set<String> NEAREST_SCOPE = Set.of("UNIT_OPERATIONS", "FINAL");

    /**
     * A hierarchy or cross-branch stage is the stage unit's own approver seat — or, when the unit has no approver of its own,
     * the seat of the nearest unit above it whose approver's grant covers its branch (ADR-058, TNQL's inherited station). The
     * exception acts for the requesting unit.
     */
    private static boolean seat(Grant g, StageRow stage, Req r, ae.mover.access.Stations.Station station, UUID actor) {
        if (stage.unit() != null) {
            if (g.isAll() || station == null || !station.people().contains(actor)) {
                return false;
            }
            boolean inherited = station.via() == ae.mover.access.Stations.Via.INHERITED;
            UUID at = inherited ? station.from() : stage.at();
            return at.equals(g.orgId()) || g.targets().stream().anyMatch(t -> ae.mover.access.GrantTarget.ORGANIZATION.equals(t.kind())
                    && (t.id().equals(at) || (!inherited && t.reached().contains(at))));
        }
        return g.actsFor(stage.scope(r.unit()));
    }

    /**
     * Whether {@code earlier} is a lower hierarchy station that had no approver of its own and was covered from the unit that
     * decides {@code stage}: {@code stage}'s own unit, or the same unit above covering both. Without the second, an approver
     * covering two empty levels in a row was refused at the second and the request stopped there (ADR-132).
     */
    private boolean inheritedBy(StageRow earlier, StageRow stage) {
        if (!"HIERARCHY".equals(earlier.kind()) || !"HIERARCHY".equals(stage.kind()) || earlier.unit() == null || stage.unit() == null) {
            return false;
        }
        // a level directed to the unit that decides this one too: the same approver signs both (ADR-143)
        if (earlier.at().equals(stage.at())) {
            return true;
        }
        var st = stations.byPermission(Permission.parse(earlier.permission()).orElse(Permission.APPROVE_HIERARCHY), earlier.at());
        if (st.via() != ae.mover.access.Stations.Via.INHERITED) {
            return false;
        }
        if (stage.at().equals(st.from())) {
            return true;
        }
        var next = stations.byPermission(Permission.parse(stage.permission()).orElse(Permission.APPROVE_HIERARCHY), stage.at());
        return next.via() == ae.mover.access.Stations.Via.INHERITED && st.from().equals(next.from());
    }

    /**
     * Whoever can decide the stage the request waits at now is told, as in «تنقل» (owner, 31 Dec 2026; ADR-172): before, the request
     * only appeared in their list. The notice of the stage before is no longer waiting for anybody.
     */
    private void tellWaiting(UUID id, List<StageRow> route, Instant now) {
        clearWaiting(id, now);
        Req r = load(id).orElseThrow();
        StageRow stage = route.stream().filter(x -> !x.marked()).findFirst().orElseThrow();
        String unit = String.valueOf(ref(r.unit()).get("name"));
        for (UUID person : stepStatus(r, stage, route).people()) {
            jdbc.sql("""
                    insert into notification(id, person_id, kind, title, body, created_at, link)
                    values (:id, :p, 'RESTATIONING_WAITING', :t, :b, :now, :l)""")
                    .param("id", UUID.randomUUID()).param("p", person).param("t", "طلب بانتظار اعتمادك: " + r.number())
                    .param("b", requestName(r) + " لوحدة «" + unit + "» عندك الآن في «" + stageLabel(stage) + "».")
                    .param("now", Db.ts(now)).param("l", "#restationing/" + id).update();
        }
    }

    /** A notice that a request waits for a decision is done with once it is decided, returned or cancelled. */
    void clearWaiting(UUID id, Instant now) {
        jdbc.sql("update notification set read_at = :now where link = :l and kind = 'RESTATIONING_WAITING' and read_at is null")
                .param("now", Db.ts(now)).param("l", "#restationing/" + id).update();
    }

    private static String requestName(Req r) {
        return switch (r.purpose() == null ? RestationingChecks.RESTATIONING : r.purpose()) {
            case RestationingChecks.DEPLOYMENT_AREAS -> "طلب مناطق انتشار";
            case RestationingChecks.INITIAL_STATIONING -> "طلب تمركز مبدئي";
            case RestationingChecks.SITE_REGISTRATION -> "طلب اعتماد موقع";
            default -> "طلب إعادة تمركز";
        };
    }

    private void settle(AccessContext ctx, UUID id, String number, int routeNo, Instant now) {
        List<StageRow> route = stages(id, routeNo);
        if (route.stream().anyMatch(x -> !x.marked())) {
            tellWaiting(id, route, now);
            return;
        }
        UUID last = route.stream().filter(x -> "APPROVED".equals(x.mark())).reduce((a, b) -> b).map(StageRow::decidedBy).orElse(null);
        jdbc.sql("""
                update restationing_request set state = 'APPROVED_NOT_ACTIVATED', final_approver_id = :fa, updated_at = :now,
                       version = version + 1 where id = :id""")
                .param("fa", last).param("now", Db.ts(now)).param("id", id).update();
        tellRequester(id, "RESTATIONING_APPROVED", "اعتُمد طلبك " + number, "اكتملت اعتمادات الطلب وفُعّل.", now);
        audit.recordAs(ctx.actor(), "RESTATIONING_FINAL_APPROVAL", "RESTATIONING_REQUEST", id.toString(), number,
                Map.of("finalApprover", last == null ? "" : last.toString(), "nextStep", "تفعيل مباشر ضمن الاعتماد (ADR-095)"), null);
        // Owner, 21 Nov 2026 (ADR-095): activation is part of final approval — no separate human «مفعل التمركز». Inside this
        // same transaction the server runs the same checks a standalone activation used to apply (every unit visible,
        // geography re-check, atomic conflict prevention) and records the activated stationing. The units informed afterwards
        // are read from the requesting unit's configured FYI target list, not from a per-request human choice.
        Req r = lock(id);
        if (r.extension()) {
            applyApprovedExtensionDecision(ctx, r, now);
        } else {
            applyApprovedDecision(ctx, r, now);
        }
    }

    // ---- hierarchy drift ------------------------------------------------------------------------------------

    /**
     * O-10 / O-16: pauses a request in review or approved-not-activated whose requesting unit's hierarchy differs from
     * its submission snapshot. Its own transaction; true when the request is (now) paused.
     */
    public boolean pauseIfDrifted(UUID id, Instant now) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            Req r = lock(id);
            if ("PAUSED_HIERARCHY_CHANGED".equals(r.state())) {
                return true;
            }
            if (!RestationingState.valueOf(r.state()).pausesOnHierarchyChange() || r.snapshot() == null) {
                return false;
            }
            HierarchyDrift.Drift d = HierarchyDrift.detect(r.snapshot(), hierarchy);
            if (!d.drifted()) {
                return false;
            }
            Map<String, Object> paused = new LinkedHashMap<>();
            paused.put("at", now.toString());
            paused.put("reason", HierarchyDrift.MESSAGE);
            paused.put("from", r.state());
            paused.put("submittedPath", d.submitted().stream().map(UUID::toString).toList());
            paused.put("currentPath", d.current().stream().map(UUID::toString).toList());
            jdbc.sql("""
                    update restationing_request set state = 'PAUSED_HIERARCHY_CHANGED', paused = cast(:p as jsonb), updated_at = :now,
                           version = version + 1 where id = :id""")
                    .param("p", json.write(paused)).param("now", Db.ts(now)).param("id", id).update();
            audit.system("RESTATIONING_PAUSED", "RESTATIONING_REQUEST", id.toString(), r.number(), paused);
            return true;
        }));
    }

    /** Pauses every drifted request (after each HR publication and periodically). Returns how many were paused. */
    public int pauseDrifted(Instant now) {
        List<UUID> ids = jdbc.sql("select id from restationing_request where state in ('UNDER_REVIEW', 'APPROVED_NOT_ACTIVATED')")
                .query(UUID.class).list();
        int n = 0;
        for (UUID id : ids) {
            if (pauseIfDrifted(id, now)) {
                n++;
            }
        }
        return n;
    }

    // ---- activation -----------------------------------------------------------------------------------------

    /**
     * Owner, 21 Nov 2026 (ADR-095): activation is part of final approval. This endpoint is kept as an idempotent no-op so a
     * client that still calls it (or retries a final approval) receives the same request back without side effects. It never
     * progresses a request on its own — the state transition happens in {@link #settle}.
     */
    public void activate(AccessContext ctx, UUID id, ReasonInput in, Instant now) {
        Req r = load(id).orElseThrow(ApiException::notFound);
        requireVisible(ctx, r);
        if ("APPROVED_NOT_ACTIVATED".equals(r.state())) {
            throw ApiException.validation("التفعيل يتم تلقائياً مع الاعتماد النهائي (ADR-095)؛ أعد تحميل الطلب.");
        }
    }

    /**
     * ADR-095 D1: the final-approval body for a non-extension request. Invoked inside {@link #settle} in the same transaction
     * as the final approver's decision and never exposed as its own endpoint — no separation-of-duties guard, no FYI gate.
     * The units informed are read afterwards from «الجهات الرئيسية للعلم» ({@code fyi_main_command}, ADR-095 B2, one
     * source since V69 — {@link #autoFyi}).
     */
    void applyApprovedDecision(AccessContext ctx, Req r, Instant now) {
        UUID id = r.id();
        Optional<String> refusal = HierarchyDrift.activationRefusal(RestationingState.valueOf(r.state()), r.snapshot(), hierarchy);
        if (refusal.isPresent()) {
            throw ApiException.validation(refusal.get());
        }
        RestationingContent c = r.content();
        // atomic conflict prevention: activations are serialised and the geography is checked again now
        jdbc.sql("select pg_advisory_xact_lock(hashtext('tmrkz.restationing.activation'))").query().singleRow();
        if (!RestationingChecks.RESTATIONING.equals(r.purpose())) {
            activatePurpose(ctx, r, null, now);
            autoFyi(ctx, r, now);
            return;
        }
        String siteGeo = json.write(c.site().geometry());
        List<String> taken = new ArrayList<>(checks.occupiedIntersecting(siteGeo, c.scope(), now));
        for (Map<String, Object> area : areas(c)) {
            taken.addAll(checks.takenForArea(json.write(area), c.scope(), now));
        }
        if (!taken.isEmpty()) {
            throw ApiException.validation("تغيّر إشغال الأرض منذ الاعتماد: " + String.join("، ", new java.util.LinkedHashSet<>(taken))
                    + " — لا يُفعّل الطلب.");
        }
        Instant from = c.temporary() && c.start().isAfter(now) ? c.start() : now;
        if (c.temporary() && !c.end().isAfter(from)) {
            throw ApiException.validation("انتهت مدة التمركز المؤقت قبل التفعيل.");
        }
        UUID site = registerSite(ctx, r, siteGeo, now);
        String sourceVersion = "policy-" + r.policyVersion() + "/rev-" + revisions(id);
        String ref = "restationing:" + r.number();
        Map<UUID, UUID> records = new LinkedHashMap<>();
        try {
            for (UUID unit : c.scope()) {
                UUID record = UUID.randomUUID();
                records.put(unit, record);
                if (c.temporary()) {
                    UUID base = checks.permanentSite(unit, now);
                    if (base == null) {
                        throw ApiException.validation("لا تمركز دائم حالياً لإحدى الوحدات؛ لا يُحفظ أصل للمؤقت.");
                    }
                    jdbc.sql("""
                            insert into org_stationing(id, organization_id, site_id, kind, base_id, valid_from, planned_end, origin,
                                                       request_id, reason, reference, recorded_by, recorded_at)
                            values (:id, :org, :site, 'TEMPORARY', :base, :from, :end, 'REQUEST', :req, :reason, :ref, :by, :now)""")
                            .param("id", record).param("org", unit).param("site", site).param("base", base)
                            .param("from", Db.ts(from)).param("end", Db.ts(c.end())).param("req", id).param("reason", c.reason().trim())
                            .param("ref", r.number()).param("by", ctx.personId()).param("now", Db.ts(now)).update();
                    outbox.enqueue(from.isAfter(now) ? StationingEvent.Type.TEMPORARY_STATIONING_SCHEDULED
                            : StationingEvent.Type.TEMPORARY_STATIONING_STARTED, unit, site, from, now, sourceVersion, ref);
                } else {
                    retireUnitAreas(unit, now);
                    jdbc.sql("""
                            update org_stationing set valid_to = :now, end_reason = 'SUPERSEDED', ended_by = :by, ended_at = :now
                             where organization_id = :org and valid_to is null and valid_from <= :now""")
                            .param("now", Db.ts(now)).param("by", ctx.personId()).param("org", unit).update();
                    // a temporary scheduled for later never starts after a permanent move
                    jdbc.sql("""
                            update org_stationing set valid_to = valid_from, end_reason = 'CANCELLED', ended_by = :by, ended_at = :now
                             where organization_id = :org and valid_to is null and valid_from > :now""")
                            .param("now", Db.ts(now)).param("by", ctx.personId()).param("org", unit).update();
                    jdbc.sql("""
                            insert into org_stationing(id, organization_id, site_id, kind, valid_from, origin, request_id, reason,
                                                       reference, recorded_by, recorded_at)
                            values (:id, :org, :site, 'PERMANENT', :now, 'REQUEST', :req, :reason, :ref, :by, :now)""")
                            .param("id", record).param("org", unit).param("site", site).param("now", Db.ts(now))
                            .param("req", id).param("reason", c.reason().trim()).param("ref", r.number()).param("by", ctx.personId())
                            .update();
                    outbox.enqueue(StationingEvent.Type.STATIONING_ACTIVATED, unit, site, now, now, sourceVersion, ref);
                }
            }
        } catch (DataAccessException e) {
            if (Db.isExclusionViolation(e)) {
                throw ApiException.validation("يتداخل التفعيل مع تمركز مسجل لإحدى الوحدات في الفترة نفسها.");
            }
            throw e;
        }
        Instant stationedFrom = from;
        records.forEach((unit, record) -> insertAreas(r, unit, record, site, stationedFrom));
        land.getObject().settled(site, c.scope(), id, siteGeo, ctx.personId(), now);
        String state = !c.temporary() ? "ACTIVATED_PERMANENT" : from.isAfter(now) ? "TEMPORARY_SCHEDULED" : "ACTIVE_TEMPORARY";
        jdbc.sql("""
                update restationing_request set state = :st, activated_by = :by, activated_at = :now, site_id = :site, updated_at = :now,
                       version = version + 1 where id = :id""")
                .param("st", state).param("by", ctx.personId()).param("now", Db.ts(now)).param("site", site).param("id", id).update();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("state", state);
        detail.put("siteId", site.toString());
        detail.put("units", c.scope().size());
        detail.put("from", from.toString());
        detail.put("siteLinks", "لم تتغير روابط المواقع ولا المسؤولية عن المرافق (O-14)");
        detail.put("activation", "تلقائي ضمن الاعتماد النهائي (ADR-095)");
        audit.recordAs(ctx.actor(), "RESTATIONING_ACTIVATED", "RESTATIONING_REQUEST", id.toString(), r.number(), detail, null);
        placeInfo.noticeStationed(c.scope(), site, r.number()); // for information: who is now here, and their main unit (ADR-042)
        autoFyi(ctx, r, now);
    }

    /** The deployment areas of a request for one unit, on that unit's stationing record (ADR-045): another unit's stay as they are. */
    private void insertAreas(Req r, UUID unit, UUID stationing, UUID site, Instant from) {
        for (String role : List.of("PRIMARY", "ALTERNATIVE")) {
            Map<String, Object> area = "PRIMARY".equals(role) ? r.content().primary() : r.content().alternative();
            if (area != null) {
                jdbc.sql("""
                        insert into deployment_area(id, request_id, site_id, role, geom, state, valid_from, organization_id, stationing_id)
                        values (:id, :req, :site, :role, ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), 'ACTIVE', :from, :org, :st)""")
                        .param("id", UUID.randomUUID()).param("req", r.id()).param("site", site).param("role", role)
                        .param("g", json.write(area)).param("from", Db.ts(from)).param("org", unit).param("st", stationing).update();
            }
        }
    }

    /** A permanent move leaves the unit's areas behind with the site: they retire with the record they belong to. */
    private void retireUnitAreas(UUID unit, Instant now) {
        jdbc.sql("""
                update deployment_area a set state = 'RETIRED', valid_to = greatest(:now, a.valid_from)
                  from org_stationing s
                 where s.id = a.stationing_id and a.organization_id = :org and a.state = 'ACTIVE' and s.kind = 'PERMANENT'""")
                .param("now", Db.ts(now)).param("org", unit).update();
    }

    /**
     * Activation of the other purposes (ADR-045). Whatever was approved is checked against the register again now: a unit
     * that was stationed meanwhile, or a site registered meanwhile, refuses rather than overwrites. Nothing in Oracle's
     * hierarchy changes, no unit moves unless it was named, and a site link never becomes stationing.
     */
    private void activatePurpose(AccessContext ctx, Req r, ReasonInput in, Instant now) {
        RestationingContent c = r.content();
        UUID id = r.id();
        String ref = "restationing:" + r.number();
        String sourceVersion = "policy-" + r.policyVersion() + "/rev-" + revisions(id);
        UUID site;
        String action;
        Map<String, Object> detail = new LinkedHashMap<>();
        for (Map<String, Object> area : areas(c)) {
            List<String> taken = checks.takenForArea(json.write(area), c.scope(), now);
            if (!taken.isEmpty()) {
                throw ApiException.validation("تغيّر إشغال الأرض منذ الاعتماد: " + String.join("، ", taken) + " — لا يُفعّل الطلب.");
            }
        }
        switch (r.purpose()) {
            case RestationingChecks.INITIAL_STATIONING -> {
                if (!checks.currentSites(c.scope(), now).isEmpty()) {
                    throw ApiException.validation("صار لإحدى الوحدات تمركز حالي منذ الاعتماد؛ لا يُفعّل الطلب.");
                }
                site = c.existingSite();
                if (checks.siteGeoJson(site) == null) {
                    throw ApiException.validation("لم يعد الموقع المختار نشطاً؛ لا يُفعّل الطلب.");
                }
                for (UUID unit : c.scope()) {
                    UUID record = UUID.randomUUID();
                    jdbc.sql("""
                            insert into org_stationing(id, organization_id, site_id, kind, valid_from, origin, request_id, reason,
                                                       reference, recorded_by, recorded_at)
                            values (:id, :org, :site, 'PERMANENT', :now, 'REQUEST', :req, :reason, :ref, :by, :now)""")
                            .param("id", record).param("org", unit).param("site", site).param("now", Db.ts(now))
                            .param("req", id).param("reason", c.reason().trim()).param("ref", r.number()).param("by", ctx.personId()).update();
                    outbox.enqueue(StationingEvent.Type.STATIONING_ACTIVATED, unit, site, now, now, sourceVersion, ref);
                    insertAreas(r, unit, record, site, now);
                }
                placeInfo.noticeStationed(c.scope(), site, r.number());
                action = "INITIAL_STATIONING_ACTIVATED";
            }
            case RestationingChecks.DEPLOYMENT_AREAS -> {
                UUID unit = c.scope().get(0);
                UUID record = checks.effectiveStationing(unit, now);
                site = record == null ? null : checks.currentSites(List.of(unit), now).get(unit);
                if (record == null) {
                    throw ApiException.validation("لم يعد للوحدة تمركز حالي؛ لا يُفعّل الطلب.");
                }
                // a unit may hold one area and ask for the other alone (owner, 29 Nov 2026): refused only when an area this
                // request brings is already in force
                java.util.Set<String> active = checks.activeAreaRoles(unit, now);
                if ((c.primary() != null && active.contains("PRIMARY")) || (c.alternative() != null && active.contains("ALTERNATIVE"))) {
                    throw ApiException.validation("صارت للوحدة منطقة انتشار نافذة من النوع نفسه منذ الاعتماد؛ لا يُفعّل الطلب.");
                }
                insertAreas(r, unit, record, site, now);
                detail.put("unit", unit.toString());
                detail.put("stationing", record.toString());
                action = "DEPLOYMENT_AREAS_ACTIVATED";
            }
            case RestationingChecks.SITE_REGISTRATION -> {
                String geo = json.write(c.site().geometry());
                List<String> duplicates = checks.overlappingSites(geo, c.siteInfo().parentId());
                if (!duplicates.isEmpty()) {
                    throw ApiException.validation("سُجل موقع يتداخل معه منذ الاعتماد: " + String.join("، ", duplicates) + " — لا يُسجَّل مرة أخرى.");
                }
                site = registerSite(ctx, r, geo, now);
                action = "SITE_REGISTERED";
            }
            default -> throw ApiException.validation("نوع طلب غير معروف.");
        }
        jdbc.sql("""
                update restationing_request set state = 'ACTIVATED_PERMANENT', activated_by = :by, activated_at = :now, site_id = :site, updated_at = :now,
                       version = version + 1 where id = :id""")
                .param("by", ctx.personId()).param("now", Db.ts(now)).param("site", site).param("id", id).update();
        detail.put("purpose", r.purpose());
        detail.put("siteId", site.toString());
        detail.put("units", c.scope().size());
        audit.recordAs(ctx.actor(), action, "RESTATIONING_REQUEST", id.toString(), r.number(), detail, in == null ? null : in.reason());
    }

    // ---- FYI distribution (ADR-095 unit configuration) ---------------------------------------------------------

    /**
     * Owner, 21 Nov 2026 (ADR-095 B2): the units informed after final approval are one organisation-wide flat list,
     * «الجهات الرئيسية للعلم». Since V69 (owner brief 25 Nov 2026, item 5) it is read from the one table the screen of that
     * name writes, {@code fyi_main_command}, through {@link FyiMainCommands} — the same reader the requests' FYI uses; the
     * V64 table {@code fyi_designation}, which nothing wrote, is superseded. The effective FYI set is every chosen unit plus
     * (when chosen with «وما دونها») its active descendant units at the moment of distribution.
     * {@link #applyApprovedDecision} and {@link #applyApprovedExtensionDecision} call this inside the same transaction
     * as the activation, so the recipients are written atomically with the stationing.
     */
    /**
     * A request approved while «الجهات الرئيسية للعلم» named no unit is sent «للعلم» once units are named (owner, 29 Nov 2026):
     * by the access manager over everything, once, recorded as the distribution at final approval is.
     */
    public void fyiAgain(AccessContext ctx, UUID id, Instant now) {
        if (!ctx.canEverywhere(Permission.MANAGE_ACCESS)) {
            throw ApiException.forbidden("يرسل الطلب للعلم مسؤول الصلاحيات العام فقط.");
        }
        tx.executeWithoutResult(s -> {
            Req r = lock(id);
            if (!APPROVED_STATES.contains(r.state())) {
                throw ApiException.validation("يُرسل الطلب للعلم بعد اعتماده النهائي فقط.");
            }
            long sent = jdbc.sql("select count(*) from restationing_fyi where request_id = :id").param("id", id).query(Long.class).single();
            if (sent > 0) {
                throw ApiException.validation("وُزّع هذا الطلب للعلم من قبل.");
            }
            if (FyiMainCommands.effectiveUnits(jdbc).isEmpty()) {
                throw ApiException.validation("حدد «الجهات الرئيسية للعلم» أولاً.");
            }
            autoFyi(ctx, r, now);
        });
    }

    /** An information copy in words: which request, for which unit, that it was finally approved, and that it asks nothing. */
    private String fyiText(Req r) {
        return requestName(r) + " لـ «" + ref(r.unit()).get("name") + "» اعتُمد نهائياً وفُعّل — للاطلاع فقط، لا يُطلب منك قرار.";
    }

    static final Set<String> APPROVED_STATES = Set.of("APPROVED_NOT_ACTIVATED", "ACTIVATED_PERMANENT", "TEMPORARY_SCHEDULED",
            "ACTIVE_TEMPORARY", "TEMPORARY_RETURNED", "EXTENSION_ACTIVATED", "START_HELD_PENDING_CANCELLATION");

    void autoFyi(AccessContext ctx, Req r, Instant now) {
        List<UUID> units = FyiMainCommands.effectiveUnits(jdbc);
        if (units.isEmpty()) {
            jdbc.sql("""
                    update restationing_request set fyi_done_at = :now, fyi_done_by = :by, fyi_note = :note,
                           updated_at = :now, version = version + 1 where id = :id""")
                    .param("now", Db.ts(now)).param("by", ctx.personId())
                    .param("note", "لا جهات محددة في «الجهات الرئيسية للعلم» (ADR-095).").param("id", r.id()).update();
            return;
        }
        for (UUID unit : units) {
            jdbc.sql("""
                    insert into restationing_fyi(request_id, organization_id, selected_by, selected_at)
                    values (:r, :o, :by, :now)
                    on conflict (request_id, organization_id) do update
                       set selected_by = :by, selected_at = :now, ended_at = null, ended_by = null, end_reason = null
                     where restationing_fyi.ended_at is not null""")
                    .param("r", r.id()).param("o", unit).param("by", ctx.personId()).param("now", Db.ts(now)).update();
        }
        List<UUID> recipients = jdbc.sql("""
                select distinct a.person_id from (select person_id, organization_id from affiliation where valid_to is null
                  union select person_id, organization_id from unit_member where ended_at is null) a
                 where a.organization_id = any(string_to_array(:u, ',')::uuid[])""")
                .param("u", Db.ids(units)).query(UUID.class).list();
        // what they need to know, in words, and the request one click away (owner, 29 Nov 2026)
        String what = fyiText(r);
        for (UUID person : recipients) {
            jdbc.sql("""
                    insert into notification(id, person_id, kind, title, body, created_at, link)
                    values (:id, :p, 'INFO_COPY', :t, :b, :now, :l)""")
                    .param("id", UUID.randomUUID()).param("p", person).param("t", "للعلم: الطلب " + r.number())
                    .param("b", what).param("now", Db.ts(now)).param("l", "#restationing/" + r.id()).update();
        }
        jdbc.sql("""
                update restationing_request set fyi_done_at = :now, fyi_done_by = :by, fyi_note = :note,
                       updated_at = :now, version = version + 1 where id = :id""")
                .param("now", Db.ts(now)).param("by", ctx.personId())
                .param("note", "موزّع تلقائياً على «الجهات الرئيسية للعلم» (ADR-095).").param("id", r.id()).update();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("units", units.stream().map(UUID::toString).toList());
        detail.put("recipients", recipients.stream().map(UUID::toString).toList());
        detail.put("access", "قراءة هذا الطلب فقط");
        detail.put("purpose", r.purpose());
        detail.put("source", "fyi_main_command «الجهات الرئيسية للعلم» (V69)");
        audit.recordAs(ctx.actor(), "RESTATIONING_FYI_DISTRIBUTED", "RESTATIONING_REQUEST", r.id().toString(), r.number(), detail, null);
    }

    /**
     * Whether this person may read this one request because the unit they belong to now was chosen for information (ADR-045).
     * Only that unit: no parent, child or sibling inherits it. It ends when a holder ends it, when the person leaves the unit in
     * HR, and when the request is cancelled before activation or lapses, because nothing is left to be informed of.
     */
    boolean fyiReader(AccessContext ctx, UUID request) {
        return ctx.remember("restationing-fyi:" + request, () -> jdbc.sql("""
                select count(*) from restationing_fyi f join restationing_request q on q.id = f.request_id
                 where f.request_id = :r and f.ended_at is null and q.state not in ('CANCELLED_BEFORE_ACTIVATION', 'LAPSED_NOT_ACTIVATED')
                   and f.organization_id in (select a.organization_id from affiliation a where a.person_id = :p and a.valid_to is null
                       union select um.organization_id from unit_member um where um.person_id = :p and um.ended_at is null)""")
                .param("r", request).param("p", ctx.personId()).query(Long.class).single() > 0);
    }

    /**
     * D10 (ADR-095): an approved extension opens the following validity period of its temporary stationing within the same
     * transaction as the final approval. The open temporary record ends at the current effective end (SUPERSEDED) and a
     * following record runs to the new end; no earlier date is edited. No separate activator and no FYI gate since ADR-095.
     */
    void applyApprovedExtensionDecision(AccessContext ctx, Req e, Instant now) {
        UUID id = e.id();
        Req parent = lock(e.parentId());
        Instant end = effectiveEnd(parent.id());
        if (!Set.of("TEMPORARY_SCHEDULED", "ACTIVE_TEMPORARY").contains(parent.state()) || end == null || !end.isAfter(now)) {
            throw ApiException.validation("التمركز المؤقت " + parent.number() + " لم يعد مجدولاً أو نافذاً؛ لا يُفعَّل التمديد.");
        }
        if (!e.content().end().isAfter(end)) {
            throw ApiException.validation("نهاية التمديد ليست بعد النهاية الفعالة الحالية.");
        }
        String ref = "restationing:" + e.number();
        List<Map<String, Object>> open = jdbc.sql("""
                update org_stationing set valid_to = planned_end, end_reason = 'SUPERSEDED', ended_by = :by, ended_at = :now
                 where request_id = any(string_to_array(:chain, ',')::uuid[]) and kind = 'TEMPORARY' and valid_to is null
                returning id, organization_id, site_id, base_id, planned_end""")
                .param("by", ctx.personId()).param("now", Db.ts(now)).param("chain", Db.ids(chain(parent.id()))).query().listOfRows();
        for (Map<String, Object> o : open) {
            Instant from = Db.toInstant(o.get("planned_end"));
            UUID following = UUID.randomUUID();
            jdbc.sql("""
                    insert into org_stationing(id, organization_id, site_id, kind, base_id, valid_from, planned_end, origin,
                                               request_id, reason, reference, recorded_by, recorded_at)
                    values (:id, :org, :site, 'TEMPORARY', :base, :from, :end, 'REQUEST', :req, :reason, :ref, :by, :now)""")
                    .param("id", following).param("org", o.get("organization_id")).param("site", o.get("site_id"))
                    .param("base", o.get("base_id")).param("from", Db.ts(from)).param("end", Db.ts(e.content().end()))
                    .param("req", e.id()).param("reason", e.content().reason().trim()).param("ref", e.number())
                    .param("by", ctx.personId()).param("now", Db.ts(now)).update();
            // the unit's deployment areas follow its stationing into the following period
            jdbc.sql("update deployment_area set stationing_id = :next where stationing_id = :prev").param("next", following).param("prev", o.get("id")).update();
            outbox.enqueue(StationingEvent.Type.TEMPORARY_STATIONING_SCHEDULED, (UUID) o.get("organization_id"), (UUID) o.get("site_id"),
                    from, now, "extension", ref);
        }
        jdbc.sql("""
                update restationing_request set state = 'EXTENSION_ACTIVATED', activated_by = :by, activated_at = :now, site_id = :site,
                       updated_at = :now, version = version + 1 where id = :id""")
                .param("by", ctx.personId()).param("now", Db.ts(now)).param("site", parent.siteId()).param("id", id).update();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("parent", parent.number());
        detail.put("previousEnd", end.toString());
        detail.put("newEnd", e.content().end().toString());
        detail.put("units", open.size());
        detail.put("activation", "تلقائي ضمن الاعتماد النهائي (ADR-095)");
        audit.recordAs(ctx.actor(), "RESTATIONING_EXTENSION_ACTIVATED", "RESTATIONING_REQUEST", id.toString(), e.number(), detail, null);
        autoFyi(ctx, e, now);
    }

    /** An extension is checked against its temporary stationing, which must still be scheduled or in force. */
    private Result extensionChecks(Req r, StationingPolicy policy, Instant now) {
        Req parent = load(r.parentId()).orElseThrow();
        StationingRoutes.RouteRule path = pathOf(r);
        Result res = path != null ? checks.evaluateExtension(r.unit(), r.content(), effectiveEnd(parent.id()), policy, now, path)
                : checks.evaluateExtension(r.unit(), r.content(), effectiveEnd(parent.id()), policy, now);
        if (Set.of("TEMPORARY_SCHEDULED", "ACTIVE_TEMPORARY").contains(parent.state())) {
            return res;
        }
        List<String> problems = new ArrayList<>(res.problems());
        problems.add(0, "التمركز المؤقت " + parent.number() + " ليس مجدولاً ولا نافذاً؛ لا يُمدَّد.");
        return new Result(problems, res.siteAreaM2(), res.maxFootprintAreaM2(), res.siteConflicts(), res.legs(), res.otherBranch(),
                res.route(), res.needsDistanceException(), res.currentSites());
    }

    /** A returned extension changes only its end and reason; the stationing it extends stays as it is. */
    private void editExtension(AccessContext ctx, Req r, RestationingContent in, Instant now) {
        RestationingContent c = r.content();
        RestationingContent next = new RestationingContent(c.kind(), c.start(), in.end(), c.scope(), c.occupants(), c.site(), c.primary(),
                c.alternative(), c.exceptions(), in.reason() == null ? "" : in.reason());
        jdbc.sql("""
                update restationing_request set content = cast(:c as jsonb), end_at = :end, reason = :reason, updated_at = :now,
                       version = version + 1 where id = :id""")
                .param("c", json.write(next.stored())).param("end", next.end() == null ? null : Db.ts(next.end()))
                .param("reason", next.reason()).param("now", Db.ts(now)).param("id", r.id()).update();
        audit.recordAs(ctx.actor(), "RESTATIONING_EDITED", "RESTATIONING_REQUEST", r.id().toString(), r.number(), next.summary(), null);
    }

    /**
     * What an audit entry needs to name a site geometry without copying it: its type, number of parts, area (when valid)
     * and a SHA-256 of its GeoJSON. The geometry itself is in the content and in every submitted revision.
     */
    private Map<String, Object> siteFacts(RestationingContent c) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (c.site() == null || c.site().geometry() == null) {
            m.put("type", null);
            return m;
        }
        Map<String, Object> g = c.site().geometry();
        String geo = json.write(g);
        m.put("type", g.get("type"));
        m.put("parts", "MultiPolygon".equals(g.get("type")) && g.get("coordinates") instanceof List<?> l ? l.size() : 1);
        m.put("shape", c.site().shape());
        m.put("areaM2", checks.siteProblem(geo) == null ? (Object) Math.round(jdbc.sql("select ST_Area(ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326)::geography)")
                .param("g", geo).query(Double.class).single()) : null);
        try {
            m.put("sha256", java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(geo.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return m;
    }

    /** The temporary request and its activated extensions, whose records together make the stationing. */
    List<UUID> chain(UUID request) {
        List<UUID> out = new ArrayList<>(List.of(request));
        out.addAll(jdbc.sql("select id from restationing_request where parent_request_id = :id and state = 'EXTENSION_ACTIVATED' order by activated_at")
                .param("id", request).query(UUID.class).list());
        return out;
    }

    /** The end of a temporary stationing: its planned end, or the end of its latest activated extension. */
    Instant effectiveEnd(UUID request) {
        return jdbc.sql("""
                select coalesce((select max(e.end_at) from restationing_request e where e.parent_request_id = r.id and e.state = 'EXTENSION_ACTIVATED'),
                                r.end_at) as e
                  from restationing_request r where r.id = :id""")
                .param("id", request).query((rs, n) -> Db.instant(rs, "e")).optional().orElse(null);
    }

    /** A5: extensions not yet activated lapse when their temporary stationing ends, is cancelled or never starts. */
    void lapseExtensions(UUID parent, String reason, Instant now) {
        for (Map<String, Object> e : jdbc.sql("""
                update restationing_request set state = 'LAPSED_NOT_ACTIVATED', lapsed_at = :now, lapse_reason = :why, updated_at = :now,
                       version = version + 1
                 where parent_request_id = :p and state in ('DRAFT', 'UNDER_REVIEW', 'RETURNED_FOR_CHANGES', 'PAUSED_HIERARCHY_CHANGED',
                                                            'APPROVED_NOT_ACTIVATED', 'CANCELLATION_PENDING')
                returning id, number""").param("now", Db.ts(now)).param("why", reason).param("p", parent).query().listOfRows()) {
            jdbc.sql("""
                    update restationing_action set state = 'SUPERSEDED', closed_at = :now, close_reason = :why
                     where request_id = :id and state = 'REQUESTED'""").param("now", Db.ts(now)).param("why", reason).param("id", e.get("id")).update();
            audit.system("RESTATIONING_EXTENSION_LAPSED", "RESTATIONING_REQUEST", e.get("id").toString(), (String) e.get("number"), Map.of("reason", reason));
        }
    }

    /** The deployment areas of a temporary stationing retire with it (at its actual end). */
    void retireAreas(UUID request, Instant end) {
        jdbc.sql("""
                update deployment_area set state = 'RETIRED', valid_to = greatest(:end, valid_from) where request_id = :id and state = 'ACTIVE'""")
                .param("end", Db.ts(end)).param("id", request).update();
    }

    /** A site is called by its unit, not by the request that made it: «موقع سرية النقل», the next one «موقع سرية النقل 2» (ADR-141). */
    private String siteName(Req r) {
        UUID of = r.content().scope().size() == 1 ? r.content().scope().get(0) : r.unit();
        String base = "موقع " + ref(of).get("name");
        Set<String> taken = new HashSet<>(jdbc.sql("select name from site where name = :n or starts_with(name, :n || ' ')").param("n", base)
                .query(String.class).list());
        String name = base;
        for (int i = 2; taken.contains(name); i++) {
            name = base + " " + i;
        }
        return name;
    }

    /**
     * The proposed site registered as a TMRKZ site with its boundary as version 1 (no responsibility, no links). A site
     * asked for by «طلب اعتماد موقع» carries its own fields, the approved unit's administrative context and one link; a
     * point is its marker, with no boundary version.
     */
    private UUID registerSite(AccessContext ctx, Req r, String geo, Instant now) {
        RestationingContent.SiteInfo info = r.content().siteInfo();
        boolean point = "Point".equals(r.content().site().geometry().get("type"));
        UUID site = UUID.randomUUID();
        Map<String, Object> centre = jdbc.sql("select ST_Y(c) as lat, ST_X(c) as lng from (select ST_Centroid(ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326)) as c) x")
                .param("g", geo).query().singleRow();
        boolean named = info != null;
        jdbc.sql("""
                insert into site(id, code, name, kind, parent_id, capacity, lat, lng, created_at, geometry_version, notes)
                values (:id, :code, :name, :kind, :parent, null, :lat, :lng, :now, :gv, :notes)""")
                .param("id", site).param("code", named ? info.code().trim() : r.number()).param("name", named ? info.name().trim() : siteName(r))
                .param("kind", named ? info.kind().trim() : "موقع تمركز").param("parent", named ? info.parentId() : null)
                .param("lat", centre.get("lat")).param("lng", centre.get("lng")).param("now", Db.ts(now))
                .param("gv", point ? null : (Object) 1).param("notes", named ? info.notes() : null).update();
        if (named) {
            jdbc.sql("insert into site_responsibility(id, site_id, organization_id, valid_from) values (:id, :s, :o, :now)")
                    .param("id", UUID.randomUUID()).param("s", site).param("o", r.unit()).param("now", Db.ts(now)).update();
            jdbc.sql("""
                    insert into site_link(id, site_id, organization_id, valid_from, source, reason, created_by, created_at)
                    values (:id, :s, :o, :now, 'REQUEST', :why, :by, :now)""")
                    .param("id", UUID.randomUUID()).param("s", site).param("o", r.unit()).param("now", Db.ts(now))
                    .param("why", "طلب اعتماد موقع " + r.number()).param("by", ctx.personId()).update();
        }
        if (point) {
            return site;
        }
        jdbc.sql("""
                insert into site_geometry_version(id, site_id, version, geojson, crs, source, valid_from, geom, geometry_type, original_format,
                                                  reason, created_by)
                values (:id, :s, 1, cast(:g as jsonb), 'EPSG:4326', :src, :now, ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), :type,
                        'RESTATIONING', :why, :by)""")
                .param("id", UUID.randomUUID()).param("s", site).param("g", geo).param("type", String.valueOf(r.content().site().geometry().get("type")))
                .param("src", (named ? "طلب اعتماد موقع " : "طلب إعادة تمركز ") + r.number())
                .param("now", Db.ts(now)).param("why", r.content().reason().trim()).param("by", ctx.personId()).update();
        return site;
    }

    // ---- temporary lifecycle ----------------------------------------------------------------------------------

    /**
     * A6: the window of a held start ended with the cancellation still pending. The temporary never started: its records
     * close with an empty window (WINDOW_EXPIRED), the request ends TEMPORARY_WINDOW_EXPIRED_WITHOUT_START, the
     * cancellation is no longer actionable, and extensions lapse. Both records and their reasons stay in history.
     */
    void windowExpired(Req r, Instant now) {
        String why = "انقضت نافذة النفاذ دون بدء";
        List<Map<String, Object>> closed = jdbc.sql("""
                update org_stationing set valid_to = valid_from, end_reason = 'WINDOW_EXPIRED', ended_at = :now
                 where request_id = any(string_to_array(:chain, ',')::uuid[]) and kind = 'TEMPORARY'
                   and (valid_to is null or valid_to > valid_from) and start_held_at is not null
                returning organization_id, site_id, valid_from""")
                .param("chain", Db.ids(chain(r.id()))).param("now", Db.ts(now)).query().listOfRows();
        for (Map<String, Object> c : closed) {
            outbox.enqueue(StationingEvent.Type.TEMPORARY_STATIONING_CANCELLED, (UUID) c.get("organization_id"), (UUID) c.get("site_id"),
                    Db.toInstant(c.get("valid_from")), now, "WINDOW_EXPIRED_WITHOUT_START", "restationing:" + r.number());
        }
        jdbc.sql("""
                update deployment_area set state = 'RETIRED', valid_to = valid_from where request_id = :id and state = 'ACTIVE'""")
                .param("id", r.id()).update();
        jdbc.sql("update restationing_request set state = 'TEMPORARY_WINDOW_EXPIRED_WITHOUT_START', updated_at = :now, version = version + 1 where id = :id")
                .param("now", Db.ts(now)).param("id", r.id()).update();
        jdbc.sql("""
                update restationing_action set state = 'NO_LONGER_ACTIONABLE', closed_at = :now, close_reason = :why
                 where request_id = :id and state = 'REQUESTED'""").param("now", Db.ts(now)).param("why", why).param("id", r.id()).update();
        audit.system("STATIONING_TEMPORARY_WINDOW_EXPIRED_WITHOUT_START", "RESTATIONING_REQUEST", r.id().toString(), r.number(),
                Map.of("units", closed.size(), "reason", why));
        lapseExtensions(r.id(), why, now);
    }

    /** Starts due temporaries and returns expired ones; each request in its own transaction. Returns {started, returned}. */
    public int[] runTemporaryLifecycle(Instant now) {
        int started = 0;
        int returned = 0;
        for (UUID id : jdbc.sql("select id from restationing_request where state = 'TEMPORARY_SCHEDULED' and start_at <= :now")
                .param("now", Db.ts(now)).query(UUID.class).list()) {
            if (Boolean.TRUE.equals(tx.execute(s -> start(id, now)))) {
                started++;
            }
        }
        for (UUID id : jdbc.sql("""
                select r.id from restationing_request r where r.state in ('ACTIVE_TEMPORARY', 'START_HELD_PENDING_CANCELLATION')
                   and coalesce((select max(e.end_at) from restationing_request e where e.parent_request_id = r.id and e.state = 'EXTENSION_ACTIVATED'),
                                r.end_at) <= :now""")
                .param("now", Db.ts(now)).query(UUID.class).list()) {
            if (Boolean.TRUE.equals(tx.execute(s -> expire(id, now)))) {
                returned++;
            }
        }
        return new int[] {started, returned};
    }

    private boolean start(UUID id, Instant now) {
        Req r = lock(id);
        if (!"TEMPORARY_SCHEDULED".equals(r.state())) {
            return false;
        }
        // A6: a cancellation still pending at the start holds it; the permanent stationing stays the authoritative one
        UUID pending = jdbc.sql("select id from restationing_action where request_id = :id and kind = 'BEFORE_START_CANCELLATION' and state = 'REQUESTED'")
                .param("id", id).query(UUID.class).optional().orElse(null);
        if (pending != null) {
            jdbc.sql("""
                    update org_stationing set start_held_at = :now
                     where request_id = any(string_to_array(:chain, ',')::uuid[]) and kind = 'TEMPORARY' and (valid_to is null or valid_to > :now)""")
                    .param("now", Db.ts(now)).param("chain", Db.ids(chain(id))).update();
            jdbc.sql("update restationing_action set held_at = :now where id = :a").param("now", Db.ts(now)).param("a", pending).update();
            jdbc.sql("update restationing_request set state = 'START_HELD_PENDING_CANCELLATION', updated_at = :now, version = version + 1 where id = :id")
                    .param("now", Db.ts(now)).param("id", id).update();
            Map<String, Object> held = new LinkedHashMap<>();
            held.put("plannedStart", r.content().start().toString());
            held.put("plannedEnd", effectiveEnd(id).toString());
            held.put("cancellation", pending.toString());
            held.put("heldAt", now.toString());
            audit.system("STATIONING_START_HELD", "RESTATIONING_REQUEST", id.toString(), r.number(), held);
            return false;
        }
        String ref = "restationing:" + r.number();
        jdbc.sql("""
                select organization_id, site_id, valid_from from org_stationing
                 where request_id = :id and kind = 'TEMPORARY' and (valid_to is null or valid_to > :now) and valid_from <= :now""")
                .param("id", id).param("now", Db.ts(now)).query((rs, n) -> {
                    outbox.enqueue(StationingEvent.Type.TEMPORARY_STATIONING_STARTED, Db.uuid(rs, "organization_id"), Db.uuid(rs, "site_id"),
                            Db.instant(rs, "valid_from"), now, "start", ref);
                    return null;
                }).list();
        jdbc.sql("update restationing_request set state = 'ACTIVE_TEMPORARY', updated_at = :now, version = version + 1 where id = :id")
                .param("now", Db.ts(now)).param("id", id).update();
        audit.system("RESTATIONING_TEMPORARY_STARTED", "RESTATIONING_REQUEST", id.toString(), r.number(), Map.of("at", now.toString()));
        return true;
    }

    private boolean expire(UUID id, Instant now) {
        Req r = lock(id);
        if ("START_HELD_PENDING_CANCELLATION".equals(r.state())) {
            windowExpired(r, now);
            return true;
        }
        if (!"ACTIVE_TEMPORARY".equals(r.state())) {
            return false;
        }
        String ref = "restationing:" + r.number();
        Instant end = effectiveEnd(id);
        List<Map<String, Object>> ended = jdbc.sql("""
                update org_stationing set valid_to = greatest(planned_end, valid_from), end_reason = 'RETURNED', ended_at = :now
                 where request_id = any(string_to_array(:chain, ',')::uuid[]) and kind = 'TEMPORARY' and valid_to is null
                returning organization_id, site_id, valid_to""")
                .param("chain", Db.ids(chain(id))).param("now", Db.ts(now)).query().listOfRows();
        for (Map<String, Object> e : ended) {
            outbox.enqueue(StationingEvent.Type.TEMPORARY_STATIONING_ENDED, (UUID) e.get("organization_id"), (UUID) e.get("site_id"),
                    Db.toInstant(e.get("valid_to")), now, "EXPIRED_RETURNED", ref);
        }
        retireAreas(id, end);
        jdbc.sql("update restationing_request set state = 'TEMPORARY_RETURNED', updated_at = :now, version = version + 1 where id = :id")
                .param("now", Db.ts(now)).param("id", id).update();
        // an early return still pending is overtaken by the end itself; extensions not activated lapse (A5)
        jdbc.sql("""
                update restationing_action set state = 'SUPERSEDED', closed_at = :now, close_reason = 'انتهى التمركز المؤقت في نهايته قبل القرار'
                 where request_id = :id and state = 'REQUESTED'""").param("now", Db.ts(now)).param("id", id).update();
        lapseExtensions(id, "انتهى التمركز المؤقت قبل تفعيل التمديد", now);
        audit.system("RESTATIONING_TEMPORARY_RETURNED", "RESTATIONING_REQUEST", id.toString(), r.number(),
                Map.of("units", ended.size(), "note", "عادت الوحدات إلى تمركزها الأصلي المحفوظ"));
        return true;
    }

    // ---- reads ----------------------------------------------------------------------------------------------

    /**
     * The units the actor may request a re-stationing for — the editor's choices — as a depth-ordered tree: exactly
     * where «طلب إعادة التمركز» acts (subtrees of the actor's grants, confirmed like every other check). Nothing else of
     * the organisation is disclosed, so a requester needs no general view right; without the right the list is empty.
     */
    public List<Map<String, Object>> requestableUnits(AccessContext ctx) {
        return unitTree(active(reach(ctx, Permission.CREATE_RESTATIONING)));
    }

    /**
     * OCCUPIED GROUND for whoever places or decides a stationing request (owner, 29 Nov 2026; ADR-113): every site occupied
     * now, in its real shape, named by its number only — a unit-level requester sees other units' camps in red without
     * learning whose they are. {@code moving} keeps the requesting units' own camp free for them; only units the actor may
     * ask for count there, so the list cannot be used to find where some other unit is.
     */
    public List<RestationingChecks.OccupiedGround> occupiedGround(AccessContext ctx, List<UUID> moving, Instant now) {
        if (!(ctx.has(Permission.CREATE_RESTATIONING) || ctx.has(Permission.REQUEST_SITE_REGISTRATION) || ctx.has(Permission.REVIEW)
                || ctx.has(Permission.APPROVE) || ctx.has(Permission.CORRECT_STATIONING))) {
            throw ApiException.forbidden();
        }
        List<UUID> own = List.of();
        if (moving != null && !moving.isEmpty()) {
            Set<UUID> mine = reach(ctx, Permission.CREATE_RESTATIONING);
            mine.addAll(reach(ctx, Permission.REQUEST_SITE_REGISTRATION));
            own = moving.stream().filter(mine::contains).distinct().toList();
        }
        return checks.occupiedGround(own, now);
    }

    /**
     * The occupied ground around a request this person may read, its own units' camps free (owner, 29 Nov 2026): what the
     * approver correcting an area himself sees in red (ADR-117) — the same units the server's check leaves free.
     */
    public List<RestationingChecks.OccupiedGround> occupiedGroundFor(AccessContext ctx, UUID requestId, Instant now) {
        Req r = load(requestId).orElseThrow(ApiException::notFound);
        requireVisible(ctx, r);
        return checks.occupiedGround(r.content().scope(), now);
    }

    /** ADR-103: only ACTIVE units are offered for a new request (a retired unit was listed before). */
    public Set<UUID> active(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return ids;
        }
        return new HashSet<>(jdbc.sql("select id from organization where status = 'ACTIVE' and id = any(string_to_array(:ids, ',')::uuid[])")
                .param("ids", Db.ids(ids)).query(UUID.class).list());
    }

    /** The units a right reaches through the actor's grants, each confirmed like every other check. */
    public Set<UUID> reach(AccessContext ctx, Permission permission) {
        return reach(ctx, permission, null);
    }

    /** {@link #reach}, asked only about {@code among} when it is given: a list of requests needs no unit without a request. */
    Set<UUID> reach(AccessContext ctx, Permission permission, Set<UUID> among) {
        if (ctx.canEverywhere(permission)) {
            // a grant over everything, confirmed once, reaches every unit: no per-unit confirmation over the whole tree
            // (a system administrator's «طلب إعادة التمركز», ADR-073)
            return new HashSet<>(jdbc.sql("select id from organization").query(UUID.class).list());
        }
        Set<UUID> ids = new HashSet<>();
        for (Grant g : ctx.grants()) {
            if (!g.has(permission)) {
                continue;
            }
            if (g.isAll()) {
                ids.addAll(jdbc.sql("select id from organization").query(UUID.class).list());
            } else if (!g.orgSubtree().isEmpty()) {
                ids.addAll(g.orgSubtree());
            } else if (g.orgId() != null) {
                ids.add(g.orgId());
            }
        }
        if (among != null) {
            ids.retainAll(among);
        }
        return ctx.canFor(permission, ids);
    }

    /** Units as a depth-ordered tree. */
    public List<Map<String, Object>> unitTree(Set<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                with recursive t(id, code, name, parent_id, depth, path) as (
                  select o.id, o.code, o.name, o.parent_id, 0, array[o.name::text] from organization o
                   where o.id = any(string_to_array(:ids, ',')::uuid[])
                     and (o.parent_id is null or not o.parent_id = any(string_to_array(:ids, ',')::uuid[]))
                  union all
                  select o.id, o.code, o.name, o.parent_id, t.depth + 1, t.path || o.name::text from organization o join t on o.parent_id = t.id
                   where o.id = any(string_to_array(:ids, ',')::uuid[]))
                select id, code, name, parent_id, depth from t order by path""")
                .param("ids", Db.ids(ids)).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("code", rs.getString("code"));
                    m.put("name", rs.getString("name"));
                    m.put("parentId", rs.getString("parent_id"));
                    m.put("depth", rs.getInt("depth"));
                    return m;
                }).list();
    }

    /**
     * The open requests and the newest of the finished ones, 500 in all, for the home page and the reports; «متابعة الطلبات» reads
     * every request, a page at a time ({@link RequestBoardService}).
     */
    public List<Map<String, Object>> list(AccessContext ctx, String state) {
        return rows(ctx, jdbc.sql("""
                select id from restationing_request where (cast(:st as text) is null or state = cast(:st as text))
                 order by state in ('REJECTED', 'CANCELLED_BEFORE_ACTIVATION', 'ACTIVATED_PERMANENT', 'TEMPORARY_RETURNED',
                                    'TEMPORARY_CANCELLED_BEFORE_START', 'TEMPORARY_WINDOW_EXPIRED_WITHOUT_START', 'EXTENSION_ACTIVATED',
                                    'LAPSED_NOT_ACTIVATED'), created_at desc limit 500""")
                .param("st", state == null || state.isBlank() ? null : state).query(UUID.class).list(), waitingFor(ctx).keySet());
    }

    /** Something that waits for this person: since when, and at which kind of stage — REQUESTER when it is theirs to correct, PAUSED to confirm. */
    record Waiting(Instant since, String kind) {
    }

    /** One request under review at the stage it waits at; {@code involved}: whoever asked for it, decided or directed a stage of it. */
    private record Open(UUID id, String kind, String permission, UUID unit, UUID at, Set<UUID> involved, Instant since) {
    }

    /** What a place's approval means to this person: decided by one of their own grants, by somebody nearer, or to be looked at. */
    private record Seat(boolean mine, boolean never, List<Set<UUID>> nearer) {
    }

    /**
     * What waits for this person's decision, or for their correction (ADR-173). The answer is {@link #requireDecider}'s for each
     * request. Who sits at a place is worked out once for the place, and a request this person has no part in follows it; every
     * other one is asked of requireDecider itself.
     */
    Map<UUID, Waiting> waitingFor(AccessContext ctx) {
        Map<UUID, Waiting> out = new java.util.HashMap<>();
        jdbc.sql("""
                select id, updated_at, state, returned->>'at' as back from restationing_request
                 where requester_id = :me and state in ('RETURNED_FOR_CHANGES', 'PAUSED_HIERARCHY_CHANGED')""").param("me", ctx.personId())
                .query((rs, n) -> out.put(Db.uuid(rs, "id"), "PAUSED_HIERARCHY_CHANGED".equals(rs.getString("state")) ? new Waiting(Db.instant(rs, "updated_at"), "PAUSED")
                        : new Waiting(rs.getString("back") == null ? Db.instant(rs, "updated_at") : Instant.parse(rs.getString("back")), "REQUESTER"))).list();
        if (ctx.grants().isEmpty()) {
            return out;
        }
        List<Open> open = jdbc.sql("""
                select q.id, st.kind, st.permission, st.unit_id, coalesce(st.directed_to, st.unit_id, q.requesting_unit_id) as at,
                       concat_ws(',', q.requester_id, v.people, d.people) as involved, coalesce(greatest(v.at, d.at), q.updated_at) as since
                  from restationing_request q
                  join lateral (select * from restationing_stage s where s.request_id = q.id and s.route_no = q.route_no and s.mark is null order by s.position limit 1) st on true
                  left join lateral (select string_agg(distinct submitted_by::text, ',') as people, max(submitted_at) as at from restationing_revision where request_id = q.id) v on true
                  left join lateral (select string_agg(concat_ws(',', s.decided_by, s.directed_by), ',') filter (where s.decided_by is not null or s.directed_by is not null) as people,
                                            max(s.decided_at) filter (where s.mark <> 'SKIPPED') as at
                                       from restationing_stage s where s.request_id = q.id and s.route_no = q.route_no) d on true
                 where q.state = 'UNDER_REVIEW'""")
                .query((rs, n) -> new Open(Db.uuid(rs, "id"), rs.getString("kind"), rs.getString("permission"), Db.uuid(rs, "unit_id"), Db.uuid(rs, "at"),
                        java.util.Arrays.stream(rs.getString("involved").split(",")).filter(x -> !x.isBlank()).map(UUID::fromString).collect(java.util.stream.Collectors.toSet()),
                        Db.instant(rs, "since"))).list();
        Set<UUID> me = humans(ctx.personId());
        Map<String, Seat> seats = new java.util.HashMap<>();
        for (Open o : open) {
            Permission p = Permission.parse(o.permission()).orElse(null);
            if (p == null || !ctx.has(p)) {
                continue;
            }
            Seat seat = seats.computeIfAbsent(p + ":" + o.kind() + ":" + o.unit() + ":" + o.at(), k -> seatOf(ctx, p, o));
            // somebody nearer who has no part in this request decides it
            if (seat.never() || seat.nearer().stream().anyMatch(h -> !intersects(h, o.involved()))) {
                continue;
            }
            boolean mine = seat.mine() && !intersects(me, o.involved());
            if (!mine) {
                Req r = load(o.id()).orElseThrow();
                List<StageRow> route = stages(r.id(), r.routeNo());
                mine = route.stream().filter(x -> !x.marked()).findFirst().filter(x -> mayDecide(ctx, r, x, route)).isPresent();
            }
            if (mine) {
                out.put(o.id(), new Waiting(o.since(), o.kind()));
            }
        }
        return out;
    }

    private Seat seatOf(AccessContext ctx, Permission p, Open o) {
        Seat ask = new Seat(false, false, List.of());
        if (!ctx.canFor(p, o.at())) {
            return new Seat(false, true, List.of());
        }
        List<Grant> held = ctx.grants().stream().filter(g -> g.has(p)).toList();
        if (NEAREST_SCOPE.contains(o.kind())) {
            if (o.unit() != null) {
                return ask;
            }
            Set<UUID> nearest = stations.nearestGrants(p, o.at(), Set.of());
            List<Grant> here = held.stream().filter(g -> nearest.contains(g.grantId())).toList();
            if (!here.isEmpty()) {
                return new Seat(here.stream().anyMatch(g -> g.delegationId() == null && g.actsFor(o.at())), false, List.of());
            }
            return new Seat(false, false, List.copyOf(keys.samePeople(stations.nearestPeople(p, o.at())).values()));
        }
        if (o.unit() == null) {
            return ask;
        }
        ae.mover.access.Stations.Station station = stations.byPermission(p, o.at());
        if (!station.people().contains(ctx.personId())) {
            return new Seat(false, true, List.of());
        }
        StageRow at = new StageRow(null, 0, 0, null, o.kind(), o.at(), o.permission(), null, List.of(), Set.of(), false, null, null, null, null, null, null, null, null, null);
        return new Seat(held.stream().anyMatch(g -> g.delegationId() == null && seat(g, at, null, station, ctx.personId())), false, List.of());
    }

    /** How many requests this person's unit was told of «للعلم» ({@link #fyiReader}). */
    long fyiCount(AccessContext ctx) {
        return jdbc.sql("""
                select count(distinct q.id) from restationing_fyi f join restationing_request q on q.id = f.request_id
                 where f.ended_at is null and q.state not in ('CANCELLED_BEFORE_ACTIVATION', 'LAPSED_NOT_ACTIVATED')
                   and f.organization_id in (select a.organization_id from affiliation a where a.person_id = :p and a.valid_to is null
                       union select um.organization_id from unit_member um where um.person_id = :p and um.ended_at is null)""")
                .param("p", ctx.personId()).query(Long.class).single();
    }

    /**
     * These requests as the lists show them, in this order, without any that this person may not see. {@code waiting}: those that
     * wait for them, from {@link #waitingFor}.
     */
    List<Map<String, Object>> rows(AccessContext ctx, List<UUID> ids, Set<UUID> waiting) {
        Map<String, List<String>> places = new java.util.HashMap<>(); // who decides at a place is worked out once for all its requests
        List<Map<String, Object>> out = new ArrayList<>();
        Map<UUID, Map<String, Object>> requesters = new java.util.HashMap<>(); // one reading per person, however many requests are theirs
        Map<UUID, String> mains = new java.util.HashMap<>();
        Set<UUID> withRefusedPart = new HashSet<>(jdbc.sql("""
                select id from restationing_request where id = any(string_to_array(:ids, ',')::uuid[]) and state <> 'REJECTED'
                   and part_reviews::text like '%"REJECTED"%'""").param("ids", Db.ids(ids)).query(UUID.class).list());
        for (UUID id : ids) {
            Req r = load(id).orElse(null);
            if (r == null || !visible(ctx, r)) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id().toString());
            m.put("number", r.number());
            m.put("state", r.state());
            m.put("kind", r.extension() ? "EXTENSION" : r.content().kind());
            m.put("purpose", r.purpose());
            m.put("requestingUnit", ref(r.unit()));
            m.put("mainUnit", mains.computeIfAbsent(r.unit(), u -> hierarchy.path(u).stream().filter(OrgUnit::main).map(OrgUnit::name).findFirst().orElse("")));
            m.put("from", fromSites(r));
            m.put("to", r.content().siteInfo() != null ? r.content().siteInfo().name() : r.content().existingSite() == null ? null
                    : jdbc.sql("select name from site where id = :id").param("id", r.content().existingSite()).query(String.class).optional().orElse(null));
            m.put("cancellable", RestationingLifecycle.cancellable(r.state()) && ctx.canFor(createPermission(r.purpose()), r.unit()));
            m.put("requester", requesters.computeIfAbsent(r.requester(), this::person));
            m.put("units", r.content().scope().size());
            m.put("createdAt", r.createdAt().toString());
            m.put("updatedAt", r.updatedAt().toString());
            m.put("since", r.updatedAt().toString());
            List<StageRow> route = stages(id, r.routeNo());
            if ("RETURNED_FOR_CHANGES".equals(r.state())) {
                // returned for changes: the requester's turn, not the stage that returned it (owner, 29 Nov 2026) — his home
                // counts it among «طلبات معادة إليك» and «ما يحتاج انتباهك»
                m.put("currentStage", "مقدم الطلب — بانتظار التعديل وإعادة الإرسال");
                m.put("currentStageKind", "REQUESTER");
                m.put("currentStageUnit", ref(r.unit()).get("name"));
                m.put("myTurn", r.requester().equals(ctx.personId()));
                if (r.returned() != null && r.returned().get("at") != null) {
                    m.put("since", r.returned().get("at"));
                }
            } else if ("UNDER_REVIEW".equals(r.state())) {
                // a stage waits for somebody only while the request is under review (owner, 28 Dec 2026: a rejected request still
                // named a «current stage»); the levels passed for want of an approver are not counted among the stages
                route.stream().filter(x -> !x.marked()).findFirst().ifPresent(x -> {
                    m.put("currentStage", stageLabel(x));
                    m.put("currentStageKind", x.kind());
                    m.put("currentStageUnit", x.at() == null ? null : ref(x.at()).get("name"));
                    m.put("waitingAt", x.at() != null ? List.of(ref(x.at()).get("name")) : places.computeIfAbsent(x.permission() + r.unit(), k ->
                            Permission.parse(x.permission()).map(p -> List.copyOf(stations.nearestPlaces(p, r.unit()).values())).orElse(List.of())));
                    m.put("myTurn", waiting.contains(r.id()));
                    List<StageRow> counted = route.stream().filter(y -> !SKIPPED.equals(y.mark())).toList();
                    m.put("stageNo", counted.indexOf(x) + 1);
                    m.put("stageCount", counted.size());
                    m.put("since", waitingSince(r, route));
                });
            } else if ("REJECTED".equals(r.state())) {
                Map<String, Object> no = rejection(id, route);
                if (no != null) {
                    m.put("rejected", no);
                    m.put("since", no.get("at"));
                }
                m.put("resend", resendable(r) && ctx.canFor(createPermission(r.purpose()), r.unit()));
            }
            m.put("mine", r.requester().equals(ctx.personId()));
            if (withRefusedPart.contains(id)) {
                m.put("partsRefused", partReviews.refused(id, r.purpose(), r.content()));
            }
            m.put("fyi", fyiReader(ctx, r.id()));
            m.put("fyiPending", false);   // ADR-095: FYI is auto-distributed from the requesting unit's configuration
            m.put("activatable", false);  // ADR-095: activation is part of final approval, never surfaced as a separate step
            m.put("exceedsPolicy", !exceeds(r).isEmpty());
            out.add(m);
        }
        return out;
    }

    /** Where the units of the request stood when it was made, in names, for the list's «من». */
    private List<String> fromSites(Req r) {
        if (RestationingChecks.SITE_REGISTRATION.equals(r.purpose())) {
            return List.of();
        }
        List<UUID> sites = ("RESTATIONING".equals(r.purpose()) && r.activatedAt() != null
                ? checks.sitesBefore(r.content().scope(), r.activatedAt(), r.id()) : checks.currentSites(r.content().scope(), Instant.now()))
                .values().stream().filter(java.util.Objects::nonNull).distinct().toList();
        return sites.isEmpty() ? List.of() : jdbc.sql("select name from site where id = any(string_to_array(:ids, ',')::uuid[]) order by name")
                .param("ids", Db.ids(sites)).query(String.class).list();
    }

    /** Since when the current stage waits: the last sending, or the last decision after it. */
    private String waitingSince(Req r, List<StageRow> route) {
        Instant sent = jdbc.sql("select max(submitted_at) as at from restationing_revision where request_id = :id").param("id", r.id())
                .query((rs, n) -> Db.instant(rs, "at")).optional().orElse(null);
        return java.util.stream.Stream.concat(java.util.stream.Stream.ofNullable(sent),
                route.stream().filter(StageRow::decided).map(StageRow::decidedAt).filter(java.util.Objects::nonNull))
                .max(java.util.Comparator.naturalOrder()).orElse(r.updatedAt()).toString();
    }

    /**
     * The two approval stamps of a request, as TNQL's «ختم عمليات الوحدة» and «ختم الاعتماد النهائي» (owner, 11 Nov 2026;
     * ADR-055): for each of the stages UNIT_OPERATIONS and FINAL of the current route that was approved, who approved it, in
     * which capacity and unit (as recorded at that moment in the audit), and when. Visual only: no signature, never the
     * certificate seal of ADR-020. Null for a stage not approved (yet). The person sees them only on a request they may see.
     */
    public Map<String, Object> stamps(AccessContext ctx, UUID id) {
        Req r = load(id).orElseThrow(ApiException::notFound);
        requireVisible(ctx, r);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("number", r.number());
        out.put("state", r.state());
        out.put("requestingUnit", jdbc.sql("select name from organization where id = :o").param("o", r.unit()).query(String.class).optional().orElse(null));
        // the main unit HR names (MAIN_UNIT_ID = ID), or nothing — never a unit taken for it because of its place (ADR-132)
        out.put("mainUnit", hierarchy.path(r.unit()).stream().filter(OrgUnit::main).map(OrgUnit::name).findFirst().orElse(null));
        for (String kind : List.of("UNIT_OPERATIONS", "FINAL")) {
            Map<String, Object> s = jdbc.sql("""
                    select st.stage_key, st.decided_by, st.decided_at, st.via_delegation, p.display_name,
                           (select a.position_title from affiliation a where a.person_id = st.decided_by and a.valid_to is null
                             order by a.valid_from desc limit 1) as position_title
                    from restationing_stage st join person p on p.id = st.decided_by
                    where st.request_id = :id and st.route_no = :route and st.kind = :k and st.mark = 'APPROVED'
                    order by st.decided_at desc limit 1""")
                    .param("id", id).param("route", r.routeNo()).param("k", kind).query().listOfRows().stream().findFirst().orElse(null);
            if (s == null) {
                out.put(kind.equals("FINAL") ? "final" : "unitOperations", null);
                continue;
            }
            Map<String, Object> audit = jdbc.sql("""
                    select actor_name, actor_role, actor_org from audit_event
                    where action = 'RESTATIONING_STAGE_APPROVED' and entity_id = :id and detail->>'stage' = :stage
                    order by id desc limit 1""")
                    .param("id", id.toString()).param("stage", s.get("stage_key")).query().listOfRows().stream().findFirst().orElse(Map.of());
            Map<String, Object> stamp = new LinkedHashMap<>();
            stamp.put("name", audit.get("actor_name") != null ? audit.get("actor_name") : s.get("display_name"));
            Map<String, Object> who = employment.who((UUID) s.get("decided_by"));
            stamp.put("rank", who.get("rank"));
            stamp.put("position", s.get("position_title") != null ? s.get("position_title") : who.get("position"));
            stamp.put("role", audit.get("actor_role"));
            stamp.put("unit", audit.get("actor_org"));
            stamp.put("at", ((java.sql.Timestamp) s.get("decided_at")).toInstant().toString());
            stamp.put("onBehalf", s.get("via_delegation") != null);
            out.put(kind.equals("FINAL") ? "final" : "unitOperations", stamp);
        }
        return out;
    }

    public Map<String, Object> view(AccessContext ctx, UUID id, Instant now) {
        Req r = load(id).orElseThrow(ApiException::notFound);
        requireVisible(ctx, r);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id().toString());
        m.put("number", r.number());
        m.put("state", r.state());
        m.put("version", version(id));
        m.put("purpose", r.purpose());
        m.put("requestingUnit", ref(r.unit()));
        m.put("requester", fullPerson(r.requester()));
        m.put("content", r.content().stored());
        if (r.content().existingSite() != null) {
            Map<String, Object> target = new LinkedHashMap<>(siteRef(r.content().existingSite()));
            String geo = checks.siteGeoJson(r.content().existingSite());
            target.put("geometry", geo == null ? null : json.map(geo));
            m.put("targetSite", target);
        }
        m.put("units", units(r.content().scope()));
        m.put("currentSites", sites("RESTATIONING".equals(r.purpose()) && r.activatedAt() != null
                ? checks.sitesBefore(r.content().scope(), r.activatedAt(), r.id()) : checks.currentSites(r.content().scope(), now)));
        m.put("policyVersion", r.policyVersion());
        m.put("routeNo", r.routeNo());
        List<StageRow> route = stages(id, r.routeNo());
        StageRow current = "UNDER_REVIEW".equals(r.state()) ? route.stream().filter(x -> !x.marked()).findFirst().orElse(null) : null;
        // where each stage without a unit of its own was decided (the decider's capacity), for the route's places
        Map<String, String> decidedAtUnit = new LinkedHashMap<>();
        jdbc.sql("""
                select detail->>'stage' as stage, actor_org from audit_event where entity_id = :id and actor_org is not null
                   and action in ('RESTATIONING_STAGE_APPROVED', 'RESTATIONING_RETURNED', 'RESTATIONING_REJECTED') order by occurred_at, id""")
                .param("id", id.toString()).query((rs, n) -> rs.getString("stage") == null ? null
                        : decidedAtUnit.put(rs.getString("stage"), rs.getString("actor_org"))).list();
        Set<UUID> asked = requesters(r);
        m.put("route", route.stream().map(x -> {
            Map<String, Object> s = stageView(x, current, r.unit(), decidedAtUnit);
            s.put("ownRequest", x.decidedBy() != null && !SKIPPED.equals(x.mark()) && intersects(humans(x.decidedBy()), asked));
            return s;
        }).toList());
        // «الاعتماد الجزئي» (ADR-090): each part, what the current stage decided on it, and the latest decision of any stage
        m.put("parts", partReviews.view(r.id(), r.purpose(), r.content(), current == null ? null : current.key()));
        m.put("partsRefused", "REJECTED".equals(r.state()) ? List.of() : partReviews.refused(r.id(), r.purpose(), r.content()));
        List<Map<String, Object>> previous = new ArrayList<>();
        for (int n = 1; n < r.routeNo(); n++) {
            Map<String, Object> pr = new LinkedHashMap<>();
            pr.put("routeNo", n);
            pr.put("stages", stages(id, n).stream().map(x -> stageView(x, null, r.unit(), Map.of())).toList());
            previous.add(pr);
        }
        m.put("previousRoutes", previous);
        // «سجل الإجراءات» (owner, 29 Nov 2026): every action on the request in order — created and sent, each approval, a level
        // passed, a return for changes, a rejection, a cancellation, activation — from the audit log the request already writes.
        // A level passed at the moment of a sending comes after it (it is a consequence of it).
        // Where the audit names no capacity: the requester's actions are «مقدم الطلب» of the requesting unit, a passed level names
        // its unit and level, and a decision names the stage it was taken on.
        String requestingName = (String) ref(r.unit()).get("name");
        Integer requestingLevel = unitLevel(r.unit());
        Map<String, String> stageLabels = new LinkedHashMap<>();
        // the stage names as the route shows them: the default policy's generic label as the unit's level (stageView)
        jdbc.sql("select stage_key, label, unit_id from restationing_stage where request_id = :id order by route_no desc, position")
                .param("id", id).query((rs, n) -> {
                    UUID unitId = Db.uuid(rs, "unit_id");
                    Integer level = unitId == null ? null : unitLevel(unitId);
                    String label = rs.getString("label");
                    return stageLabels.putIfAbsent(rs.getString("stage_key"),
                            level != null && StationingPolicyDefault.GENERIC_LABEL.equals(label) ? "اعتماد المستوى " + level : label);
                }).list();
        List<Map<String, Object>> actionLog = new ArrayList<>(jdbc.sql("""
                select occurred_at, actor_person_id, actor_name, actor_role, actor_org, action, reason, detail::text as detail from audit_event
                 where entity_id = :id and action <> 'SYSTEM_REQUEST_HEALTH_READ'
                 order by occurred_at, action = 'HIERARCHY_LEVEL_SKIPPED', id""").param("id", id.toString()).query((rs, n) -> {
            Map<String, Object> a = new LinkedHashMap<>();
            Map<String, Object> d = rs.getString("detail") == null ? Map.of() : json.map(rs.getString("detail"));
            String action = rs.getString("action");
            UUID actor = Db.uuid(rs, "actor_person_id");
            String role = rs.getString("actor_role");
            String unit = rs.getString("actor_org");
            if (role == null && actor != null && actor.equals(r.requester())) {
                role = "مقدم الطلب";
                unit = requestingName + (requestingLevel == null ? "" : " (المستوى " + requestingLevel + ")");
            }
            if ("HIERARCHY_LEVEL_SKIPPED".equals(action) && d.get("units") instanceof List<?> us) {
                unit = String.join("، ", us.stream().map(u -> u instanceof Map<?, ?> mu
                        ? mu.get("organizationName") + (mu.get("level") == null ? "" : " (المستوى " + mu.get("level") + ")") : "").toList());
                // each passed level is a step of the route: a row of its own under its stage (owner, 29 Nov 2026)
                List<Map<String, Object>> levels = new ArrayList<>();
                for (Object u : us) {
                    if (u instanceof Map<?, ?> mu) {
                        Map<String, Object> l = new LinkedHashMap<>();
                        l.put("stage", stageLabels.get("H:" + mu.get("organizationId")));
                        l.put("unit", mu.get("organizationName") + (mu.get("level") == null ? "" : " (المستوى " + mu.get("level") + ")"));
                        levels.add(l);
                    }
                }
                a.put("levels", levels);
            }
            Object stage = d.get("stage") != null ? d.get("stage") : d.get("stageKey");
            a.put("at", Db.instant(rs, "occurred_at").toString());
            a.put("actor", actor == null ? "النظام" : rs.getString("actor_name"));
            a.put("role", role);
            a.put("unit", unit);
            a.put("stage", stage != null && stageLabels.containsKey(stage.toString()) ? stageLabels.get(stage.toString())
                    : d.get("stageLabel"));
            a.put("action", action);
            a.put("reason", rs.getString("reason"));
            return a;
        }).list());
        m.put("actionLog", passedOnce(oneRowPerLevel(oneEditRow(foldDraft(actionLog)))));
        // the parts an approver changed himself (ADR-117): shown on the part to the requester and to every later stage
        m.put("approverEdits", jdbc.sql("""
                select occurred_at, actor_name, actor_role, actor_org, reason, detail::text as detail from audit_event
                 where entity_id = :id and action = 'RESTATIONING_APPROVER_EDITED' order by occurred_at""").param("id", id.toString()).query((rs, n) -> {
            Map<String, Object> d = json.map(rs.getString("detail"));
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("part", d.get("part"));
            e.put("stage", d.get("stageLabel"));
            e.put("by", rs.getString("actor_name"));
            e.put("role", rs.getString("actor_role"));
            e.put("unit", rs.getString("actor_org"));
            e.put("areaBeforeM2", d.get("areaBeforeM2"));
            e.put("areaAfterM2", d.get("areaAfterM2"));
            e.put("note", rs.getString("reason"));
            e.put("stagesReopened", d.getOrDefault("stagesReopened", List.of()));
            e.put("at", Db.instant(rs, "occurred_at").toString());
            return e;
        }).list());
        m.put("revisions", jdbc.sql("""
                select n, submitted_at, p.display_name, changed, reason, invalidated::text as inv, carried, route_no, policy_version
                  from restationing_revision v join person p on p.id = v.submitted_by where request_id = :id order by n""")
                .param("id", id).query((rs, i) -> {
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("n", rs.getInt("n"));
                    v.put("submittedAt", Db.iso(rs, "submitted_at"));
                    v.put("submittedBy", rs.getString("display_name"));
                    v.put("changed", Db.strings(rs, "changed"));
                    v.put("reason", rs.getString("reason"));
                    v.put("invalidated", json.list(json.tree(rs.getString("inv"))));
                    v.put("carried", Db.strings(rs, "carried"));
                    v.put("routeNo", rs.getInt("route_no"));
                    v.put("policyVersion", rs.getInt("policy_version"));
                    return v;
                }).list());
        // beyond the policy's range: shown on every stage; the final approver decides it with the request (ADR-078)
        m.put("exceedsPolicy", exceeds(r));
        m.put("returned", r.returned());
        if ("REJECTED".equals(r.state())) {
            m.put("rejected", rejection(r.id(), route));
            m.put("resentAs", resentAs(r.id()));
        }
        m.put("copiedFrom", jdbc.sql("""
                select detail->>'copiedFromId' as id, detail->>'copiedFrom' as number from audit_event
                 where entity_id = :id and action = 'RESTATIONING_CREATED' and detail->>'copiedFromId' is not null limit 1""")
                .param("id", id.toString()).query((rs, n) -> {
                    Map<String, Object> from = new LinkedHashMap<>();
                    from.put("id", rs.getString("id"));
                    from.put("number", rs.getString("number"));
                    return from;
                }).optional().orElse(null));
        m.put("paused", r.paused());
        m.put("finalApprover", r.finalApprover() == null ? null : person(r.finalApprover()));
        if (r.activatedAt() != null) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("by", person(r.activatedBy()));
            a.put("at", r.activatedAt().toString());
            a.put("site", siteRef(r.siteId()));
            m.put("activation", a);
        }
        Map<String, Object> can = new LinkedHashMap<>();
        // the request belongs to the requesting unit: whoever may make this request for it edits and sends it (owner, 16 Nov 2026)
        boolean owner = ctx.canFor(createPermission(r.purpose()), r.unit());
        boolean askable = !RestationingChecks.INITIAL_STATIONING.equals(r.purpose());
        can.put("edit", owner && askable && EDITABLE.contains(r.state()));
        can.put("submit", owner && askable && EDITABLE.contains(r.state()));
        can.put("resend", owner && resendable(r));
        can.put("deleteDraft", owner && "DRAFT".equals(r.state()));
        // «حذف الطلب» for good, in any state (owner, 30 Nov 2026; ADR-126): the system administrator only
        can.put("purge", ae.mover.system.StartFreshService.allowed(ctx));
        can.put("decide",current != null && mayDecide(ctx, r, current, route));
        can.put("decideAs", current == null ? null : decisionLabel(current));
        // «تعديل بنفسي» inside the unit only (owner, 29 Nov 2026): its levels and unit operations, never the final approval
        can.put("editAreas", current != null && editsInUnit(current) && mayDecide(ctx, r, current, route));
        can.put("activate", false); // ADR-095: activation is part of final approval, never a separate action
        can.put("fyi", false);      // ADR-095: FYI is auto-distributed from the requesting unit's configuration
        m.put("can", can);
        Map<String, Object> fyi = new LinkedHashMap<>();
        Map<String, Object> done = jdbc.sql("""
                select q.fyi_done_at, p.display_name, q.fyi_note from restationing_request q left join person p on p.id = q.fyi_done_by where q.id = :id""")
                .param("id", id).query().singleRow();
        fyi.put("required", false);
        fyi.put("doneAt", done.get("fyi_done_at") == null ? null : Db.toInstant(done.get("fyi_done_at")).toString());
        fyi.put("doneBy", done.get("display_name"));
        fyi.put("note", done.get("fyi_note"));
        fyi.put("units", jdbc.sql("select o.name from restationing_fyi f join organization o on o.id = f.organization_id where f.request_id = :id and f.ended_at is null order by o.name")
                .param("id", id).query(String.class).list());
        fyi.put("active", jdbc.sql("select f.organization_id::text as id, o.name from restationing_fyi f join organization o on o.id = f.organization_id where f.request_id = :id and f.ended_at is null order by o.name")
                .param("id", id).query().listOfRows());
        m.put("fyi", fyi);
        // read only by a chosen unit: no other right reaches this person's page, and the page says so
        m.put("readOnlyFyi", fyiReader(ctx, r.id()) && !owner && !mayAct(ctx, r));
        return m;
    }

    /** Whether any right other than a chosen unit's reading reaches this request. */
    private boolean mayAct(AccessContext ctx, Req r) {
        return ctx.canFor(Permission.VIEW, r.unit())
                || ctx.canFor(Permission.DECIDE_UNIT_OPERATIONS, r.unit()) || ctx.canFor(Permission.FINAL_APPROVE_STATIONING, r.unit())
                || stages(r.id(), r.routeNo()).stream().anyMatch(s -> directedHere(ctx, s));
    }

    /** The stage was directed to a unit where this person holds its approval (ADR-143): the request is theirs to read and decide. */
    private static boolean directedHere(AccessContext ctx, StageRow s) {
        return s.directedTo() != null && Permission.parse(s.permission()).filter(p -> ctx.canFor(p, s.directedTo())).isPresent();
    }

    /** The words on the button of a stage (as in the movement programme): each stage says what it decides. */
    private static String decisionLabel(StageRow stage) {
        return switch (stage.kind()) {
            case "UNIT_OPERATIONS" -> "اعتماد عمليات الوحدة";
            case "FINAL" -> "اعتماد نهائي";
            case "EXCEPTION" -> "اعتماد الاستثناء";
            default -> stage.finalStage() ? "اعتماد نهائي" : "اعتماد";
        };
    }

    private boolean mayDecide(AccessContext ctx, Req r, StageRow stage, List<StageRow> route) {
        try {
            requireDecider(ctx, r, stage, route);
            return true;
        } catch (ApiException e) {
            return false;
        }
    }

    private Map<String, Object> stageView(StageRow x, StageRow current, UUID requestingUnit, Map<String, String> decidedAtUnit) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("key", x.key());
        s.put("kind", x.kind());
        // the unit's level beside its name, and the default policy's generic label as that level (owner, 29 Nov 2026)
        Integer level = x.unit() == null ? null : unitLevel(x.unit());
        s.put("label", stageLabel(x));
        s.put("unit", x.unit() == null ? null : ref(x.unit()));
        s.put("unitLevel", level);
        // the place that decides it (owner, 29 Nov 2026: the route names the place, not the stage): its own unit; for unit
        // operations and the final approval, where it was decided, or else the units whose holders decide it now
        List<Map<String, Object>> places = new ArrayList<>();
        if (x.unit() != null) {
            places.add(place(x.at(), (String) ref(x.at()).get("name")));
        } else if (decidedAtUnit.containsKey(x.key())) {
            places.add(place(null, decidedAtUnit.get(x.key())));
        } else if (x.directedTo() != null) {
            places.add(place(x.directedTo(), (String) ref(x.directedTo()).get("name")));
        } else if (!x.marked()) {
            Permission.parse(x.permission()).ifPresent(p -> stations.nearestPlaces(p, requestingUnit).forEach((u, n) -> places.add(place(u, n))));
        }
        s.put("places", places);
        if (x.directedTo() != null) {
            Map<String, Object> directed = new LinkedHashMap<>();
            directed.put("unit", ref(x.directedTo()).get("name"));
            directed.put("reason", x.directedReason());
            directed.put("at", x.directedAt() == null ? null : x.directedAt().toString());
            s.put("directed", directed);
        }
        s.put("permission", x.permission());
        s.put("satisfies", x.satisfies().stream().map(m -> m.get("label")).toList());
        s.put("final", x.finalStage());
        s.put("mark", x.mark());
        if (SKIPPED.equals(x.mark())) {
            s.put("skipReasonCode", NO_HIERARCHY_APPROVER);
            s.put("skipReason", "لا يوجد معتمد للسلسلة الهرمية");
        }
        s.put("current", current != null && current.key().equals(x.key()));
        s.put("decidedBy", x.decidedBy() == null ? null : person(x.decidedBy()));
        s.put("decidedAt", x.decidedAt() == null ? null : x.decidedAt().toString());
        return s;
    }

    /**
     * The requester is told when his request is returned for changes, rejected or approved (owner, 29 Nov 2026: «where can he
     * know that something is waiting for his response?»): a notification on his bell, opening the request.
     */
    void tellRequester(UUID requestId, String kind, String title, String body, Instant now) {
        jdbc.sql("""
                insert into notification(id, person_id, kind, title, body, created_at, link)
                select :id, requester_id, :k, :t, :b, :now, :l from restationing_request where id = :r""")
                .param("id", UUID.randomUUID()).param("k", kind).param("t", title).param("b", body).param("now", Db.ts(now))
                .param("l", "#restationing/" + requestId).param("r", requestId).update();
    }

    private Map<String, Object> place(UUID unit, String name) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", unit == null ? null : unit.toString());
        p.put("name", name);
        p.put("level", unit == null ? null : unitLevel(unit));
        return p;
    }

    /** Visible to the requester, to viewers of the requesting unit or a moving unit, and to the people who act on it. */
    boolean visible(AccessContext ctx, Req r) {
        if (r.requester().equals(ctx.personId())) {
            return true;
        }
        // the final approver of the requesting unit also decides its excess and its lifecycle actions (ADR-078)
        if (ctx.canFor(Permission.VIEW, r.unit()) || ctx.canFor(Permission.CREATE_RESTATIONING, r.unit())
                || ctx.canFor(createPermission(r.purpose()), r.unit())
                || ctx.canFor(Permission.DECIDE_UNIT_OPERATIONS, r.unit()) || ctx.canFor(Permission.FINAL_APPROVE_STATIONING, r.unit())) {
            return true;
        }
        if (fyiReader(ctx, r.id())) {
            return true;
        }
        for (UUID u : r.content().scope()) {
            if (ctx.canFor(Permission.VIEW, u)) {
                return true;
            }
        }
        for (StageRow s : stages(r.id(), r.routeNo())) {
            if (directedHere(ctx, s)) {
                return true;
            }
            Optional<Permission> sp = Permission.parse(s.permission());
            if (s.unit() != null && sp.isPresent() && ctx.grants().stream().anyMatch(g -> g.has(sp.get()) && !g.isAll() && s.unit().equals(g.orgId()))) {
                return true;
            }
        }
        return false;
    }

    void requireVisible(AccessContext ctx, Req r) {
        if (!visible(ctx, r)) {
            throw ApiException.notFound();
        }
    }

    /**
     * The request belongs to the requesting unit, not to the person who started it (owner, 16 Nov 2026): anyone who holds this
     * request's right for that unit edits and sends it — the one who started it is kept for the history; one who no longer holds
     * the right no longer edits it.
     */
    private void requireOwnerEditable(AccessContext ctx, Req r) {
        if (!ctx.canFor(createPermission(r.purpose()), r.unit())) {
            throw ApiException.forbidden("يحتاج صلاحية هذا الطلب للوحدة الطالبة.");
        }
        if (RestationingChecks.INITIAL_STATIONING.equals(r.purpose())) {
            // an old initial-stationing request is neither edited nor sent again; it may still be cancelled (ADR-078)
            throw ApiException.validation(INITIAL_IN_SETUP);
        }
        if (!EDITABLE.contains(r.state())) {
            throw ApiException.validation("لا يُعدّل الطلب في حالته الحالية؛ الحركة اللاحقة تحتاج طلباً جديداً.");
        }
    }

    // ---- storage --------------------------------------------------------------------------------------------

    Req lock(UUID id) {
        jdbc.sql("select id from restationing_request where id = :id for update").param("id", id).query().listOfRows();
        return load(id).orElseThrow(ApiException::notFound);
    }

    Optional<Req> load(UUID id) {
        return jdbc.sql("""
                select id, number, requester_id, requesting_unit_id, state, content::text as content, policy_version, route_no,
                       array_to_string(route_path, ',') as path, hierarchy_snapshot::text as snap, returned::text as ret,
                       paused::text as paused, final_approver_id, activated_by, activated_at, site_id, created_at, updated_at,
                       kind, parent_request_id, purpose, route_version_id
                  from restationing_request where id = :id""")
                .param("id", id).query((rs, n) -> new Req(Db.uuid(rs, "id"), rs.getString("number"), Db.uuid(rs, "requester_id"),
                        Db.uuid(rs, "requesting_unit_id"), rs.getString("state"),
                        RestationingContent.fromStored(json.map(rs.getString("content"))), (Integer) rs.getObject("policy_version"),
                        rs.getInt("route_no"), uuids(rs.getString("path")), snapshotOf(rs.getString("snap")),
                        rs.getString("ret") == null ? null : json.map(rs.getString("ret")),
                        rs.getString("paused") == null ? null : json.map(rs.getString("paused")),
                        Db.uuid(rs, "final_approver_id"), Db.uuid(rs, "activated_by"), Db.instant(rs, "activated_at"), Db.uuid(rs, "site_id"),
                        Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"), rs.getString("kind"), Db.uuid(rs, "parent_request_id"), rs.getString("purpose"), Db.uuid(rs, "route_version_id")))
                .optional();
    }

    @SuppressWarnings("unchecked")
    List<StageRow> stages(UUID id, int routeNo) {
        return jdbc.sql("""
                select id, route_no, position, stage_key, kind, unit_id, permission, label, satisfies::text as sat,
                       array_to_string(depends_on, ',') as deps, final_stage, independent_of, mark, decided_by, via_delegation, decided_at,
                       directed_to, directed_by, directed_at, directed_reason
                  from restationing_stage where request_id = :id and route_no = :r order by position""")
                .param("id", id).param("r", routeNo)
                .query((rs, n) -> {
                    Set<Fact> deps = EnumSet.noneOf(Fact.class);
                    String d = rs.getString("deps");
                    if (d != null && !d.isBlank()) {
                        for (String f : d.split(",")) {
                            deps.add(Fact.valueOf(f));
                        }
                    }
                    List<Map<String, Object>> sat = (List<Map<String, Object>>) (List<?>) json.list(json.tree(rs.getString("sat")));
                    return new StageRow(Db.uuid(rs, "id"), rs.getInt("route_no"), rs.getInt("position"), rs.getString("stage_key"),
                            rs.getString("kind"), Db.uuid(rs, "unit_id"), rs.getString("permission"), rs.getString("label"), sat, deps,
                            rs.getBoolean("final_stage"), rs.getString("independent_of"), rs.getString("mark"), Db.uuid(rs, "decided_by"),
                            Db.uuid(rs, "via_delegation"), Db.instant(rs, "decided_at"), Db.uuid(rs, "directed_to"),
                            Db.uuid(rs, "directed_by"), Db.instant(rs, "directed_at"), rs.getString("directed_reason"));
                }).list();
    }

    private void insertStage(UUID request, StageRow st) {
        jdbc.sql("""
                insert into restationing_stage(id, request_id, route_no, position, stage_key, kind, unit_id, permission, label, satisfies,
                                               depends_on, final_stage, independent_of, mark, decided_by, via_delegation, decided_at,
                                               directed_to, directed_by, directed_at, directed_reason)
                values (:id, :req, :route, :pos, :key, :kind, :unit, :perm, :label, cast(:sat as jsonb),
                        string_to_array(:deps, ',')::text[], :fin, :ind, :mark, :by, :via, :at, :dto, :dby, :dat, :dwhy)""")
                .param("dto", st.directedTo()).param("dby", st.directedBy())
                .param("dat", st.directedAt() == null ? null : Db.ts(st.directedAt())).param("dwhy", st.directedReason())
                .param("id", UUID.randomUUID()).param("req", request).param("route", st.routeNo()).param("pos", st.position())
                .param("key", st.key()).param("kind", st.kind()).param("unit", st.unit()).param("perm", st.permission())
                .param("label", st.label()).param("sat", json.write(st.satisfies()))
                .param("deps", String.join(",", RestationingContent.names(st.dependsOn()))).param("fin", st.finalStage())
                .param("ind", st.independentOf()).param("mark", st.mark()).param("by", st.decidedBy()).param("via", st.viaDelegation())
                .param("at", st.decidedAt() == null ? null : Db.ts(st.decidedAt())).update();
    }

    private static StageRow row(RouteStage s, int routeNo, int position, String mark, UUID by, UUID via, Instant at) {
        List<Map<String, Object>> sat = s.satisfies().stream().map(q -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", q.code());
            m.put("label", q.label());
            return m;
        }).toList();
        String perm = switch (s.kind()) {
            case UNIT_OPERATIONS -> Permission.DECIDE_UNIT_OPERATIONS.name();
            case FINAL -> Permission.FINAL_APPROVE_STATIONING.name();
            // a level of the climb, or a unit added from another branch: its hierarchy approver (ADR-063), never APPROVE alone
            default -> Permission.APPROVE_HIERARCHY.name();
        };
        return new StageRow(null, routeNo, position, s.key(), s.kind().name(), s.unit(), perm, s.label(), sat, s.dependsOn(),
                s.finalStage(), s.independentOf(), mark, by, via, at, null, null, null, null);
    }

    /**
     * The hierarchy stages this submission skipped, kept per revision with the unit's name and level as they are now (ADR-062):
     * the history never depends on today's hierarchy, and one grouped audit event says what was passed and why.
     */
    private void recordSkipped(UUID id, String number, int revision, int routeNo, int policyVersion, UUID requestUnit,
                               List<StageRow> skipped, Instant now) {
        if (skipped.isEmpty()) {
            return;
        }
        List<OrgUnit> path = hierarchy.path(requestUnit);
        List<Map<String, Object>> units = new ArrayList<>();
        for (StageRow st : skipped) {
            OrgUnit u = path.stream().filter(x -> x.id().equals(st.unit())).findFirst().orElse(null);
            int order = u == null ? st.position() + 1 : path.indexOf(u);
            String name = u != null ? u.name() : jdbc.sql("select name from organization where id = :o").param("o", st.unit()).query(String.class).single();
            jdbc.sql("""
                    insert into restationing_route_skip(request_id, revision, route_no, stage_key, organization_id, organization_name,
                                                        organization_level, hierarchy_order, reason_code, reason_text, policy_version, created_at)
                    values (:r, :n, :route, :k, :o, :name, :lvl, :ord, :code, :text, :pv, :now) on conflict do nothing""")
                    .param("r", id).param("n", revision).param("route", routeNo).param("k", st.key()).param("o", st.unit())
                    .param("name", name).param("lvl", u == null ? null : u.level()).param("ord", order).param("code", NO_HIERARCHY_APPROVER)
                    .param("text", NO_HIERARCHY_APPROVER_TEXT).param("pv", policyVersion).param("now", Db.ts(now)).update();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("organizationId", st.unit().toString());
            m.put("organizationName", name);
            m.put("level", u == null ? null : u.level());
            m.put("order", order);
            m.put("reasonCode", NO_HIERARCHY_APPROVER);
            units.add(m);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("revision", revision);
        detail.put("route", routeNo);
        detail.put("policyVersion", policyVersion);
        detail.put("units", units);
        audit.record(null, ae.mover.audit.AuditService.Capacity.NONE, "HIERARCHY_LEVEL_SKIPPED", "RESTATIONING_REQUEST", id.toString(),
                number, detail, NO_HIERARCHY_APPROVER_TEXT, revision);
    }

    /**
     * Creating and sending are one action (owner, 29 Nov 2026): the draft's rows before the first sending (created, draft edits)
     * fold into it, shown as «إنشاء الطلب وإرساله». After a return for changes, the requester's changes and the resending keep
     * rows of their own. A draft not yet sent keeps its rows.
     */
    static List<Map<String, Object>> foldDraft(List<Map<String, Object>> log) {
        int sent = -1;
        for (int i = 0; i < log.size() && sent < 0; i++) {
            if ("RESTATIONING_SUBMITTED".equals(log.get(i).get("action"))) sent = i;
        }
        if (sent < 0) return log;
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < log.size(); i++) {
            Object a = log.get(i).get("action");
            if (i < sent && ("RESTATIONING_CREATED".equals(a) || "RESTATIONING_EDITED".equals(a))) continue;
            out.add(log.get(i));
        }
        return out;
    }

    /**
     * One correction is one row (owner, 29 Nov 2026): consecutive saves by the same person, with nothing else between them,
     * are shown as their last save.
     */
    static List<Map<String, Object>> oneEditRow(List<Map<String, Object>> log) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> a : log) {
            Map<String, Object> prev = out.isEmpty() ? null : out.get(out.size() - 1);
            if (prev != null && "RESTATIONING_EDITED".equals(a.get("action")) && "RESTATIONING_EDITED".equals(prev.get("action"))
                    && java.util.Objects.equals(prev.get("actor"), a.get("actor"))) {
                out.set(out.size() - 1, a);
            } else {
                out.add(a);
            }
        }
        return out;
    }

    /** A level passed is shown once, however many sendings passed it again (owner, 29 Nov 2026). */
    static List<Map<String, Object>> passedOnce(List<Map<String, Object>> log) {
        Set<String> seen = new HashSet<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> a : log) {
            if ("HIERARCHY_LEVEL_SKIPPED".equals(a.get("action")) && !seen.add(a.get("stage") + "|" + a.get("unit"))) {
                continue;
            }
            out.add(a);
        }
        return out;
    }

    /** A passing of several levels at once is one row per level, each under its own stage. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> oneRowPerLevel(List<Map<String, Object>> log) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> a : log) {
            Object levels = a.remove("levels");
            if (levels instanceof List<?> ls && !ls.isEmpty()) {
                for (Object l : ls) {
                    Map<String, Object> row = new LinkedHashMap<>(a);
                    row.putAll((Map<String, Object>) l);
                    out.add(row);
                }
            } else {
                out.add(a);
            }
        }
        return out;
    }

    private static Map<String, Object> decisionOf(StageRow o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stage", o.key());
        m.put("label", o.label());
        m.put("decidedBy", o.decidedBy() == null ? null : o.decidedBy().toString());
        m.put("decidedAt", o.decidedAt() == null ? null : o.decidedAt().toString());
        return m;
    }

    private Map<String, Object> lastRevision(UUID id) {
        return jdbc.sql("select n, content::text as content from restationing_revision where request_id = :id order by n desc limit 1")
                .param("id", id).query().listOfRows().stream().findFirst().orElse(null);
    }

    private int revisions(UUID id) {
        return jdbc.sql("select count(*) from restationing_revision where request_id = :id").param("id", id).query(Integer.class).single();
    }

    private void touch(UUID id, Instant now) {
        jdbc.sql("update restationing_request set updated_at = :now, version = version + 1 where id = :id")
                .param("now", Db.ts(now)).param("id", id).update();
    }

    private static List<Map<String, Object>> areas(RestationingContent c) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (c.primary() != null) {
            out.add(c.primary());
        }
        if (c.alternative() != null) {
            out.add(c.alternative());
        }
        return out;
    }

    /**
     * The deployment legs a request asks beyond the policy's range (within the exception margin), as checked when it was last
     * sent: leg, label, distance, the allowed maximum, the excess and the written reason. Empty for a draft and for a request
     * within the range. Shown on every stage; the final approver decides it with the request (owner, 17 Nov 2026; ADR-078).
     */
    List<Map<String, Object>> exceeds(Req r) {
        Map<String, Object> last = jdbc.sql("""
                select checks::text as checks, content = cast(:c as jsonb) as same from restationing_revision
                 where request_id = :id order by n desc limit 1""")
                .param("id", r.id()).param("c", json.write(r.content().stored())).query().listOfRows().stream().findFirst().orElse(null);
        if (last == null || last.get("checks") == null) {
            return List.of();
        }
        // the areas changed since the last sending — an approver corrected one himself (ADR-117), or the requester is
        // correcting a returned request: the flag follows the areas as they are now, not the distance sent (owner, 29 Nov 2026)
        if (!Boolean.TRUE.equals(last.get("same")) && r.policyVersion() != null && !r.extension()) {
            Optional<PolicyVersion> pv = policies.byVersion(r.policyVersion());
            if (pv.isPresent()) {
                Result res = checks.evaluate(r.purpose(), r.unit(), r.content(), pv.get().values(), pv.get().version(), Instant.now(), pathOf(r));
                return exceeds(checkView(res, pv.get().version()), r.content());
            }
        }
        return exceeds(json.map((String) last.get("checks")), r.content());
    }

    private static List<Map<String, Object>> exceeds(Map<String, Object> checks, RestationingContent c) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(checks.get("legs") instanceof List<?> legs)) {
            return out;
        }
        for (Object o : legs) {
            if (!(o instanceof Map<?, ?> l) || !DeploymentRules.LegStatus.NEEDS_EXCEPTION.name().equals(l.get("status"))
                    || !(l.get("distanceM") instanceof Number d) || !(l.get("effectiveMaxM") instanceof Number max)) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            String leg = String.valueOf(l.get("leg"));
            m.put("leg", leg);
            m.put("label", l.get("label"));
            m.put("distanceM", Math.round(d.doubleValue()));
            m.put("allowedMaxM", Math.round(max.doubleValue()));
            m.put("excessM", Math.round(d.doubleValue() - max.doubleValue()));
            String why = c == null ? "" : c.exception(leg);
            m.put("reason", why.isEmpty() ? null : why);
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> checkView(Result res, int policyVersion) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", res.ok());
        m.put("problems", res.problems());
        m.put("policyVersion", policyVersion);
        m.put("siteAreaM2", res.siteAreaM2() == null ? null : Math.round(res.siteAreaM2()));
        m.put("maxFootprintAreaM2", Math.round(res.maxFootprintAreaM2()));
        m.put("areaOverMax", res.areaOverMax());
        m.put("siteConflicts", res.siteConflicts());
        m.put("near", res.near());
        List<Map<String, Object>> legs = new ArrayList<>();
        List<Map<String, Object>> terrainAudit = new ArrayList<>();
        for (RestationingChecks.Leg l : res.legs()) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("leg", l.leg());
            v.put("label", l.label());
            v.put("status", l.check().status().name());
            v.put("distanceM", l.check().distanceM() == null ? null : Math.round(l.check().distanceM()));
            v.put("baseMinM", l.check().baseMinM());
            v.put("baseMaxM", l.check().baseMaxM());
            v.put("effectiveMinM", l.check().effectiveMinM());
            v.put("effectiveMaxM", l.check().effectiveMaxM());
            v.put("exceptionMaxM", l.check().exceptionMaxM());
            v.put("method", "CENTROID_TO_CENTROID");
            v.put("conflicts", l.conflicts());
            // the area's own size and limits, and an oversize the policy lets through (owner, 29 Nov 2026; ADR-116)
            v.put("areaM2", l.areaM2() == null ? null : Math.round(l.areaM2()));
            v.put("minAreaM2", l.minAreaM2());
            v.put("maxAreaM2", l.maxAreaM2());
            v.put("areaWarning", l.areaWarning());
            if (l.terrain() != null) {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("controllingClass", l.terrain().controllingClass());
                t.put("controllingLabel", l.terrain().controllingLabel());
                t.put("shares", l.terrain().shares());
                t.put("tie", l.terrain().tie());
                t.put("tied", l.terrain().tied());
                t.put("resolved", l.terrain().resolved());
                t.put("priority", l.terrain().priority());
                t.put("allowanceM", Math.max(0, l.check().effectiveMaxM() - l.check().baseMaxM()));
                t.put("dataset", l.terrain().datasetCode() + " " + l.terrain().datasetVersion());
                t.put("surfaceModel", l.terrain().surfaceModel());
                v.put("terrain", t);
                Map<String, Object> a = new LinkedHashMap<>(t);
                a.remove("shares");
                a.put("leg", l.leg());
                a.put("policyVersion", policyVersion);
                terrainAudit.add(a);
            }
            legs.add(v);
        }
        m.put("legs", legs);
        m.put("terrain", terrainAudit);
        m.put("otherBranch", res.otherBranch().stream().map(o -> {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("unit", o.unit().toString());
            v.put("name", o.name());
            v.put("siteId", o.siteId().toString());
            v.put("siteName", o.siteName());
            v.put("decisionRequired", o.decisionRequired());
            v.put("decision", o.decision());
            return v;
        }).toList());
        m.put("route", res.route().stream().map(s -> {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("key", s.key());
            v.put("kind", s.kind().name());
            v.put("label", s.label());
            v.put("unit", s.unit() == null ? null : ref(s.unit()));
            v.put("satisfies", s.satisfies().stream().map(RouteDerivation.Requirement::label).toList());
            v.put("final", s.finalStage());
            return v;
        }).toList());
        m.put("needsDistanceException", res.needsDistanceException());
        return m;
    }

    /**
     * Everyone on the requesting side of a request: the person who started it and everyone who submitted a revision of it. The
     * request belongs to the requesting unit (owner, 16 Nov 2026), so any of its requesters may have edited and sent it; none of
     * them decides or activates it.
     */
    Set<UUID> requesters(Req r) {
        Set<UUID> out = new HashSet<>(humans(r.requester()));
        jdbc.sql("select distinct submitted_by from restationing_revision where request_id = :id and submitted_by is not null")
                .param("id", r.id()).query(UUID.class).list().forEach(p -> out.addAll(humans(p)));
        return out;
    }

    Set<UUID> humans(UUID person) {
        return person == null ? Set.of() : keys.samePeople(List.of(person)).get(person);
    }

    static boolean intersects(Set<UUID> a, Set<UUID> b) {
        return a.stream().anyMatch(b::contains);
    }

    Map<UUID, UUID> delegators(AccessContext ctx) {
        List<UUID> ids = ctx.grants().stream().map(Grant::delegationId).filter(java.util.Objects::nonNull).distinct().toList();
        Map<UUID, UUID> out = new LinkedHashMap<>();
        if (!ids.isEmpty()) {
            jdbc.sql("select id, delegator_id from delegation where id = any(string_to_array(:ids, ',')::uuid[])")
                    .param("ids", Db.ids(ids)).query((rs, n) -> out.put(Db.uuid(rs, "id"), Db.uuid(rs, "delegator_id"))).list();
        }
        return out;
    }

    /** A unit's level: HR's, or its place in the structure (ADR-162). */
    private Integer unitLevel(UUID org) {
        return hierarchy.unit(org).map(OrgUnit::level).orElse(null);
    }

    private Map<String, Object> ref(UUID org) {
        return jdbc.sql("select id, code, name from organization where id = :id").param("id", org).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            return m;
        }).optional().orElse(Map.of("id", org.toString()));
    }

    private Map<String, Object> siteRef(UUID site) {
        return jdbc.sql("select id, code, name from site where id = :id").param("id", site).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("id"));
            m.put("code", rs.getString("code"));
            m.put("name", rs.getString("name"));
            return m;
        }).optional().orElse(Map.of("id", site.toString()));
    }

    /** A person by name and rank. */
    private Map<String, Object> person(UUID p) {
        Map<String, Object> m = fullPerson(p);
        m.keySet().retainAll(Set.of("id", "name", "rank"));
        return m;
    }

    /** Who a person is on the request itself: number, rank, name, position, main unit and unit (ADR-152). */
    private Map<String, Object> fullPerson(UUID p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.toString());
        jdbc.sql("select display_name from person where id = :id").param("id", p).query(String.class).optional().ifPresent(name -> {
            m.put("name", name);
            m.putAll(employment.who(p));
        });
        return m;
    }

    private List<Map<String, Object>> units(List<UUID> scope) {
        return scope.stream().map(this::ref).toList();
    }

    /** Where each moving unit is stationed now, with the site's current boundary (or marker) for the map. */
    private List<Map<String, Object>> sites(Map<UUID, UUID> current) {
        List<Map<String, Object>> out = new ArrayList<>();
        current.forEach((org, site) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("unit", org.toString());
            m.put("site", siteRef(site));
            m.put("geometry", jdbc.sql("""
                    select ST_AsGeoJSON(coalesce(g.geom, s.marker)) from site s
                      left join site_geometry_version g on g.site_id = s.id and g.version = s.geometry_version where s.id = :id""")
                    .param("id", site).query(String.class).optional().map(json::map).orElse(null));
            out.add(m);
        });
        return out;
    }

    private static Map<String, Object> snapshot(HierarchySnapshot s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestingUnit", s.requestingUnit().toString());
        m.put("path", s.path().stream().map(UUID::toString).toList());
        m.put("externalPath", s.externalPath());
        m.put("takenAt", s.takenAt().toString());
        return m;
    }

    @SuppressWarnings("unchecked")
    private HierarchySnapshot snapshotOf(String text) {
        if (text == null) {
            return null;
        }
        Map<String, Object> m = json.map(text);
        return new HierarchySnapshot(UUID.fromString(m.get("requestingUnit").toString()),
                ((List<Object>) m.get("path")).stream().map(x -> UUID.fromString(x.toString())).toList(),
                ((List<Object>) m.get("externalPath")).stream().map(Object::toString).toList(), Instant.parse(m.get("takenAt").toString()));
    }

    private static List<UUID> uuids(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<UUID> out = new ArrayList<>();
        for (String s : csv.split(",")) {
            out.add(UUID.fromString(s));
        }
        return out;
    }
}
