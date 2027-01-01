package ae.mover.stationing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Json;
import ae.mover.requests.AccessRequestService;

/**
 * The one entry «طلب جديد» and what surrounds it (ADR-045). As in the movement programme, the SERVER answers which actions a
 * person has, for which unit and why not: the page only renders the answer, and each action checks everything again.
 * Also the read-only operational posture, the occupants of a physical site, and the scoped counts of the home page.
 */
@Service
public class RequestHubService {

    /** The rights that open a stationing request (ADR-078: re-stationing and deployment areas are one right; initial stationing is site setup). */
    private static final List<Permission> CREATE = List.of(Permission.CREATE_RESTATIONING, Permission.REQUEST_SITE_REGISTRATION);

    /** A unit stationed nowhere: its initial stationing is recorded with its site in «تهيئة المواقع» (ADR-076, ADR-078). */
    static final String NOT_STATIONED = "لا تمركز حالي للوحدة؛ يُسجَّل تمركزها الأولي من «تهيئة المواقع».";

    static final String NO_STATIONED_UNIT = "لا وحدة ضمن صلاحيتك متمركزة في موقع الآن؛ يُسجَّل تمركزها المبدئي من «تهيئة المواقع».";

    private final JdbcClient jdbc;
    private final Json json;
    private final RestationingChecks checks;
    private final RestationingService requests;
    private final StationingRegister register;
    private final AccessRequestService access;
    private final OperationalPostureReadModel posture;
    private final RequestBoardService board;

    public RequestHubService(JdbcClient jdbc, Json json, RestationingChecks checks, RestationingService requests, StationingRegister register,
                             AccessRequestService access, OperationalPostureReadModel posture, RequestBoardService board) {
        this.jdbc = jdbc;
        this.json = json;
        this.checks = checks;
        this.requests = requests;
        this.register = register;
        this.access = access;
        this.posture = posture;
        this.board = board;
    }

    // ---- eligibility -------------------------------------------------------------------------------------------

    /** NO_STATIONING, DEPLOYMENT_MISSING, DEPLOYMENT_REQUEST_PENDING or DEPLOYMENT_COMPLETE, from the register. */
    public String deploymentState(UUID unit, Instant now) {
        if (checks.effectiveStationing(unit, now) == null) {
            return "NO_STATIONING";
        }
        if (checks.activeAreas(unit, now) >= 2) {
            return "DEPLOYMENT_COMPLETE";
        }
        return requests.openRequest(RestationingChecks.DEPLOYMENT_AREAS, unit, null) != null ? "DEPLOYMENT_REQUEST_PENDING" : "DEPLOYMENT_MISSING";
    }

