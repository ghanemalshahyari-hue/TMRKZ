package ae.mover.stationing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Json;
import ae.mover.stationing.DeploymentRules.LegCheck;
import ae.mover.stationing.DeploymentRules.LegStatus;
import ae.mover.stationing.RestationingContent.OccupantDecision;
import ae.mover.stationing.RouteDerivation.CrossBranchInclusion;
import ae.mover.stationing.RouteDerivation.RouteStage;
import ae.mover.stationing.TerrainClassifier.TerrainAssessment;
import ae.mover.stationing.TerrainRule.TerrainDecision;

/**
 * Everything a re-stationing request must satisfy before it is submitted (Model V3 §1, §4): validation against the
 * administrator's policy version, never a recommendation. Occupied geography comes from authoritative records only —
 * the stationing of units that stay and active reservations — and a site every stationed unit leaves is not a conflict;
 * a site link never occupies (O-15). Deployment distances are measured centre to centre (O-04) with the terrain
 * allowance on the maximum (O-06); occupied ground under a deployment area is a hard block (O-08).
 */
@Component
public class RestationingChecks {

    private static final String GEOM = "ST_SetSRID(ST_GeomFromGeoJSON(%s), 4326)";

    /** One deployment leg: site → primary, primary → alternative. */
    /** @param areaWarning an area above its maximum that the policy lets through, for the final approver (ADR-116); else null */
    public record Leg(String leg, String label, LegCheck check, TerrainAssessment terrain, List<String> conflicts, String areaWarning,
                      Double areaM2, Double minAreaM2, Double maxAreaM2) {

        public Leg(String leg, String label, LegCheck check, TerrainAssessment terrain, List<String> conflicts) {
            this(leg, label, check, terrain, conflicts, null, null, null, null);
        }
    }

    /** A unit of another branch stationed at an affected site, with whether the requester's branch must decide it. */
    public record Occupant(UUID unit, String name, UUID siteId, String siteName, boolean decisionRequired, String decision) {
    }

    public record Result(List<String> problems, Double siteAreaM2, double maxFootprintAreaM2, List<String> siteConflicts,
                         List<Leg> legs, List<Occupant> otherBranch, List<RouteStage> route, boolean needsDistanceException,
                         Map<UUID, UUID> currentSites) {
        public boolean ok() {
            return problems.isEmpty();
        }

        /** The proposed site's area is beyond the policy's maximum: a flag for the approvers, not a refusal (ADR-087). */
        public boolean areaOverMax() {
            return siteAreaM2 != null && siteAreaM2 > maxFootprintAreaM2 + 0.5;
        }
    }

    private final JdbcClient jdbc;
    private final Json json;
    private final GeoMeasure geo;
    private final TerrainClassifier terrain;
    private final OrgHierarchy hierarchy;

    public RestationingChecks(JdbcClient jdbc, Json json, GeoMeasure geo, TerrainClassifier terrain, OrgHierarchy hierarchy) {
        this.jdbc = jdbc;
        this.json = json;
        this.geo = geo;
        this.terrain = terrain;
        this.hierarchy = hierarchy;
    }

    /** The checks of a request by its purpose (ADR-045): one set of rules for geometry, distance, terrain and the route. */
    public Result evaluate(String purpose, UUID requestingUnit, RestationingContent c, StationingPolicy policy, int policyVersion, Instant now) {
        return evaluate(purpose, requestingUnit, c, policy, policyVersion, now, null);
    }

    /** With the type's own activated path when it has one (ADR-046); otherwise the policy's route. */
    public Result evaluate(String purpose, UUID requestingUnit, RestationingContent c, StationingPolicy policy, int policyVersion, Instant now, StationingRoutes.RouteRule path) {
        StationingRoutes.RouteRule rule = path != null ? path : new StationingRoutes.RouteRule(policy.routing(), policy.approvalStages());
        return switch (purpose == null ? RESTATIONING : purpose) {
            case INITIAL_STATIONING -> evaluateInitial(requestingUnit, c, policy, policyVersion, now, rule);
            case DEPLOYMENT_AREAS -> evaluateDeployment(requestingUnit, c, policy, policyVersion, now, rule);
            case SITE_REGISTRATION -> evaluateSiteRegistration(requestingUnit, c, policy, now, rule);
            default -> {
                Result r = evaluate(requestingUnit, c, policy, policyVersion, now, rule);
                // a re-stationing starts from where the unit is: a unit stationed nowhere asks for its initial stationing
                Map<UUID, UUID> at = currentSites(c.scope(), now);
                List<UUID> nowhere = c.scope().stream().filter(u -> !at.containsKey(u)).toList();
                if (nowhere.isEmpty()) {
                    yield r;
                }
                List<String> problems = new ArrayList<>(r.problems());
                problems.add("لا تمركز حالي للوحدات: " + join(nowhere, names(nowhere)) + " — يُسجَّل تمركزها الأولي من «تهيئة المواقع».");
                yield new Result(problems, r.siteAreaM2(), r.maxFootprintAreaM2(), r.siteConflicts(), r.legs(), r.otherBranch(), r.route(),
                        r.needsDistanceException(), r.currentSites());
            }
        };
    }

    public static final String RESTATIONING = "RESTATIONING";
    public static final String INITIAL_STATIONING = "INITIAL_STATIONING";
    public static final String DEPLOYMENT_AREAS = "DEPLOYMENT_AREAS";
    public static final String SITE_REGISTRATION = "SITE_REGISTRATION";

    private List<RouteStage> routeOf(List<OrgUnit> path, StationingPolicy policy, StationingRoutes.RouteRule rule) {
        return RouteDerivation.route(path, rule.routing(), policy.crossBranch(), List.of(), rule.stages());
    }

    private void routeAndReason(List<RouteStage> route, RestationingContent c, List<String> problems) {
        if (c.reason().trim().length() < 5) {
            problems.add("سبب الطلب مطلوب (5 أحرف على الأقل).");
        }
        if (!RouteDerivation.complete(route)) {
            problems.add("لم يُشتق مسار اعتماد كامل من هيكل الوحدة الطالبة والإعداد (لا مرحلة نهائية).");
        }
    }