    private Map<String, Object> action(String action, boolean allowed, String reason, String open) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", action);
        m.put("allowed", allowed);
        m.put("reason", allowed ? null : reason);
        m.put("openRequest", open);
        return m;
    }

    /** What this person may ask for one unit now, each with its reason when not. A right the person lacks reads NOT_AUTHORISED. */
    private List<Map<String, Object>> unitActions(AccessContext ctx, UUID unit, String state, String openDeploymentNumber) {
        List<Map<String, Object>> out = new ArrayList<>();
        // «طلب إعادة التمركز ومناطق الانتشار» opens both (ADR-078)
        if (ctx.canFor(Permission.CREATE_RESTATIONING, unit)) {
            String why = switch (state) {
                case "NO_STATIONING" -> NOT_STATIONED;
                case "DEPLOYMENT_COMPLETE" -> "للوحدة منطقتا انتشار نافذتان.";
                default -> "يوجد طلب منطقة انتشار مفتوح لهذه الوحدة.";
            };
            out.add(action("DEPLOYMENT_AREAS", "DEPLOYMENT_MISSING".equals(state), why, openDeploymentNumber));
            out.add(action("RESTATIONING", !"NO_STATIONING".equals(state), NOT_STATIONED, null));
        }
        if (ctx.canFor(Permission.REQUEST_SITE_REGISTRATION, unit)) {
            out.add(action("SITE_REGISTRATION", true, null, null));
        }
        return out;
    }

    /**
     * The units the hub lists (ADR-170): those stationed somewhere now that this person may ask for, never the whole
     * organisation; and, marked {@code above}, the units over them that are the person's too, which the screens do not list but
     * use to find the one unit that asks for several. Read from the register outwards, so the size of the organisation costs
     * nothing.
     */
    private List<Map<String, Object>> stationedUnits(AccessContext ctx, Instant now) {
        Map<UUID, Boolean> found = new LinkedHashMap<>();
        jdbc.sql("""
                with recursive here as (
                  select distinct s.organization_id as id from org_stationing s
                   where s.valid_from <= :now and (s.valid_to is null or s.valid_to > :now) and s.start_held_at is null),
                up(id, parent_id, path) as (
                  select o.id, o.parent_id, array[o.id] from organization o join here h on h.id = o.id
                  union all
                  select o.id, o.parent_id, up.path || o.id from organization o join up on o.id = up.parent_id where not o.id = any(up.path))
                select distinct o.id, exists (select 1 from here h where h.id = o.id) as stationed
                  from up join organization o on o.id = up.id where o.status = 'ACTIVE'""")
                .param("now", Db.ts(now)).query((rs, n) -> found.put(Db.uuid(rs, "id"), rs.getBoolean("stationed"))).list();
        Set<UUID> mine = new HashSet<>();
        CREATE.forEach(p -> mine.addAll(ctx.canFor(p, found.keySet())));
        found.keySet().retainAll(mine);
        List<Map<String, Object>> out = requests.unitTree(found.keySet());
        out.forEach(u -> u.put("above", !found.get(UUID.fromString(u.get("id").toString()))));
        return out;
    }

    /** The unit a «طلب اعتماد موقع» is made for: where the person's own right was given, or the head of the organisation. */
    private UUID registeringUnit(AccessContext ctx) {
        return ctx.grants().stream().filter(g -> g.has(Permission.REQUEST_SITE_REGISTRATION) && g.orgId() != null
                        && ctx.canFor(Permission.REQUEST_SITE_REGISTRATION, g.orgId())).map(ae.mover.access.Grant::orgId).findFirst()
                .or(() -> jdbc.sql("select id from organization where parent_id is null and status = 'ACTIVE' order by name").query(UUID.class).list()
                        .stream().filter(u -> ctx.canFor(Permission.REQUEST_SITE_REGISTRATION, u)).findFirst()).orElse(null);
    }

    /** «طلب جديد»: the cards this person has, and for each stationed unit of theirs what may be asked. */
    public Map<String, Object> hub(AccessContext ctx, Instant now) {
        List<Map<String, Object>> listed = stationedUnits(ctx, now);
        // Bulk the per-unit state, site reference and open-DEPLOYMENT_AREAS request in three fixed queries, instead
        // of running up to five statements per unit inside the loop (ADR-094).
        java.util.LinkedHashSet<UUID> unitIds = new java.util.LinkedHashSet<>();
        for (Map<String, Object> u : listed) {
            unitIds.add(UUID.fromString(u.get("id").toString()));
        }
        Map<UUID, OperationalPostureReadModel.UnitRow> state = posture.unitState(unitIds, now);
        java.util.LinkedHashSet<UUID> siteIds = new java.util.LinkedHashSet<>();
        for (OperationalPostureReadModel.UnitRow r : state.values()) {
            if (r.siteId() != null) {
                siteIds.add(r.siteId());
            }
        }
        Map<UUID, OperationalPostureReadModel.SiteRef> sites = posture.siteRefs(siteIds);
        Map<UUID, OperationalPostureReadModel.UnitOpenRequest> openDeploy =
                posture.openRequestByUnit(unitIds, OperationalPostureReadModel.HUB_OPEN_STATES,
                        List.of(RestationingChecks.DEPLOYMENT_AREAS));
        // the areas in force of each unit: a unit holding one area asks for the other alone (owner, 29 Nov 2026)
        Map<UUID, List<Map<String, Object>>> areasInForce = checks.activeAreasOf(unitIds);
        List<Map<String, Object>> units = new ArrayList<>(listed.size());
        for (Map<String, Object> u : listed) {
            UUID id = UUID.fromString(u.get("id").toString());
            OperationalPostureReadModel.UnitRow row = state.get(id);
            OperationalPostureReadModel.UnitOpenRequest open = openDeploy.get(id);
            String stateLabel = row == null ? "NO_STATIONING" : row.deploymentState(open != null);
            Map<String, Object> m = new LinkedHashMap<>(u);
            m.put("state", stateLabel);
            OperationalPostureReadModel.SiteRef site = row == null || row.siteId() == null ? null : sites.get(row.siteId());
            m.put("site", site == null ? null : site.asMap());
            m.put("actions", unitActions(ctx, id, stateLabel, open == null ? null : open.number()));
            m.put("areas", areasInForce.getOrDefault(id, List.of()));
            units.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("units", units);
        out.put("unitsTotal", units.stream().filter(u -> !Boolean.TRUE.equals(u.get("above"))).count());
        List<Map<String, Object>> cards = new ArrayList<>();
        Map<String, Object> mine = access.mine(ctx);
        boolean accessOpen = ((List<?>) mine.get("requests")).stream().anyMatch(r -> Set.of("SUBMITTED", "RETURNED").contains(String.valueOf(((Map<?, ?>) r).get("status"))));
        boolean accessReady = Boolean.TRUE.equals(mine.get("available"));
        cards.add(action("ACCESS_REQUEST", accessReady && !accessOpen,
                !accessReady ? "لم يُفعَّل بعد مسار طلب الصلاحيات؛ راجع مدير النظام." : "لديك طلب صلاحية مفتوح.", null));
        // a right the person does not hold has no card at all
        if (ctx.has(Permission.REQUEST_SITE_REGISTRATION)) {
            UUID asks = registeringUnit(ctx);
            Map<String, Object> card = action("SITE_REGISTRATION", asks != null, "لا وحدة نشطة ضمن صلاحيتك.", null);
            card.put("unit", asks == null ? null : asks.toString());
            cards.add(card);
        }
        if (ctx.has(Permission.CREATE_RESTATIONING)) {
            for (String kind : List.of("DEPLOYMENT_AREAS", "RESTATIONING")) {
                List<Map<String, Object>> offered = units.stream().filter(u -> !Boolean.TRUE.equals(u.get("above")))
                        .flatMap(u -> ((List<?>) u.get("actions")).stream()).map(x -> (Map<String, Object>) cast(x))
                        .filter(x -> kind.equals(x.get("action"))).toList();
                boolean allowed = offered.stream().anyMatch(x -> Boolean.TRUE.equals(x.get("allowed")));
                cards.add(action(kind, allowed, offered.isEmpty() ? NO_STATIONED_UNIT : String.valueOf(offered.get(0).get("reason")), null));
            }
        }
        out.put("actions", cards);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object o) {
        return (Map<String, Object>) o;
    }

    private void requireUnit(AccessContext ctx, UUID unit) {
        if (CREATE.stream().noneMatch(p -> ctx.canFor(p, unit)) && !ctx.canFor(Permission.VIEW, unit) && !ctx.canFor(Permission.VIEW_OPERATIONAL_POSTURE, unit)) {
            throw ApiException.notFound();
        }
    }

    /** One unit's eligibility with the register's shape of its current site: the starting point of a deployment request. */
    public Map<String, Object> unit(AccessContext ctx, UUID unit, Instant now) {
        requireUnit(ctx, unit);
        String state = deploymentState(unit, now);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", unit.toString());
        m.put("name", jdbc.sql("select name from organization where id = :id").param("id", unit).query(String.class).single());
        m.put("state", state);
        m.put("site", currentSite(unit, now));
        String openDeployNumber = requests.openRequest(RestationingChecks.DEPLOYMENT_AREAS, unit, null);
        m.put("actions", unitActions(ctx, unit, state, openDeployNumber));
        return m;
    }

    private Map<String, Object> siteRef(UUID site) {
        return jdbc.sql("""
                select s.id, s.code, s.name, s.lat, s.lng, coalesce(g.geojson::text, case when s.marker is not null then ST_AsGeoJSON(s.marker) end) as geo
                  from site s left join site_geometry_version g on g.site_id = s.id and g.version = s.geometry_version where s.id = :id""")
                .param("id", site).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("code", rs.getString("code"));
                    m.put("name", rs.getString("name"));
                    m.put("lat", rs.getObject("lat"));
                    m.put("lng", rs.getObject("lng"));
                    m.put("geometry", rs.getString("geo") == null ? null : json.map(rs.getString("geo")));
                    return m;
                }).optional().orElse(null);
    }

    private Map<String, Object> currentSite(UUID unit, Instant now) {
        UUID site = checks.currentSites(List.of(unit), now).get(unit);
        return site == null ? null : siteRef(site);
    }

    // ---- a physical site: one object, its occupants told apart -------------------------------------------------

    /** Stationed units and linked units of one site, apart. Units this person may not read are counted, never named. */
    public Map<String, Object> occupants(AccessContext ctx, UUID site, Instant now) {
        List<StationingRegister.StationingRecord> stationed = register.current(ctx, null, site, now);
        List<StationingRegister.SiteLinkRecord> linked = register.links(ctx, site, null, false);
        long total = jdbc.sql("""
                select count(distinct organization_id) from org_stationing where site_id = :s and valid_from <= :now and (valid_to is null or valid_to > :now)""")
                .param("s", site).param("now", Db.ts(now)).query(Long.class).single();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stationed", stationed.stream().map(r -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("orgId", r.orgId().toString());
            x.put("orgName", r.orgName());
            return x;
        }).toList());
        m.put("linked", linked.stream().map(l -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", l.id().toString());
            x.put("orgId", l.orgId().toString());
            x.put("orgName", l.orgName());
            x.put("reason", l.reason());
            return x;
        }).toList());
        m.put("otherStationed", Math.max(0, total - stationed.stream().map(StationingRegister.StationingRecord::orgId).distinct().count()));
        return m;
    }

    // ---- operational posture: read only -----------------------------------------------------------------------

    /**
     * «متابعة الموقف العملياتي»: each unit the right reaches with where it is stationed, its kind and end, its own deployment
     * areas and the state of a request in progress. A unit outside the reach sharing its site is counted, never named.
     * Nothing here changes anything, and holding this right opens no action.
     */
    public Map<String, Object> posture(AccessContext ctx, Instant now) {
        if (!ctx.has(Permission.VIEW_OPERATIONAL_POSTURE)) {
            throw ApiException.forbidden("يحتاج صلاحية «متابعة الموقف العملياتي».");
        }
        Set<UUID> reach = requests.reach(ctx, Permission.VIEW_OPERATIONAL_POSTURE);
        List<Map<String, Object>> tree = requests.unitTree(reach);
        // Bulk read-model behind the posture (ADR-094): a small fixed set of SQL statements that does not grow with
        // the authorised unit count. The previous per-unit loop (~8 queries per unit × up to 500 units) is gone.
        return posture.posture(ctx, now, reach, tree, requests);
    }

    /**
     * Site-Hub summary overview (ADR-094 Gate 2 §C): compact aggregates per site, a one-line summary and totals.
     * No per-unit records in the response — the operator drills in to lazy endpoints for details.
     */
    public Map<String, Object> postureOverview(AccessContext ctx, Instant now) {
        if (!ctx.has(Permission.VIEW_OPERATIONAL_POSTURE)) {
            throw ApiException.forbidden("يحتاج صلاحية «متابعة الموقف العملياتي».");
        }
        return posture.overview(ctx, now, requests.reach(ctx, Permission.VIEW_OPERATIONAL_POSTURE));
    }

    /** The units in this person's reach with no place now (ADR-169). */
    public List<Map<String, Object>> postureUnplaced(AccessContext ctx, Instant now) {
        if (!ctx.has(Permission.VIEW_OPERATIONAL_POSTURE)) {
            throw ApiException.forbidden("يحتاج صلاحية «متابعة الموقف العملياتي».");
        }
        return posture.unplaced(requests.reach(ctx, Permission.VIEW_OPERATIONAL_POSTURE), now);
    }

    /** One site's units + compact statuses + visible pending summaries (ADR-094 Gate 2 §D). */
    public Map<String, Object> postureSite(AccessContext ctx, UUID siteId, Instant now) {
        return posture.siteDetail(ctx, siteId, now, requests.reach(ctx, Permission.VIEW_OPERATIONAL_POSTURE), requests);
    }

    /** One unit's full posture — site geometry + areas + open request (ADR-094 Gate 2 §E). */
    public Map<String, Object> postureUnit(AccessContext ctx, UUID unitId, Instant now) {
        return posture.unitDetail(ctx, unitId, now);
    }

    /** One pending request's proposal geometry (ADR-094 Gate 2 §F). */
    public Map<String, Object> postureRequest(AccessContext ctx, UUID requestId) {
        return posture.requestGeometry(ctx, requestId, requests);
    }

    // ---- one list, and the counts of the home page --------------------------------------------------------------

    /** Every request this person may see, each with its type: stationing requests and permission requests, told apart. */
    public List<Map<String, Object>> overview(AccessContext ctx, String filter) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : requests.list(ctx, null)) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("type", r.get("purpose"));
            items.add(m);
        }
        Map<String, Object> mine = access.mine(ctx);
        for (Object o : (List<?>) mine.get("requests")) {
            Map<String, Object> r = cast(o);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("number", r.get("number"));
            m.put("type", "ACCESS");
            m.put("state", r.get("status"));
            m.put("stateLabel", r.get("statusLabel"));
            m.put("updatedAt", r.get("submittedAt"));
            m.put("requestingUnit", Map.of("name", String.valueOf(r.get("unit"))));
            m.put("mine", true);
            m.put("myTurn", false);
            items.add(m);
        }
        for (Map<String, Object> t : ctx.has(Permission.REVIEW) ? access.inbox(ctx) : List.<Map<String, Object>>of()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.get("requestId"));
            m.put("number", t.get("number"));
            m.put("type", "ACCESS");
            m.put("state", "SUBMITTED");
            m.put("stateLabel", Boolean.TRUE.equals(t.get("final")) ? "بانتظار الاعتماد النهائي" : "بانتظار التوصية");
            m.put("updatedAt", t.get("submittedAt"));
            m.put("requestingUnit", Map.of("name", String.valueOf(t.get("unit"))));
            m.put("person", t.get("person"));
            m.put("mine", false);
            m.put("myTurn", true);
            m.put("accessFinal", t.get("final"));
            items.add(m);
        }
        String f = filter == null || filter.isBlank() ? "ALL" : filter;
        return items.stream().filter(m -> switch (f) {
            case "ACCESS" -> "ACCESS".equals(m.get("type"));
            case "SITE" -> RestationingChecks.SITE_REGISTRATION.equals(m.get("type"));
            case "INITIAL" -> RestationingChecks.INITIAL_STATIONING.equals(m.get("type"));
            case "DEPLOYMENT" -> RestationingChecks.DEPLOYMENT_AREAS.equals(m.get("type"));
            case "RESTATIONING" -> RestationingChecks.RESTATIONING.equals(m.get("type"));
            case "MY_TURN" -> Boolean.TRUE.equals(m.get("myTurn")) || Boolean.TRUE.equals(m.get("fyiPending")) || Boolean.TRUE.equals(m.get("activatable"));
            case "UNIT_OPERATIONS" -> "UNIT_OPERATIONS".equals(m.get("currentStageKind")) && "UNDER_REVIEW".equals(m.get("state"));
            case "FINAL" -> "FINAL".equals(m.get("currentStageKind")) && "UNDER_REVIEW".equals(m.get("state"));
            case "FYI" -> Boolean.TRUE.equals(m.get("fyi"));
            default -> true;
        }).toList();
    }

    /** The cards of the home page: counted only over what this person's rights reach, and absent for what they cannot act on. */
    public List<Map<String, Object>> homeCards(AccessContext ctx, Instant now) {
        // counted over every request that waits, not over a list of the newest (ADR-173)
        List<String> waits = requests.waitingFor(ctx).values().stream().map(RestationingService.Waiting::kind).toList();
        List<Map<String, Object>> out = new ArrayList<>();
        if (ctx.has(Permission.REVIEW)) {
            List<Map<String, Object>> asked = access.inbox(ctx);
            long last = asked.stream().filter(i -> Boolean.TRUE.equals(i.get("final"))).count();
            card(out, "ACCESS_REVIEW", "بانتظار توصية صلاحية", asked.size() - last, "#accessInbox");
            card(out, "ACCESS_FINAL", "بانتظار اعتمادي للصلاحيات", last, "#accessInbox");
        }
        // a request returned to its requester is his to correct, not to approve (owner, 29 Nov 2026): a card of its own
        long turn = waits.stream().filter(k -> !"REQUESTER".equals(k) && !"PAUSED".equals(k)).count();
        // «معتمد طلبات الصلاحية» approves permission requests only: no card of these requests for him (owner, 28 Dec 2026)
        if (turn > 0 || ctx.has(Permission.APPROVE_HIERARCHY)) {
            card(out, "MY_TURN", "بانتظار اعتمادي", turn, "#allRequests");
        }
        long returned = waits.stream().filter("REQUESTER"::equals).count();
        if (returned > 0) {
            card(out, "RETURNED_TO_ME", "أُعيدت إليّ للتعديل", returned, "#allRequests");
        }
        if (ctx.has(Permission.DECIDE_UNIT_OPERATIONS)) {
            card(out, "UNIT_OPERATIONS", "بانتظار اعتماد عمليات الوحدة", waits.stream().filter("UNIT_OPERATIONS"::equals).count(), "#allRequests");
        }
        if (ctx.has(Permission.FINAL_APPROVE_STATIONING)) {
            card(out, "FINAL", "بانتظار الاعتماد النهائي", waits.stream().filter("FINAL"::equals).count(), "#allRequests");
        }
        long fyi = requests.fyiCount(ctx);
        if (fyi > 0) {
            card(out, "FYI", "طلبات للعلم", fyi, "#allRequests");
        }
        // what the posture follows, and the units whose deployment areas this person may ask for — a grant over everything aside
        // (the system administrator's own request right, ADR-073, is not a duty to follow every unit)
        Set<UUID> reach = new HashSet<>(requests.reach(ctx, Permission.VIEW_OPERATIONAL_POSTURE));
        if (!ctx.canEverywhere(Permission.CREATE_RESTATIONING)) {
            reach.addAll(requests.reach(ctx, Permission.CREATE_RESTATIONING));
        }
        if (!reach.isEmpty()) {
            Map<String, Object> c = jdbc.sql("""
                    with u as (select unnest(string_to_array(:ids, ',')::uuid[]) as id),
                    eff as (
                      select distinct on (s.organization_id) s.organization_id, s.id from org_stationing s
                       where s.organization_id in (select id from u) and s.valid_from <= :now and (s.valid_to is null or s.valid_to > :now) and s.start_held_at is null
                       order by s.organization_id, case s.kind when 'TEMPORARY' then 0 else 1 end)
                    select (select count(*) from u where id not in (select organization_id from eff)) as none,
                           (select count(*) from eff where (select count(*) from deployment_area a where a.stationing_id = eff.id and a.state = 'ACTIVE') < 2) as noareas""")
                    .param("ids", Db.ids(List.copyOf(reach))).param("now", Db.ts(now)).query().singleRow();
            card(out, "NO_STATIONING", "وحدات بلا تمركز معتمد", ((Number) c.get("none")).longValue(), "#newRequest");
            card(out, "NO_DEPLOYMENT", "وحدات بلا مناطق انتشار", ((Number) c.get("noareas")).longValue(), "#newRequest");
        }
        long moving = board.count(ctx, RestationingChecks.RESTATIONING, List.of("UNDER_REVIEW", "APPROVED_NOT_ACTIVATED"));
        if (moving > 0 || ctx.has(Permission.CREATE_RESTATIONING)) {
            card(out, "RESTATIONING", "طلبات إعادة تمركز جارية", moving, "#allRequests");
        }
        return out;
    }

    private static void card(List<Map<String, Object>> out, String key, String label, long value, String href) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("value", value);
        m.put("href", href);
        out.add(m);
    }
}