    /** The units of a request: explicit, known and inside the requesting unit's branch. Nothing is inferred from the tree. */
    private Map<UUID, String> scopeInBranch(UUID requestingUnit, RestationingContent c, List<String> problems) {
        if (c.scope().isEmpty()) {
            problems.add("لم تُحدد أي وحدة.");
        }
        Map<UUID, String> names = names(c.scope());
        if (c.scope().stream().anyMatch(u -> !names.containsKey(u))) {
            problems.add("وحدات غير موجودة أو موقوفة في الطلب.");
        }
        List<UUID> outside = c.scope().stream().filter(u -> names.containsKey(u) && !under(u, requestingUnit)).toList();
        if (!outside.isEmpty()) {
            problems.add("وحدات خارج فرع الوحدة الطالبة: " + join(outside, names));
        }
        return names;
    }

    /** The register's own shape of a site as GeoJSON text: its boundary, else its marker. Null when it has neither or is retired. */
    public String siteGeoJson(UUID site) {
        return jdbc.sql("""
                select coalesce(g.geojson::text, case when s.marker is not null then ST_AsGeoJSON(s.marker) end)
                  from site s left join site_geometry_version g on g.site_id = s.id and g.version = s.geometry_version
                 where s.id = :id and s.status = 'ACTIVE'""").param("id", site).query(String.class).optional().orElse(null);
    }

    /**
     * طلب تمركز أولي, as requests of this kind were checked until ADR-078 (initial stationing is site setup now): kept so an old
     * request still shows its checks. Units stationed nowhere, on an existing site; the shared site's own ground is no conflict.
     */
    private Result evaluateInitial(UUID requestingUnit, RestationingContent c, StationingPolicy policy, int policyVersion, Instant now, StationingRoutes.RouteRule rule) {
        List<String> problems = new ArrayList<>();
        List<OrgUnit> path = hierarchy.path(requestingUnit);
        if (path.isEmpty()) {
            throw ApiException.validation("الوحدة الطالبة غير موجودة.");
        }
        Map<UUID, String> names = scopeInBranch(requestingUnit, c, problems);
        Map<UUID, UUID> current = currentSites(c.scope(), now);
        if (!current.isEmpty()) {
            problems.add("للوحدات تمركز حالي؛ يبدأ طلبها بإعادة التمركز: " + join(List.copyOf(current.keySet()), names));
        }
        if (c.temporary()) {
            problems.add("التمركز الأولي دائم؛ التمركز المؤقت يحتاج تمركزاً دائماً يعود إليه.");
        }
        String siteGeo = c.existingSite() == null ? null : siteGeoJson(c.existingSite());
        if (c.existingSite() == null) {
            problems.add("اختر موقعاً مسجلاً؛ وإن لم يكن مسجلاً فابدأ بطلب اعتماد موقع.");
        } else if (siteGeo == null) {
            problems.add("الموقع المختار غير نشط أو بلا موقع على الخريطة.");
        }
        problems.addAll(DeploymentRules.pair(StationingPolicy.DeploymentRequirement.OPTIONAL, c.primary() != null, c.alternative() != null));
        List<Leg> legs = new ArrayList<>();
        String primaryGeo = c.primary() == null ? null : json.write(c.primary());
        legs.add(leg("primary", "منطقة الانتشار الرئيسية", policy.primary(), siteGeo, primaryGeo, c, policy, policyVersion, now, problems));
        legs.add(leg("alternative", "منطقة الانتشار الفرعية", policy.alternative(), primaryGeo, c.alternative() == null ? null : json.write(c.alternative()), c, policy, policyVersion, now, problems));
        boolean exception = legs.stream().anyMatch(l -> l.check().status() == LegStatus.NEEDS_EXCEPTION);
        List<RouteStage> route = routeOf(path, policy, rule);
        routeAndReason(route, c, problems);
        return new Result(problems, null, policy.maxFootprintAreaM2(), List.of(), legs, List.of(), route, exception, current);
    }

    /** طلب منطقة انتشار: both areas for one unit, measured from where that unit is authoritatively stationed now. */
    private Result evaluateDeployment(UUID requestingUnit, RestationingContent c, StationingPolicy policy, int policyVersion, Instant now, StationingRoutes.RouteRule rule) {
        List<String> problems = new ArrayList<>();
        List<OrgUnit> path = hierarchy.path(requestingUnit);
        if (path.isEmpty()) {
            throw ApiException.validation("الوحدة الطالبة غير موجودة.");
        }
        scopeInBranch(requestingUnit, c, problems);
        if (c.scope().size() > 1) {
            problems.add("طلب منطقة الانتشار لوحدة واحدة؛ لكل وحدة مناطقها حتى لو تشاركت الموقع.");
        }
        Map<UUID, UUID> current = currentSites(c.scope(), now);
        String siteGeo = null;
        Map<String, String> active = Map.of();
        if (!c.scope().isEmpty()) {
            UUID unit = c.scope().get(0);
            UUID at = current.get(unit);
            if (at == null) {
                problems.add("لا تمركز حالي للوحدة؛ يُسجَّل تمركزها الأولي من «تهيئة المواقع».");
            } else {
                siteGeo = siteGeoJson(at);
                active = activeAreaShapes(unit, now);
                if (active.size() >= 2) {
                    problems.add("للوحدة منطقتا انتشار نافذتان بالفعل.");
                }
            }
        }
        // a unit holding one area asks for the other alone — an area refused at the final approval (owner, 29 Nov 2026); an area
        // of a kind already in force is not asked for again
        if (c.primary() != null && active.containsKey("PRIMARY")) {
            problems.add("للوحدة منطقة انتشار رئيسية نافذة؛ اطلب الفرعية وحدها.");
        }
        if (c.alternative() != null && active.containsKey("ALTERNATIVE")) {
            problems.add("للوحدة منطقة انتشار فرعية نافذة؛ اطلب الرئيسية وحدها.");
        }
        if (c.primary() == null && c.alternative() == null) {
            problems.add("منطقتا الانتشار الرئيسية والفرعية مطلوبتان في هذا الطلب.");
        } else if ((c.primary() == null && !active.containsKey("PRIMARY")) || (c.alternative() == null && !active.containsKey("ALTERNATIVE"))) {
            problems.add(active.isEmpty() ? "منطقتا الانتشار الرئيسية والفرعية مطلوبتان في هذا الطلب."
                    : "أكمل المنطقة الناقصة: " + (c.primary() == null ? "منطقة الانتشار الرئيسية" : "منطقة الانتشار الفرعية") + ".");
        }
        List<Leg> legs = new ArrayList<>();
        // the area in force stands in for the one not asked for: the sub area is measured from the main area in force, and so on
        String primaryGeo = c.primary() != null ? json.write(c.primary()) : active.get("PRIMARY");
        String alternativeGeo = c.alternative() != null ? json.write(c.alternative()) : active.get("ALTERNATIVE");
        legs.add(leg("primary", "منطقة الانتشار الرئيسية", policy.primary(), siteGeo, primaryGeo, c, policy, policyVersion, now, problems));
        legs.add(leg("alternative", "منطقة الانتشار الفرعية", policy.alternative(), primaryGeo, alternativeGeo, c, policy, policyVersion, now, problems));
        boolean exception = legs.stream().anyMatch(l -> l.check().status() == LegStatus.NEEDS_EXCEPTION);
        List<RouteStage> route = routeOf(path, policy, rule);
        routeAndReason(route, c, problems);
        return new Result(problems, null, policy.maxFootprintAreaM2(), List.of(), legs, List.of(), route, exception, current);
    }

    /** طلب اعتماد موقع: a physical site registered once. An overlap with a registered site is reported and blocks, never merged. */
    private Result evaluateSiteRegistration(UUID requestingUnit, RestationingContent c, StationingPolicy policy, Instant now, StationingRoutes.RouteRule rule) {
        List<String> problems = new ArrayList<>();
        List<OrgUnit> path = hierarchy.path(requestingUnit);
        if (path.isEmpty()) {
            throw ApiException.validation("الوحدة الطالبة غير موجودة.");
        }
        RestationingContent.SiteInfo info = c.siteInfo();
        if (info == null || blank(info.name()) || blank(info.code()) || blank(info.kind())) {
            problems.add("أكمل اسم الموقع ورمزه وتصنيفه.");
        } else if (jdbc.sql("select count(*) from site where code = :c").param("c", info.code().trim()).query(Long.class).single() > 0) {
            problems.add("رمز الموقع مستخدم لموقع مسجل.");
        }
        List<String> duplicates = List.of();
        if (c.site() == null || c.site().geometry() == null) {
            problems.add("حدد الموقع على الخريطة.");
        } else {
            String g = json.write(c.site().geometry());
            String shape = "Point".equals(c.site().geometry().get("type")) ? pointProblem(g) : siteProblem(g);
            if (shape != null) {
                problems.add("حدود الموقع: " + shape);
            } else {
                duplicates = overlappingSites(g, info == null ? null : info.parentId());
                if (!duplicates.isEmpty()) {
                    problems.add("يتداخل مع موقع مسجل: " + String.join("، ", duplicates) + " — استخدم الموقع المسجل أو اطلب ربط وحدتك به، بدل تسجيله مرة أخرى.");
                }
            }
        }
        List<RouteStage> route = routeOf(path, policy, rule);
        routeAndReason(route, c, problems);
        return new Result(problems, null, policy.maxFootprintAreaM2(), duplicates, List.of(), List.of(), route, false, Map.of());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private String pointProblem(String geoJson) {
        try {
            return "POINT".equals(jdbc.sql("select GeometryType(" + GEOM.formatted(":g") + ")").param("g", geoJson).query(String.class).single())
                    ? null : "نقطة غير صالحة.";
        } catch (RuntimeException e) {
            return "هندسة غير مقروءة.";
        }
    }

    /** Registered active sites a geometry overlaps, leaving out its chosen parent and the parent's own parents. */
    public List<String> overlappingSites(String geoJson, UUID parent) {
        return jdbc.sql("""
                with recursive up(id, parent_id) as (
                  select id, parent_id from site where id = cast(:parent as uuid)
                  union all select s.id, s.parent_id from site s join up on s.id = up.parent_id)
                select s.name from site s
                  left join site_geometry_version g on g.site_id = s.id and g.version = s.geometry_version
                 where s.status = 'ACTIVE' and s.id not in (select id from up) and coalesce(g.geom, s.marker) is not null
                   and ST_Intersects(coalesce(g.geom, s.marker), """ + GEOM.formatted(":g") + """
                ) order by s.name""").param("parent", parent == null ? null : parent.toString()).param("g", geoJson).query(String.class).list();
    }

    /** The record through which a unit is stationed now (an active temporary overlays the permanent), or null. */
    public UUID effectiveStationing(UUID unit, Instant now) {
        return jdbc.sql("""
                select id from org_stationing where organization_id = :u and valid_from <= :now and (valid_to is null or valid_to > :now)
                   and start_held_at is null order by case kind when 'TEMPORARY' then 0 else 1 end limit 1""")
                .param("u", unit).param("now", Db.ts(now)).query(UUID.class).optional().orElse(null);
    }

    /** The deployment areas in force where a unit is stationed now, by role (PRIMARY, ALTERNATIVE), as GeoJSON. */
    public Map<String, String> activeAreaShapes(UUID unit, Instant now) {
        UUID st = effectiveStationing(unit, now);
        Map<String, String> out = new java.util.LinkedHashMap<>();
        if (st != null) {
            jdbc.sql("select role, ST_AsGeoJSON(geom) as g from deployment_area where stationing_id = :s and state = 'ACTIVE' order by role desc")
                    .param("s", st).query((rs, n) -> out.put(rs.getString("role"), rs.getString("g"))).list();
        }
        return out;
    }

    /** The deployment areas in force of several units at once, by unit: role and GeoJSON (the request hub's list). */
    public Map<UUID, List<Map<String, Object>>> activeAreasOf(java.util.Collection<UUID> units) {
        Map<UUID, List<Map<String, Object>>> out = new java.util.HashMap<>();
        if (units.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                select organization_id, role, ST_AsGeoJSON(geom) as g from deployment_area
                 where state = 'ACTIVE' and organization_id = any(string_to_array(:ids, ',')::uuid[]) order by role desc""")
                .param("ids", Db.ids(units)).query((rs, n) -> {
                    Map<String, Object> a = new java.util.LinkedHashMap<>();
                    a.put("role", rs.getString("role"));
                    a.put("geometry", json.map(rs.getString("g")));
                    return out.computeIfAbsent(Db.uuid(rs, "organization_id"), k -> new ArrayList<>()).add(a);
                }).list();
        return out;
    }

    /** The roles of the deployment areas in force where a unit is stationed now. */
    public java.util.Set<String> activeAreaRoles(UUID unit, Instant now) {
        return activeAreaShapes(unit, now).keySet();
    }

    /** How many deployment areas are in force for where a unit is stationed now. */
    public long activeAreas(UUID unit, Instant now) {
        UUID st = effectiveStationing(unit, now);
        return st == null ? 0 : jdbc.sql("select count(*) from deployment_area where stationing_id = :s and state = 'ACTIVE'")
                .param("s", st).query(Long.class).single();
    }

    public Result evaluate(UUID requestingUnit, RestationingContent c, StationingPolicy policy, int policyVersion, Instant now) {
        return evaluate(requestingUnit, c, policy, policyVersion, now, new StationingRoutes.RouteRule(policy.routing(), policy.approvalStages()));
    }

    public Result evaluate(UUID requestingUnit, RestationingContent c, StationingPolicy policy, int policyVersion, Instant now, StationingRoutes.RouteRule rule) {
        List<String> problems = new ArrayList<>();
        List<OrgUnit> path = hierarchy.path(requestingUnit);
        if (path.isEmpty()) {
            throw ApiException.validation("الوحدة الطالبة غير موجودة.");
        }
        // units: explicit, inside the requesting unit's branch unless explicitly included (O-03)
        if (c.scope().isEmpty()) {
            problems.add("لم تُحدد أي وحدة تنتقل.");
        }
        Map<UUID, String> names = names(c.scope());
        List<UUID> unknown = c.scope().stream().filter(u -> !names.containsKey(u)).toList();
        if (!unknown.isEmpty()) {
            problems.add("وحدات غير موجودة أو موقوفة في الطلب: " + unknown.size());
        }
        List<UUID> outside = c.scope().stream().filter(u -> names.containsKey(u) && !under(u, requestingUnit)).toList();
        List<UUID> notIncluded = outside.stream().filter(u -> c.decision(u) != OccupantDecision.INCLUDED).toList();
        if (!notIncluded.isEmpty()) {
            problems.add("وحدات خارج فرع الوحدة الطالبة: " + join(notIncluded, names));
        }
        List<UUID> included = outside.stream().filter(u -> c.decision(u) == OccupantDecision.INCLUDED).toList();
        if (!included.isEmpty() && !policy.crossBranch().allowed()) {
            problems.add("ضم وحدة من فرع آخر غير مسموح في السياسة السارية.");
        }
        // kind and duration
        if (!Set.of(RestationingContent.PERMANENT, RestationingContent.TEMPORARY).contains(c.kind())) {
            problems.add("نوع التمركز دائم أو مؤقت.");
        }
        // a permanent move takes effect at activation; a temporary one at its approved start
        if (c.temporary() && c.start() == null) {
            problems.add("حدد تاريخ بدء التمركز المؤقت.");
        }
        if (c.temporary() && (c.end() == null || c.start() != null && !c.end().isAfter(c.start()))) {
            problems.add("التمركز المؤقت يحتاج نهاية بعد بدايته.");
        }
        if (c.temporary() && c.end() != null && !c.end().isAfter(now)) {
            problems.add("نهاية التمركز المؤقت في الماضي.");
        }
        Map<UUID, UUID> current = currentSites(c.scope(), now);
        if (c.temporary()) {
            List<UUID> noBase = c.scope().stream().filter(u -> names.containsKey(u) && permanentSite(u, now) == null).toList();
            if (!noBase.isEmpty()) {
                problems.add("لا تمركز دائم حالياً للوحدات (يُحفظ أثناء المؤقت ويُعاد إليه): " + join(noBase, names));
            }
        }
        // the one proposed site
        Double area = null;
        double maxFootprint = policy.maxFootprintAreaM2();
        List<String> siteConflicts = List.of();
        String siteGeo = null;
        if (c.site() == null || c.site().geometry() == null) {
            problems.add("لم يُحدد موقع إعادة التمركز.");
        } else {
            siteGeo = json.write(c.site().geometry());
            String shapeProblem = siteProblem(siteGeo);
            if (shapeProblem != null) {
                problems.add("حدود الموقع المقترح: " + shapeProblem);
                siteGeo = null;
            } else {
                area = geo.areaM2(siteGeo);
                maxFootprint = maxFootprintFor(siteGeo, policy, policyVersion);
                // beyond the maximum the request still goes: flagged on every stage, decided by its final approver, who may
                // return it to reorganise the area (owner, 17 Nov 2026; ADR-087) — as a distance beyond the range (ADR-078)
                siteConflicts = occupiedIntersecting(siteGeo, c.scope(), now);
                if (!siteConflicts.isEmpty()) {
                    problems.add("الموقع المقترح يتداخل مع: " + String.join("، ", siteConflicts));
                }
            }
        }
        // deployment areas: a complete pair or none, distances, terrain, occupied ground
        problems.addAll(DeploymentRules.pair(policy.deploymentRequirement(), c.primary() != null, c.alternative() != null));
        List<Leg> legs = new ArrayList<>();
        String primaryGeo = c.primary() == null ? null : json.write(c.primary());
        String alternativeGeo = c.alternative() == null ? null : json.write(c.alternative());
        legs.add(leg("primary", "منطقة الانتشار الرئيسية", policy.primary(), siteGeo, primaryGeo, c, policy, policyVersion, now, problems));
        legs.add(leg("alternative", "منطقة الانتشار الفرعية", policy.alternative(), primaryGeo, alternativeGeo, c, policy, policyVersion, now,
                problems));
        boolean exception = legs.stream().anyMatch(l -> l.check().status() == LegStatus.NEEDS_EXCEPTION);
        // units of another branch at the affected sites (O-03): an explicit decision where the requester's branch is
        // responsible for the site
        List<Occupant> others = otherBranch(requestingUnit, c, current, now);
        for (Occupant o : others) {
            if (o.decisionRequired() && o.decision() == null) {
                problems.add("حدّد معالجة الوحدة من فرع آخر: " + o.name());
            }
        }
        if (c.reason().trim().length() < 5) {
            problems.add("سبب الطلب مطلوب (5 أحرف على الأقل).");
        }
        // the route from the requesting unit (O-07, O-09) must reach the configured final stage
        List<CrossBranchInclusion> inclusions = included.stream().map(u -> inclusion(u, names.get(u), current.get(u), now)).toList();
        List<RouteStage> route = RouteDerivation.route(path, rule.routing(), policy.crossBranch(), inclusions, rule.stages());
        if (!RouteDerivation.complete(route)) {
            problems.add("لم يُشتق مسار اعتماد كامل من هيكل الوحدة الطالبة والإعداد (لا مرحلة نهائية).");
        }
        return new Result(problems, area, maxFootprint, siteConflicts, legs, others, route, exception, current);
    }

    /**
     * The checks of an extension (D10): the units, site and deployment areas are the temporary stationing's own and are
     * not checked again; the new end must come after the current effective end, the reason is written, and the route
     * from the requesting unit reaches the configured final stage (an extension changes the duration, which the
     * hierarchy stages rest on).
     */
    public Result evaluateExtension(UUID requestingUnit, RestationingContent c, Instant effectiveEnd, StationingPolicy policy, Instant now) {
        return evaluateExtension(requestingUnit, c, effectiveEnd, policy, now, new StationingRoutes.RouteRule(policy.routing(), policy.approvalStages()));
    }

    public Result evaluateExtension(UUID requestingUnit, RestationingContent c, Instant effectiveEnd, StationingPolicy policy, Instant now, StationingRoutes.RouteRule rule) {
        List<String> problems = new ArrayList<>();
        List<OrgUnit> path = hierarchy.path(requestingUnit);
        if (path.isEmpty()) {
            throw ApiException.validation("الوحدة الطالبة غير موجودة.");
        }
        if (c.end() == null || effectiveEnd == null || !c.end().isAfter(effectiveEnd)) {
            problems.add("نهاية التمديد يجب أن تكون بعد النهاية الفعالة الحالية للتمركز المؤقت.");
        }
        if (effectiveEnd != null && !effectiveEnd.isAfter(now)) {
            problems.add("انتهى التمركز المؤقت؛ لا يُمدَّد.");
        }
        if (c.reason().trim().length() < 5) {
            problems.add("سبب التمديد مطلوب (5 أحرف على الأقل).");
        }
        List<RouteStage> route = routeOf(path, policy, rule);
        if (!RouteDerivation.complete(route)) {
            problems.add("لم يُشتق مسار اعتماد كامل من هيكل الوحدة الطالبة والإعداد (لا مرحلة نهائية).");
        }
        return new Result(problems, null, policy.maxFootprintAreaM2(), List.of(), List.of(), List.of(), route, false, Map.of());
    }

    /**
     * The sites occupied now by units other than {@code :moving} (stationing in force, or an active reservation), with their
     * shape: one rule for the save check, the activation re-check and the requester's red layer (ADR-113).
     */
    private static final String OCCUPIED_SITES = """
            with eff as (
              select distinct on (s.organization_id) s.organization_id, s.site_id
                from org_stationing s
               where s.valid_from <= :now and (s.valid_to is null or s.valid_to > :now) and s.start_held_at is null
               order by s.organization_id, case s.kind when 'TEMPORARY' then 0 else 1 end),
            occupied as (
              select site_id from eff where not (organization_id = any(string_to_array(:moving, ',')::uuid[]))
              union
              select r.site_id from reservation v join resource r on r.id = v.resource_id
               where v.status = 'ACTIVE' and v.period_start <= :now and (v.period_end is null or v.period_end > :now))
            select s.id, s.code, ST_AsGeoJSON(coalesce(g.geom, s.marker)) as geo from site s
              left join site_geometry_version g on g.site_id = s.id and g.version = s.geometry_version
             where s.status = 'ACTIVE' and s.id in (select site_id from occupied)
               and coalesce(g.geom, s.marker) is not null
            """;

    /** How occupied ground is named to anyone placing a site or an area: its number only, never a unit (owner, 29 Nov 2026). */
    public static String occupiedLabel(String siteCode) {
        return "منطقة التمركز رقم " + siteCode;
    }

    /**
     * One piece of occupied ground for the map: the site's number and its registered shape (or its marker), no unit. {@code kind}
     * SITE is a camp; AREA is another unit's deployment area in force (owner, 29 Nov 2026; ADR-125), {@code role} PRIMARY or
     * ALTERNATIVE, named by the number of the camp it belongs to and drawn in a colour of its own.
     */
    public record OccupiedGround(UUID siteId, String number, Map<String, Object> geometry, String kind, String role) {

        public OccupiedGround(UUID siteId, String number, Map<String, Object> geometry) {
            this(siteId, number, geometry, "SITE", null);
        }
    }

    /**
     * The deployment areas in force of units other than {@code :moving}: occupied for a deployment area being drawn, as a camp
     * is (owner, 29 Nov 2026: «منطقة انتشار وحدة أخرى تعتبر مشغولة»). A camp being placed is held to the camps only.
     */
    private static final String OCCUPIED_AREAS = """
            select a.site_id as id, s.code, a.role, ST_AsGeoJSON(a.geom) as geo from deployment_area a
              join site s on s.id = a.site_id
              left join org_stationing os on os.id = a.stationing_id
             where a.state = 'ACTIVE' and a.valid_from <= :now
               and coalesce(a.organization_id, os.organization_id) is not null
               and not (coalesce(a.organization_id, os.organization_id) = any(string_to_array(:moving, ',')::uuid[]))
            """;

    /** How another unit's deployment area is named: by its kind and the number of its camp, never a unit. */
    public static String occupiedAreaLabel(String siteCode, String role) {
        return ("ALTERNATIVE".equals(role) ? "منطقة الانتشار الفرعية" : "منطقة الانتشار الرئيسية") + " لمنطقة التمركز رقم " + siteCode;
    }

    /** Every piece of occupied ground now, for units {@code moving} (their own camp and areas are not occupied for them). */
    public List<OccupiedGround> occupiedGround(List<UUID> moving, Instant now) {
        List<OccupiedGround> out = new ArrayList<>(jdbc.sql(OCCUPIED_SITES + " order by s.code")
                .param("now", Db.ts(now)).param("moving", Db.ids(moving))
                .query((rs, n) -> new OccupiedGround(Db.uuid(rs, "id"), rs.getString("code"), json.map(rs.getString("geo")))).list());
        out.addAll(jdbc.sql(OCCUPIED_AREAS + " order by s.code, a.role desc")
                .param("now", Db.ts(now)).param("moving", Db.ids(moving))
                .query((rs, n) -> new OccupiedGround(Db.uuid(rs, "id"), rs.getString("code"), json.map(rs.getString("geo")), "AREA",
                        rs.getString("role"))).list());
        return out;
    }

    /** Other units' deployment areas in force intersecting a geometry now, named by kind and camp number. */
    public List<String> occupiedAreasIntersecting(String geoJson, List<UUID> moving, Instant now) {
        return jdbc.sql(OCCUPIED_AREAS + " and ST_Intersects(a.geom, " + GEOM.formatted(":g") + ") order by s.code, a.role desc")
                .param("now", Db.ts(now)).param("moving", Db.ids(moving)).param("g", geoJson)
                .query((rs, n) -> occupiedAreaLabel(rs.getString("code"), rs.getString("role"))).list();
    }

    /** What a deployment area may not overlap: other units' camps and their deployment areas in force. */
    public List<String> takenForArea(String geoJson, List<UUID> moving, Instant now) {
        List<String> out = new ArrayList<>(occupiedIntersecting(geoJson, moving, now));
        out.addAll(occupiedAreasIntersecting(geoJson, moving, now));
        return out;
    }

    /** Occupied geography intersecting a geometry now (also the atomic re-check at activation), named by number. */
    public List<String> occupiedIntersecting(String geoJson, List<UUID> moving, Instant now) {
        return jdbc.sql(OCCUPIED_SITES + " and ST_Intersects(coalesce(g.geom, s.marker), " + GEOM.formatted(":g") + ") order by s.code")
                .param("now", Db.ts(now)).param("moving", Db.ids(moving)).param("g", geoJson)
                .query((rs, n) -> occupiedLabel(rs.getString("code"))).list();
    }

    /** The site each unit is stationed at now (an active temporary overlays the permanent base, V2 D7). */
    public Map<UUID, UUID> currentSites(List<UUID> units, Instant now) {
        return sitesAt(units, now, null);
    }

    /** Where each unit stood just before a request took effect: an activated request keeps telling where the move started. */
    public Map<UUID, UUID> sitesBefore(List<UUID> units, Instant activated, UUID request) {
        return sitesAt(units, activated.minusMillis(1), request);
    }

    private Map<UUID, UUID> sitesAt(List<UUID> units, Instant now, UUID exceptRequest) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        if (units.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                select distinct on (s.organization_id) s.organization_id, s.site_id from org_stationing s
                 where s.organization_id = any(string_to_array(:ids, ',')::uuid[])
                   and s.valid_from <= :now and (s.valid_to is null or s.valid_to > :now) and s.start_held_at is null
                   and (cast(:except as uuid) is null or s.request_id is distinct from cast(:except as uuid))
                 order by s.organization_id, case s.kind when 'TEMPORARY' then 0 else 1 end""")
                .param("ids", Db.ids(units)).param("now", Db.ts(now)).param("except", exceptRequest == null ? null : exceptRequest.toString())
                .query((rs, n) -> out.put(Db.uuid(rs, "organization_id"), Db.uuid(rs, "site_id"))).list();
        return out;
    }

    /** The current permanent stationing record of a unit, or null. */
    public UUID permanentSite(UUID unit, Instant now) {
        return jdbc.sql("""
                select id from org_stationing where organization_id = :u and kind = 'PERMANENT'
                   and valid_from <= :now and (valid_to is null or valid_to > :now)""")
                .param("u", unit).param("now", Db.ts(now)).query(UUID.class).optional().orElse(null);
    }

    /** A problem with a submitted polygon, or null when it is one valid polygon. */
    /**
     * A problem with the proposed site, or null when it is one valid Polygon or one valid MultiPolygon (a copied site of
     * several parts stays several parts, owner decision of 4 Nov 2026). PostGIS decides validity (self-intersection, ring
     * and component topology, too few points); a part without area is refused. Nothing is repaired.
     */
    public String siteProblem(String geoJson) {
        try {
            Map<String, Object> r = jdbc.sql("""
                    select GeometryType(g) as t, ST_IsEmpty(g) as empty, ST_IsValid(g) as valid, ST_IsValidReason(g) as why,
                           (select min(ST_Area((d).geom::geography)) from ST_Dump(g) d) as smallest
                    """ + " from (select " + GEOM.formatted(":g") + " as g) x")
                    .param("g", geoJson).query().singleRow();
            if (!"POLYGON".equals(r.get("t")) && !"MULTIPOLYGON".equals(r.get("t"))) {
                return "يجب أن تكون مضلعاً أو مضلعاً متعدد الأجزاء.";
            }
            if (Boolean.TRUE.equals(r.get("empty"))) {
                return "هندسة فارغة.";
            }
            if (!Boolean.TRUE.equals(r.get("valid"))) {
                return "متقاطعة أو غير صالحة (" + r.get("why") + ").";
            }
            Object smallest = r.get("smallest");
            if (smallest == null || ((Number) smallest).doubleValue() < 1.0) {
                return "أحد الأجزاء بلا مساحة (حلقة متدهورة).";
            }
            return null;
        } catch (RuntimeException e) {
            return "هندسة غير مقروءة.";
        }
    }

    public String polygonProblem(String geoJson) {
        try {
            Map<String, Object> r = jdbc.sql("select GeometryType(g) as t, ST_IsValid(g) as valid, ST_IsValidReason(g) as why from (select "
                            + GEOM.formatted(":g") + " as g) x")
                    .param("g", geoJson).query().singleRow();
            if (!"POLYGON".equals(r.get("t"))) {
                return "يجب أن تكون مضلعاً واحداً.";
            }
            return Boolean.TRUE.equals(r.get("valid")) ? null : "متقاطعة أو غير صالحة (" + r.get("why") + ").";
        } catch (RuntimeException e) {
            return "هندسة غير مقروءة.";
        }
    }

    private Leg leg(String key, String label, StationingPolicy.Leg cfg, String fromGeo, String toGeo, RestationingContent c,
                    StationingPolicy policy, int policyVersion, Instant now, List<String> problems) {
        return deploymentLeg(key, label, cfg, fromGeo, toGeo, c.scope(), c.exception(key), policy, policyVersion, now, problems);
    }

    /**
     * One deployment leg as every request checks it: the area's shape, terrain, occupied ground (a hard block, O-08) and the
     * policy's range centre to centre (O-04). Package-wide so «تهيئة المواقع والتمركز» (ADR-067) applies exactly the same rule.
     *
     * @param moving          the units whose own current site is not counted as occupied (they are the ones being placed)
     * @param exceptionReason the written reason for a distance exception, or null where no exception can be given (the setup
     *                        has no approval route, so a distance that needs one is refused there)
     */
    Leg deploymentLeg(String key, String label, StationingPolicy.Leg cfg, String fromGeo, String toGeo, List<UUID> moving,
                      String exceptionReason, StationingPolicy policy, int policyVersion, Instant now, List<String> problems) {
        TerrainAssessment t = null;
        TerrainDecision decision = null;
        List<String> conflicts = List.of();
        Double distance = null;
        String areaWarning = null;
        Double areaM2 = null;
        if (toGeo != null) {
            String shape = polygonProblem(toGeo);
            if (shape != null) {
                problems.add(label + ": " + shape);
                toGeo = null;
            }
        }
        if (toGeo != null) {
            if (cfg.terrainApplies()) {
                try {
                    t = terrain.assess(toGeo, policy, policyVersion);
                    decision = new TerrainDecision(policy.terrainClass(t.controllingClass()), List.of(), 0, t.tie(), t.tied(),
                            t.resolved(), t.priority());
                } catch (ApiException e) {
                    problems.add(label + ": " + e.getMessage());
                }
            }
            // the area's own size within the policy's limits (owner brief §9; ADR-088): the shape is free inside them
            double area = geo.areaM2(toGeo);
            areaM2 = area;
            if (cfg.maxAreaM2() != null && area > cfg.maxAreaM2()) {
                // ADR-116: the policy may let a larger area through with a warning, decided by the final approver — always, or
                // up to a set percentage; never in the initial stationing, which has no approval route (exceptionReason null)
                StationingPolicy.AreaOverMax over = policy.areaOverMax();
                Double ceiling = over == null ? cfg.maxAreaM2() : over.ceilingM2(cfg.maxAreaM2());
                if (over != null && exceptionReason != null && (ceiling == null || area <= ceiling)) {
                    areaWarning = label + " أكبر من المساحة المسموحة (" + Math.round(area) + " م²، الحد الأقصى " + Math.round(cfg.maxAreaM2())
                            + " م²) — يقرره المعتمد النهائي: اعتماد أو إرجاع للتعديل.";
                } else {
                    problems.add(label + " أكبر من المساحة المسموحة (" + Math.round(area) + " م²، الحد الأقصى " + Math.round(cfg.maxAreaM2()) + " م²"
                            + (over != null && ceiling != null && ceiling > cfg.maxAreaM2() + 0.5 ? "، ومع التجاوز المسموح حتى " + Math.round(ceiling) + " م²" : "")
                            + ").");
                }
            }
            if (cfg.minAreaM2() != null && area < cfg.minAreaM2()) {
                problems.add(label + " أصغر من المساحة المسموحة (" + Math.round(area) + " م²، الحد الأدنى " + Math.round(cfg.minAreaM2()) + " م²).");
            }
            conflicts = takenForArea(toGeo, moving, now);
            if (!conflicts.isEmpty()) {
                // O-08: a hard block, never a warning
                problems.add(label + " تتداخل مع أرض مشغولة: " + String.join("، ", conflicts) + " — يجب نقلها إلى أرض خالية.");
            }
            if (fromGeo != null) {
                distance = geo.centroidDistanceM(fromGeo, toGeo);
            }
        }
        LegCheck check = DeploymentRules.leg(cfg, policy, distance, decision);
        // A main area farther than its maximum is drawn and sent with a warning (owner, 28 Nov 2026): flagged on every stage
        // and decided by the final approver with the request, as an oversized site (ADR-087) — no written reason is asked.
        // Nearer than its minimum, a terrain tie and occupied ground still block. The sub-area keeps its range (and the
        // exception margin with its reason, ADR-078). The setup has no approval route (exceptionReason null): unchanged there.
        boolean mainBeyond = "primary".equals(key) && exceptionReason != null && check.distanceM() != null
                && check.distanceM() > check.effectiveMaxM()
                && (check.status() == LegStatus.OUT_OF_RANGE || check.status() == LegStatus.NEEDS_EXCEPTION);
        if (mainBeyond) {
            check = new LegCheck(check.baseMinM(), check.baseMaxM(), check.effectiveMinM(), check.effectiveMaxM(), check.exceptionMaxM(),
                    check.distanceM(), check.terrain(), LegStatus.NEEDS_EXCEPTION);
            return new Leg(key, label, check, t, conflicts, areaWarning, areaM2, cfg.minAreaM2(), cfg.maxAreaM2());
        }
        switch (check.status()) {
            case OUT_OF_RANGE -> problems.add(label + " خارج النطاق المسموح (" + Math.round(check.distanceM()) + " م، المسموح "
                    + Math.round(check.effectiveMinM()) + "–" + Math.round(check.effectiveMaxM()) + " م).");
            case NEEDS_EXCEPTION -> {
                if (exceptionReason == null) {
                    problems.add(label + " تتجاوز النطاق المسموح (" + Math.round(check.distanceM()) + " م، المسموح "
                            + Math.round(check.effectiveMinM()) + "–" + Math.round(check.effectiveMaxM())
                            + " م) وتحتاج استثناء مسافة، والاستثناء لا يُمنح في التهيئة — ضعها ضمن النطاق، أو اطلبها لاحقاً بطلب منطقة انتشار.");
                } else if (exceptionReason.trim().length() < 5) {
                    problems.add(label + " تتجاوز المسموح (" + Math.round(check.distanceM() - check.effectiveMaxM())
                            + " م): اكتب سبب التجاوز، ويقرره المعتمد النهائي مع الطلب.");
                }
            }
            case TERRAIN_TIE_UNRESOLVED -> problems.add(label + ": تعادل بين فئات أرض (" + String.join("، ", t.tied())
                    + ") دون ترتيب أولوية صالح لها في السياسة — يُمنع الإرسال (O-05b).");
            default -> {
            }
        }
        return new Leg(key, label, check, t, conflicts, areaWarning, areaM2, cfg.minAreaM2(), cfg.maxAreaM2());
    }

    private List<Occupant> otherBranch(UUID requestingUnit, RestationingContent c, Map<UUID, UUID> current, Instant now) {
        Set<UUID> sites = new LinkedHashSet<>(current.values());
        if (sites.isEmpty()) {
            return List.of();
        }
        List<Occupant> out = new ArrayList<>();
        jdbc.sql("""
                with eff as (
                  select distinct on (s.organization_id) s.organization_id, s.site_id
                    from org_stationing s
                   where s.valid_from <= :now and (s.valid_to is null or s.valid_to > :now) and s.start_held_at is null
                   order by s.organization_id, case s.kind when 'TEMPORARY' then 0 else 1 end)
                select e.organization_id, o.name, e.site_id, st.name as site_name, r.organization_id as responsible
                  from eff e join organization o on o.id = e.organization_id join site st on st.id = e.site_id
                  left join site_responsibility r on r.site_id = e.site_id and r.valid_to is null
                 where e.site_id = any(string_to_array(:sites, ',')::uuid[])
                 order by st.name, o.name""")
                .param("now", Db.ts(now)).param("sites", Db.ids(sites))
                .query((rs, n) -> {
                    UUID unit = Db.uuid(rs, "organization_id");
                    UUID responsible = Db.uuid(rs, "responsible");
                    if (!under(unit, requestingUnit) && c.decision(unit) != OccupantDecision.INCLUDED) {
                        OccupantDecision d = c.decision(unit);
                        out.add(new Occupant(unit, rs.getString("name"), Db.uuid(rs, "site_id"), rs.getString("site_name"),
                                responsible != null && under(responsible, requestingUnit), d == null ? null : d.name()));
                    }
                    return null;
                }).list();
        return out;
    }

    private CrossBranchInclusion inclusion(UUID unit, String name, UUID site, Instant now) {
        UUID parent = hierarchy.unit(unit).map(OrgUnit::parentId).orElse(null);
        UUID responsible = site == null ? null : jdbc.sql("select organization_id from site_responsibility where site_id = :s and valid_to is null")
                .param("s", site).query(UUID.class).optional().orElse(null);
        return new CrossBranchInclusion(unit, name, parent, responsible);
    }

    private boolean under(UUID unit, UUID root) {
        return hierarchy.path(unit).stream().anyMatch(u -> u.id().equals(root));
    }

    private Map<UUID, String> names(List<UUID> units) {
        Map<UUID, String> out = new LinkedHashMap<>();
        if (units.isEmpty()) {
            return out;
        }
        jdbc.sql("select id, name from organization where id = any(string_to_array(:ids, ',')::uuid[]) and status = 'ACTIVE'")
                .param("ids", Db.ids(units)).query((rs, n) -> out.put(Db.uuid(rs, "id"), rs.getString("name"))).list();
        return out;
    }

    /**
     * The area of a site and the largest the policy allows there (with the terrain extra when the policy has one), as a
     * request's proposed site is measured: [area m², maximum m²]. Used by the site setup (ADR-106).
     */
    public double[] footprint(String siteGeo, StationingPolicy policy, Integer policyVersion) {
        return new double[]{geo.areaM2(siteGeo), maxFootprintFor(siteGeo, policy, policyVersion)};
    }

    /**
     * The largest footprint at the proposed place: more on ground that is not flat when the policy says so. Without a
     * terrain answer for the place (no dataset, or an unresolved tie) it is the base maximum: nothing is assumed.
     */
    private double maxFootprintFor(String siteGeo, StationingPolicy policy, Integer policyVersion) {
        if (policy.footprintTerrainExtra() == null) {
            return policy.maxFootprintAreaM2();
        }
        try {
            var t = terrain.assess(siteGeo, policy, policyVersion);
            return t.resolved() ? policy.maxFootprintOn(t.controllingClass()) : policy.maxFootprintAreaM2();
        } catch (ApiException e) {
            return policy.maxFootprintAreaM2();
        }
    }

    private static String join(List<UUID> units, Map<UUID, String> names) {
        return String.join("، ", units.stream().map(u -> names.getOrDefault(u, u.toString())).toList());
    }
}
