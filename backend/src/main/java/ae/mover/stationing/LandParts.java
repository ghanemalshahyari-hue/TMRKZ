package ae.mover.stationing;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Json;
import ae.mover.common.Times;
import ae.mover.facilities.BoundaryService;
import ae.mover.facilities.SiteService;
import ae.mover.workflow.PlaceResolver;

/**
 * «تقسيم المنطقة إلى أجزاء» (owner, 29 Dec 2026; ADR-148): whoever sets up the land of a unit gives a piece of its camp or of its
 * deployment area to one of its sub-units, or to a unit attached to it. No approval: it is saved, and both sides are told. The
 * person places the piece; the program measures it and applies the rules, and never proposes a place.
 *
 * <p>The piece becomes the unit's official stationing when it has none; otherwise its people start a re-stationing request with
 * the piece already drawn. The receiver may divide its own piece among its own sub-units only. When the attachment ends the piece
 * stays, marked, until somebody ends it.
 */
@Service
public class LandParts {

    static final double TOLERANCE_M2 = 1.0;
    private static final Set<String> SHAPES = Set.of("SQUARE", "RECT", "CIRCLE", "POLYGON");
    private static final int NOTE_MAX = 300;

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final RestationingChecks checks;
    private final StationingPolicyStore policies;
    private final OrgHierarchy hierarchy;
    private final SiteSetupAccess access;
    private final SiteSetupService setup;
    private final RestationingService requests;
    private final PlaceResolver places;
    private final AuditService audit;
    private final LandCuts cuts;

    public LandParts(JdbcClient jdbc, Json json, Clock clock, RestationingChecks checks, StationingPolicyStore policies, OrgHierarchy hierarchy, SiteSetupAccess access,
                     SiteSetupService setup, RestationingService requests, PlaceResolver places, AuditService audit, LandCuts cuts) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.checks = checks;
        this.policies = policies;
        this.hierarchy = hierarchy;
        this.access = access;
        this.setup = setup;
        this.requests = requests;
        this.places = places;
        this.audit = audit;
        this.cuts = cuts;
    }

    /** What is divided: exactly one of the three. */
    public record Ground(UUID siteId, UUID areaId, UUID partId) {
    }

    public record PartInput(Ground ground, UUID unitId, Map<String, Object> geometry, String shape, String note) {
    }

    /**
     * One cut (ADR-150): along {@code line}, into {@code equal} pieces, or along the edge of {@code shape}; none of the three: the land
     * as it is free now. {@code pieces}: what the person has cut so far, nothing of it saved; {@code target}: the piece divided equally.
     */
    public record CutInput(Ground ground, List<Map<String, Object>> pieces, List<List<Double>> line, Integer equal, Integer target, Map<String, Object> shape) {
    }

    /** The pieces given with one press: all of them, or none. */
    public record ManyInput(Ground ground, List<PartInput> parts) {
    }

    public record GapInput(Double metres) {
    }

    public record EndInput(String reason) {
    }

    private record Land(UUID site, UUID area, UUID part, UUID owner, String ownerName, String label, String role, String geo, Double gap, String code) {
    }

    /** What stands in the way of a piece, in the person's words; and its area in square metres. */
    public record Check(List<String> problems, Double areaM2) {
    }

    // ---- the land -----------------------------------------------------------------------------------------------------

    private static final String SITE_OWNERS = """
            select s.organization_id as owner, o.name from org_stationing s join organization o on o.id = s.organization_id
             where s.site_id = :id and s.valid_from <= :now and (s.valid_to is null or s.valid_to > :now) and s.start_held_at is null order by s.valid_from, o.name""";

    /** The land, for whoever may divide it; to anybody else it does not exist. */
    private Land land(AccessContext ctx, Ground g) {
        Instant now = clock.instant();
        if (g == null || java.util.stream.Stream.of(g.siteId(), g.areaId(), g.partId()).filter(java.util.Objects::nonNull).count() != 1) {
            throw ApiException.validation("اختر المنطقة التي تُقسَّم.");
        }
        Land land;
        if (g.siteId() != null) {
            Map<String, Object> s = jdbc.sql("select name, code, part_gap_m from site where id = :id and status = 'ACTIVE'").param("id", g.siteId()).query().listOfRows().stream().findFirst()
                    .orElseThrow(ApiException::notFound);
            List<Map<String, Object>> owners = new ArrayList<>(jdbc.sql(SITE_OWNERS).param("id", g.siteId()).param("now", Db.ts(now)).query().listOfRows());
            owners.addAll(jdbc.sql("""
                    select r.organization_id as owner, o.name from site_responsibility r join organization o on o.id = r.organization_id
                     where r.site_id = :id and r.valid_to is null and o.status = 'ACTIVE'""").param("id", g.siteId()).query().listOfRows());
            Map<String, Object> own = owners.stream().filter(o -> access.allows(ctx, (UUID) o.get("owner"))).findFirst().orElseThrow(ApiException::notFound);
            land = new Land(g.siteId(), null, null, (UUID) own.get("owner"), (String) own.get("name"), (String) s.get("name"), null, checks.siteGeoJson(g.siteId()), number(s.get("part_gap_m")), (String) s.get("code"));
        } else if (g.areaId() != null) {
            land = jdbc.sql("""
                    select a.id, a.site_id, a.role, a.organization_id, o.name, s.part_gap_m, s.code, ST_AsGeoJSON(a.geom) as g from deployment_area a join organization o on o.id = a.organization_id
                      join site s on s.id = a.site_id where a.id = :id and a.state = 'ACTIVE'""").param("id", g.areaId()).query((rs, n) -> new Land(Db.uuid(rs, "site_id"), Db.uuid(rs, "id"), null,
                    Db.uuid(rs, "organization_id"), rs.getString("name"), ("ALTERNATIVE".equals(rs.getString("role")) ? "منطقة الانتشار الفرعية" : "منطقة الانتشار الرئيسية") + " لـ«" + rs.getString("name") + "»",
                    rs.getString("role"), rs.getString("g"), rs.getObject("part_gap_m", Double.class), rs.getString("code"))).optional().orElseThrow(ApiException::notFound);
        } else {
            land = jdbc.sql("""
                    select p.id, p.site_id, p.area_id, p.unit_id, o.name, s.part_gap_m, s.name as site, s.code, a.role, ST_AsGeoJSON(p.geom) as g from land_part p join organization o on o.id = p.unit_id
                      join site s on s.id = p.site_id left join deployment_area a on a.id = p.area_id where p.id = :id and p.ended_at is null""").param("id", g.partId())
                    .query((rs, n) -> new Land(Db.uuid(rs, "site_id"), Db.uuid(rs, "area_id"), Db.uuid(rs, "id"), Db.uuid(rs, "unit_id"), rs.getString("name"),
                            "جزء «" + rs.getString("name") + "» من «" + rs.getString("site") + "»", rs.getString("role"), rs.getString("g"), rs.getObject("part_gap_m", Double.class), rs.getString("code")))
                    .optional().orElseThrow(ApiException::notFound);
        }
        if (!access.allows(ctx, land.owner())) {
            throw ApiException.notFound();
        }
        return land;
    }

    private static Double number(Object o) {
        return o == null ? null : ((Number) o).doubleValue();
    }

    /** The land with its pieces, and whom a piece may be given to. */
    public Map<String, Object> view(AccessContext ctx, Ground g) {
        Land l = land(ctx, g);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", l.label());
        m.put("siteId", l.site().toString());
        m.put("areaId", l.area() == null ? null : l.area().toString());
        m.put("partId", l.part() == null ? null : l.part().toString());
        m.put("owner", Map.of("id", l.owner().toString(), "name", l.ownerName()));
        m.put("geometry", l.geo() == null ? null : json.map(l.geo()));
        m.put("gap", l.gap());
        m.put("mayGap", l.part() == null);
        m.put("parts", parts(ctx, "p.site_id = :a and p.area_id is not distinct from cast(:b as uuid)", l.site(), l.area()));
        m.put("units", receivers(l));
        return m;
    }

    /** The pieces a unit was given and those it gave, for the unit's page. */
    public Map<String, Object> ofUnit(AccessContext ctx, UUID unit) {
        if (List.of(Permission.VIEW, Permission.MANAGE_ACCESS, Permission.CREATE_RESTATIONING, Permission.REVIEW).stream().noneMatch(p -> ctx.canFor(p, unit)) && !access.allows(ctx, unit)) {
            throw ApiException.notFound();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("received", parts(ctx, "p.unit_id = :a and cast(:b as uuid) is null", unit, null));
        m.put("given", parts(ctx, "p.owner_id = :a and cast(:b as uuid) is null", unit, null));
        List<Map<String, Object>> grounds = new ArrayList<>();
        if (access.allows(ctx, unit)) {
            UUID at = checks.currentSites(List.of(unit), clock.instant()).get(unit);
            String shape = at == null ? null : checks.siteGeoJson(at);
            if (shape != null && shape.contains("Polygon")) {
                grounds.add(Map.of("siteId", at.toString(), "label", "منطقة التمركز"));
            }
            jdbc.sql("select id, role from deployment_area where organization_id = :u and state = 'ACTIVE' order by role desc").param("u", unit).query((rs, n) -> grounds.add(Map.of("areaId", rs.getString("id"),
                    "label", "ALTERNATIVE".equals(rs.getString("role")) ? "منطقة الانتشار الفرعية" : "منطقة الانتشار الرئيسية"))).list();
        }
        m.put("grounds", grounds);
        return m;
    }

    private List<Map<String, Object>> parts(AccessContext ctx, String where, UUID a, UUID b) {
        Instant now = clock.instant();
        return jdbc.sql("""
                select p.*, u.name as unit_name, o.name as owner_name, s.name as site_name, s.code as site_code, ar.role, ST_AsGeoJSON(p.geom) as g, ST_Area(p.geom::geography) as m2,
                       q.number as request_number, q.state as request_state, ps.code as part_code,
                       exists (select 1 from org_stationing t where t.site_id = p.part_site_id and t.organization_id = p.unit_id and t.valid_from <= :now
                                  and (t.valid_to is null or t.valid_to > :now)) as stationed
                  from land_part p join organization u on u.id = p.unit_id join organization o on o.id = p.owner_id join site s on s.id = p.site_id
                  left join deployment_area ar on ar.id = p.area_id left join restationing_request q on q.id = p.request_id left join site ps on ps.id = p.part_site_id
                 where p.ended_at is null and\s""" + where + " order by p.created_at").param("a", a).param("b", b == null ? null : b.toString()).param("now", Db.ts(now)).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            UUID unit = Db.uuid(rs, "unit_id"), owner = Db.uuid(rs, "owner_id");
            boolean stationed = rs.getBoolean("stationed");
            m.put("id", rs.getString("id"));
            m.put("parentId", rs.getString("parent_id"));
            m.put("siteId", rs.getString("site_id"));
            m.put("areaId", rs.getString("area_id"));
            m.put("site", rs.getString("site_name"));
            m.put("siteCode", rs.getString("site_code"));
            m.put("role", rs.getString("role"));
            m.put("unit", Map.of("id", unit.toString(), "name", rs.getString("unit_name")));
            m.put("owner", Map.of("id", owner.toString(), "name", rs.getString("owner_name")));
            m.put("geometry", json.map(rs.getString("g")));
            m.put("areaM2", Math.round(rs.getDouble("m2")));
            m.put("shape", rs.getString("shape"));
            m.put("note", rs.getString("note"));
            m.put("since", Db.iso(rs, "created_at"));
            m.put("loose", rs.getObject("loose_since") != null);
            m.put("stationed", stationed);
            m.put("partCode", rs.getString("part_code"));
            m.put("request", rs.getString("request_id") == null ? null : Map.of("id", rs.getString("request_id"), "number", rs.getString("request_number"), "state", rs.getString("request_state")));
            m.put("canEnd", access.allows(ctx, owner));
            m.put("canDivide", access.allows(ctx, unit) && jdbc.sql("select exists (select 1 from organization where parent_id = :u and status = 'ACTIVE')").param("u", unit).query(Boolean.class).single());
            m.put("canRequest", !stationed && rs.getString("area_id") == null && rs.getString("request_id") == null && ctx.canFor(Permission.CREATE_RESTATIONING, unit));
            return m;
        }).list();
    }

    /** The owner's sub-units; and, on its own land and not on a piece it was given, the units attached to it. */
    private List<Map<String, Object>> receivers(Land l) {
        return jdbc.sql("""
                with recursive down(id, depth) as (select id, 1 from organization where parent_id = :o and status = 'ACTIVE'
                  union all select o.id, d.depth + 1 from organization o join down d on o.parent_id = d.id where o.status = 'ACTIVE' and d.depth < 40),
                att(id, subs) as (select a.unit_id, a.include_descendants from unit_attachment a join organization u on u.id = a.unit_id and u.status = 'ACTIVE'
                   where :direct and a.host_id = :o and a.ended_at is null and (a.ends_on is null or a.ends_on >= :today)),
                attdown(id) as (select id from att union select o.id from organization o join attdown d on o.parent_id = d.id
                   where o.status = 'ACTIVE' and exists (select 1 from att where subs)),
                attall(id) as (select id from att union
                   select x.id from attdown x where exists (with recursive up(id, parent_id) as (select id, parent_id from organization where id = x.id
                      union select p.id, p.parent_id from organization p join up on p.id = up.parent_id) select 1 from up join att on att.id = up.id and att.subs))
                select o.id, o.name, p.name as parent, k.rel, exists (select 1 from org_stationing t where t.organization_id = o.id and t.valid_from <= :now and (t.valid_to is null or t.valid_to > :now)) as stationed
                  from (select id, min(rel) as rel from (select id, 'SUB' as rel from down union all select id, 'ATTACHED' from attall) z group by id) k
                  join organization o on o.id = k.id left join organization p on p.id = o.parent_id
                 where o.id <> :o order by k.rel, o.name""")
                .param("o", l.owner()).param("direct", l.part() == null).param("now", Db.ts(clock.instant())).param("today", java.time.LocalDate.ofInstant(clock.instant(), Times.DISPLAY_ZONE))
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("name", rs.getString("name"));
                    m.put("parent", rs.getString("parent"));
                    m.put("attached", "ATTACHED".equals(rs.getString("rel")));
                    m.put("stationed", rs.getBoolean("stationed"));
                    return m;
                }).list();
    }

    // ---- the checks ---------------------------------------------------------------------------------------------------

    public Check check(AccessContext ctx, PartInput in) {
        if (in == null) {
            throw ApiException.validation("حدّد الجزء.");
        }
        return check(land(ctx, in.ground()), in);
    }

    private Check check(Land l, PartInput in) {
        List<String> problems = new ArrayList<>();
        if (l.geo() == null || !l.geo().contains("Polygon")) {
            problems.add("هذه المنطقة نقطة بلا حدود؛ ارسم حدودها أولاً ثم قسّمها.");
            return new Check(problems, null);
        }
        if (in.unitId() != null && receivers(l).stream().noneMatch(u -> u.get("id").equals(in.unitId().toString()))) {
            problems.add(l.part() == null ? "الوحدة ليست من الوحدات الفرعية ولا ملحقة. ألحقها أولاً من بطاقتها في «الوحدات»." : "الجزء المخصص لوحدة يُقسَّم بين وحداتها الفرعية وحدها.");
        }
        if (in.geometry() == null) {
            problems.add("ضع الجزء على الخريطة.");
            return new Check(problems, null);
        }
        String g = json.write(in.geometry());
        String bad = checks.polygonProblem(g);
        if (bad != null) {
            problems.add("شكل الجزء: " + bad);
            return new Check(problems, null);
        }
        Map<String, Object> m = jdbc.sql("""
                select ST_Area(p::geography) as m2, ST_Area(ST_Difference(p, l)::geography) as outside from (select ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326) as p, ST_SetSRID(ST_GeomFromGeoJSON(:l), 4326) as l) x""")
                .param("g", g).param("l", l.geo()).query().singleRow();
        double area = number(m.get("m2")), outside = number(m.get("outside"));
        if (area < 100) {
            problems.add("الجزء أصغر من 100 م².");
        }
        if (outside > TOLERANCE_M2) {
            problems.add("جزء مساحته " + Math.round(outside) + " م² خارج «" + l.label() + "».");
        }
        jdbc.sql("""
                select u.name, ST_Area(ST_Intersection(p.geom, x.g)::geography) as shared, ST_Distance(p.geom::geography, x.g::geography) as d
                  from land_part p join organization u on u.id = p.unit_id, (select ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326) as g) x
                 where p.ended_at is null and p.site_id = :s and p.area_id is not distinct from cast(:a as uuid) and p.parent_id is not distinct from cast(:p as uuid)
                   and ST_DWithin(p.geom::geography, x.g::geography, :gap)""")
                .param("g", g).param("s", l.site()).param("a", l.area() == null ? null : l.area().toString()).param("p", l.part() == null ? null : l.part().toString()).param("gap", l.gap() == null ? 0 : l.gap())
                .query((rs, n) -> {
                    if (rs.getDouble("shared") > TOLERANCE_M2) {
                        problems.add("يتداخل مع جزء «" + rs.getString("name") + "».");
                    } else if (l.gap() != null && rs.getDouble("d") < l.gap() - 0.5) {
                        problems.add("بينه وبين جزء «" + rs.getString("name") + "» " + Math.round(rs.getDouble("d")) + " م، والمحدد لهذه المنطقة " + Math.round(l.gap()) + " م.");
                    }
                    return 1;
                }).list();
        return new Check(problems, area);
    }

    // ---- cutting (ADR-150) ----------------------------------------------------------------------------------------------

    private static final int MOST_PIECES = 60, MOST_EQUAL = 12;

    /** The land after one cut. Nothing is stored: the person keeps cutting, and saves with one press. */
    public Map<String, Object> cut(AccessContext ctx, CutInput in) {
        Land l = land(ctx, in == null ? null : in.ground());
        if (l.geo() == null || !l.geo().contains("Polygon")) {
            throw ApiException.validation("هذه المنطقة نقطة بلا حدود؛ ارسم حدودها أولاً ثم قسّمها.");
        }
        double gap = l.gap() == null ? 0 : l.gap();
        List<LandCuts.Piece> made;
        if (in.pieces() == null || in.pieces().isEmpty()) {
            made = cuts.free(l.geo(), jdbc.sql("""
                    select ST_AsGeoJSON(geom) from land_part where ended_at is null and site_id = :s and area_id is not distinct from cast(:a as uuid) and parent_id is not distinct from cast(:p as uuid)""")
                    .param("s", l.site()).param("a", l.area() == null ? null : l.area().toString()).param("p", l.part() == null ? null : l.part().toString()).query(String.class).list(), gap);
        } else {
            List<String> now = in.pieces().stream().map(json::write).toList();
            if (now.size() > MOST_PIECES || now.stream().anyMatch(g -> checks.polygonProblem(g) != null)) {
                throw ApiException.validation("أجزاء غير صالحة. أغلق النافذة وابدأ من جديد.");
            }
            if (in.line() != null) {
                if (in.line().size() != 2 || in.line().stream().anyMatch(p -> p == null || p.size() != 2 || p.stream().anyMatch(v -> v == null || !Double.isFinite(v) || Math.abs(v) > 180))
                        || in.line().get(0).equals(in.line().get(1))) {
                    throw ApiException.validation("اسحب خطاً من جهة إلى الجهة المقابلة.");
                }
                made = cuts.line(now, new double[] { in.line().get(0).get(0), in.line().get(0).get(1) }, new double[] { in.line().get(1).get(0), in.line().get(1).get(1) }, gap);
            } else if (in.equal() != null) {
                int target = in.target() == null ? 0 : in.target();
                if (in.equal() < 2 || in.equal() > MOST_EQUAL || target < 0 || target >= now.size()) {
                    throw ApiException.validation("عدد الأجزاء من 2 إلى " + MOST_EQUAL + ".");
                }
                made = cuts.equal(now, target, in.equal(), gap);
            } else if (in.shape() != null) {
                String shape = json.write(in.shape()), bad = checks.polygonProblem(shape);
                if (bad != null) {
                    throw ApiException.validation("شكل الجزء: " + bad);
                }
                made = cuts.shape(now, shape, gap);
            } else {
                throw ApiException.validation("اختر طريقة القص.");
            }
        }
        return Map.of("pieces", made.stream().map(cuts::view).toList());
    }

    // ---- giving and ending --------------------------------------------------------------------------------------------

    @Transactional
    public Map<String, Object> give(AccessContext ctx, PartInput in) {
        // with the activations: the ground checked here does not change before it is written
        jdbc.sql("select pg_advisory_xact_lock(hashtext('tmrkz.restationing.activation'))").query().singleRow();
        if (in == null || in.unitId() == null) {
            throw ApiException.validation("اختر الوحدة التي تستلم الجزء.");
        }
        Land l = land(ctx, in.ground());
        String note = in.note() == null || in.note().isBlank() ? null : in.note().trim();
        if (note != null && note.length() > NOTE_MAX) {
            throw ApiException.validation("الملاحظة أطول من " + NOTE_MAX + " حرف.");
        }
        Check c = check(l, in);
        if (!c.problems().isEmpty()) {
            throw ApiException.validation(c.problems().get(0), Map.of("problems", c.problems()));
        }
        Instant now = clock.instant();
        String g = json.write(in.geometry()), unit = hierarchy.unit(in.unitId()).orElseThrow(ApiException::notFound).name();
        String shape = in.shape() != null && SHAPES.contains(in.shape()) ? in.shape() : "POLYGON";
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into land_part(id, site_id, area_id, parent_id, unit_id, owner_id, geom, shape, note, created_by, created_at)
                values (:id, :s, :a, :p, :u, :o, ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), :sh, :n, :by, :now)""")
                .param("id", id).param("s", l.site()).param("a", l.area()).param("p", l.part()).param("u", in.unitId()).param("o", l.owner()).param("g", g).param("sh", shape).param("n", note)
                .param("by", ctx.personId()).param("now", Db.ts(now)).update();
        UUID at = checks.currentSites(List.of(in.unitId()), now).get(in.unitId());
        String result = "RECORDED";
        if (l.area() == null && at == null) {
            result = "STATIONED";
            station(ctx, l, id, in, unit);
        } else if (l.area() == null) {
            result = "REQUEST_NEEDED";
        } else if (at != null && !checks.activeAreaRoles(in.unitId(), now).contains(l.role())) {
            result = "AREA";
            jdbc.sql("""
                    insert into deployment_area(id, request_id, origin, site_id, role, geom, state, valid_from, organization_id, stationing_id)
                    values (:id, null, 'SETUP', :site, :role, ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), 'ACTIVE', :now, :org, :st)""")
                    .param("id", UUID.randomUUID()).param("site", at).param("role", l.role()).param("g", g).param("now", Db.ts(now)).param("org", in.unitId())
                    .param("st", checks.effectiveStationing(in.unitId(), now)).update();
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("partId", id.toString());
        d.put("land", l.label());
        d.put("ownerId", l.owner().toString());
        d.put("owner", l.ownerName());
        d.put("shape", shape);
        d.put("areaM2", Math.round(c.areaM2()));
        d.put("result", result);
        audit.recordAs(ctx.actor(), "LAND_PART_GIVEN", "ORGANIZATION", in.unitId().toString(), unit, d, note);
        String body = "خُصص لـ«" + unit + "» جزء من «" + l.label() + "» مساحته " + Math.round(c.areaM2()) + " م²" + switch (result) {
            case "STATIONED" -> "، وصار تمركزها الرسمي.";
            case "AREA" -> "، وصار منطقة انتشار لها.";
            case "REQUEST_NEEDED" -> ". لها تمركز حالي، فابدأ طلب إعادة التمركز من بطاقة الوحدة؛ الجزء مرسوم فيه.";
            default -> ".";
        };
        tell(in.unitId(), ctx.personId(), "خُصص لوحدتكم جزء من منطقة", body);
        // its main unit, for information
        List<OrgUnit> path = hierarchy.path(in.unitId());
        path.stream().skip(1).filter(OrgUnit::main).findFirst().ifPresent(m -> tell(m.id(), ctx.personId(), "للعلم: خُصص جزء لإحدى وحداتكم", body));
        return Map.of("id", id.toString(), "result", result);
    }

    /** «احفظ الأجزاء»: every piece with its unit, all or none; the first one refused says whose it is. */
    @Transactional
    public Map<String, Object> giveAll(AccessContext ctx, ManyInput in) {
        if (in == null || in.parts() == null || in.parts().isEmpty() || in.parts().size() > MOST_PIECES) {
            throw ApiException.validation("اختر وحدة لجزء واحد على الأقل.");
        }
        List<Map<String, Object>> made = new ArrayList<>();
        for (PartInput p : in.parts()) {
            try {
                Map<String, Object> m = new LinkedHashMap<>(give(ctx, new PartInput(in.ground(), p.unitId(), p.geometry(), p.shape(), p.note())));
                m.put("unitId", p.unitId().toString());
                made.add(m);
            } catch (ApiException e) {
                String name = p.unitId() == null ? null : hierarchy.unit(p.unitId()).map(OrgUnit::name).orElse(null);
                throw name == null ? e : ApiException.validation("جزء «" + name + "»: " + e.getMessage());
            }
        }
        return Map.of("parts", made);
    }

    /** The first stationing of the unit, on the piece: a site inside the camp, through the site setup and its own checks. */
    private void station(AccessContext ctx, Land l, UUID part, PartInput in, String unit) {
        // inside the site of the part it is cut from, when that part has one
        UUID inside = l.part() == null ? l.site() : jdbc.sql("select coalesce(part_site_id, site_id) from land_part where id = :p").param("p", l.part()).query(UUID.class).single();
        int n = jdbc.sql("select count(*) from site where parent_id = :s").param("s", l.site()).query(Integer.class).single() + 1;
        while (jdbc.sql("select count(*) from site where code = :c").param("c", l.code() + "-" + n).query(Integer.class).single() > 0) {
            n++;
        }
        String reason = "جزء مخصص من «" + l.label() + "»";
        SiteService.SiteInput site = new SiteService.SiteInput(l.code() + "-" + n, "جزء " + unit, "جزء من موقع", inside.toString(), l.owner().toString(), null, null, in.note(), reason, null);
        Map<String, Object> made = setup.registerPart(access.actingFor(ctx, l.owner()), new SiteSetupService.SetupInput(site,
                new BoundaryService.SaveInput(in.geometry(), "EPSG:4326", 0, reason, "DRAWN"), List.of(new SiteSetupService.UnitInput(in.unitId(), null, null)), reason, null, null));
        jdbc.sql("update land_part set part_site_id = :s where id = :id").param("s", UUID.fromString(((SiteService.SiteView) made.get("site")).id())).param("id", part).update();
    }

    /** The least distance between the pieces of a camp; the pieces already given stay where they are. */
    @Transactional
    public void gap(AccessContext ctx, UUID site, GapInput in) {
        Land l = land(ctx, new Ground(site, null, null));
        Double m = in == null ? null : in.metres();
        if (m != null && !(m >= 0 && m <= 5000)) {
            throw ApiException.validation("المسافة بين الأجزاء من 0 إلى 5000 متر.");
        }
        jdbc.sql("update site set part_gap_m = :m where id = :s").param("m", m == null || m == 0 ? null : m, java.sql.Types.DOUBLE).param("s", site).update();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("before", l.gap());
        d.put("after", m);
        audit.recordAs(ctx.actor(), "LAND_PART_GAP_CHANGED", "SITE", site.toString(), l.label(), d, null);
    }

    @Transactional
    public void end(AccessContext ctx, UUID id, EndInput in) {
        jdbc.sql("select pg_advisory_xact_lock(hashtext('tmrkz.restationing.activation'))").query().singleRow();
        Map<String, Object> p = jdbc.sql("""
                select p.unit_id, p.owner_id, p.part_site_id, u.name as unit, s.name as site from land_part p join organization u on u.id = p.unit_id join site s on s.id = p.site_id
                 where p.id = :id and p.ended_at is null for update of p""").param("id", id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        UUID unit = (UUID) p.get("unit_id"), owner = (UUID) p.get("owner_id"), site = (UUID) p.get("part_site_id");
        if (!access.allows(ctx, owner)) {
            throw ApiException.forbidden("إنهاء الجزء لمن يهيئ مواقع الوحدة صاحبة الأرض.");
        }
        String why = in == null || in.reason() == null ? "" : in.reason().trim();
        if (why.length() < 5) {
            throw ApiException.validation("اكتب سبب الإنهاء (5 أحرف على الأقل).");
        }
        if (jdbc.sql("select count(*) from land_part where parent_id = :id and ended_at is null").param("id", id).query(Integer.class).single() > 0) {
            throw ApiException.validation("قُسِّم هذا الجزء بين وحدات فرعية؛ أنهِ أجزاءها أولاً.");
        }
        Instant now = clock.instant();
        if (site != null && jdbc.sql("select count(*) from org_stationing where site_id = :s and (valid_to is null or valid_to > :now)").param("s", site).param("now", Db.ts(now)).query(Integer.class).single() > 0) {
            throw ApiException.validation("«" + p.get("unit") + "» متمركزة رسمياً في هذا الجزء. تنتقل أولاً بطلب إعادة تمركز، ثم يُنهى الجزء.");
        }
        jdbc.sql("update land_part set ended_at = :now, ended_by = :by, end_reason = :r where id = :id").param("now", Db.ts(now)).param("by", ctx.personId()).param("r", why).param("id", id).update();
        audit.recordAs(ctx.actor(), "LAND_PART_ENDED", "ORGANIZATION", unit.toString(), (String) p.get("unit"), Map.of("partId", id.toString(), "land", p.get("site")), why);
        tell(unit, ctx.personId(), "انتهى تخصيص جزء لوحدتكم", "أُنهي تخصيص جزء «" + p.get("unit") + "» من «" + p.get("site") + "». السبب: " + why);
    }

    /** «ابدأ طلب إعادة التمركز»: a draft of the unit's own, the piece already drawn in it; its people complete it and send it. */
    @Transactional
    public Map<String, Object> request(AccessContext ctx, UUID id) {
        Map<String, Object> p = jdbc.sql("""
                select p.unit_id, p.area_id, p.request_id, ST_AsGeoJSON(p.geom) as g, s.name as site from land_part p join site s on s.id = p.site_id where p.id = :id and p.ended_at is null for update of p""")
                .param("id", id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        UUID unit = (UUID) p.get("unit_id");
        if (!ctx.canFor(Permission.CREATE_RESTATIONING, unit)) {
            throw ApiException.forbidden("طلب إعادة التمركز لمن يملكه للوحدة نفسها.");
        }
        if (p.get("area_id") != null) {
            throw ApiException.validation("هذا جزء من منطقة انتشار؛ اطلبه من «طلب مناطق انتشار».");
        }
        if (p.get("request_id") != null) {
            return Map.of("id", p.get("request_id").toString());
        }
        UUID made = requests.create(ctx, new RestationingService.CreateInput(unit, new RestationingService.ContentInput(RestationingContent.PERMANENT, null, null, List.of(unit), Map.of(),
                new RestationingService.SiteInput(json.map((String) p.get("g")), null, "DRAWN"), null, null, Map.of(), "الانتقال إلى الجزء المخصص من «" + p.get("site") + "»", null, null),
                RestationingChecks.RESTATIONING), clock.instant());
        jdbc.sql("update land_part set request_id = :r where id = :id").param("r", made).param("id", id).update();
        return Map.of("id", made.toString());
    }

    /** After a move onto land given to the unit, or approved by the unit whose land it is: the piece and the new site know each other. */
    void settled(UUID site, List<UUID> units, UUID request, String geo, UUID by, Instant now) {
        List<Map<String, Object>> in = jdbc.sql("""
                select p.id, p.site_id from land_part p where p.ended_at is null and p.area_id is null and p.part_site_id is null
                   and p.unit_id = any(string_to_array(:u, ',')::uuid[]) and ST_Area(ST_Difference(ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), p.geom)::geography) <= :tol order by ST_Area(p.geom) limit 1""")
                .param("u", Db.ids(units)).param("g", geo).param("tol", TOLERANCE_M2).query().listOfRows();
        UUID camp;
        if (!in.isEmpty()) {
            jdbc.sql("update land_part set part_site_id = :s, request_id = :r where id = :id").param("s", site).param("r", request).param("id", in.get(0).get("id")).update();
            camp = (UUID) in.get(0).get("site_id");
        } else {
            List<RestationingChecks.Host> hosts = checks.hosts(geo, units, now).stream().filter(h -> h.site() != null).toList();
            if (hosts.isEmpty()) {
                return;
            }
            // the approval of the unit whose land it is stands for giving the piece
            RestationingChecks.Host h = hosts.get(0);
            camp = h.site();
            for (UUID u : units) {
                jdbc.sql("""
                        insert into land_part(id, site_id, unit_id, owner_id, geom, shape, part_site_id, request_id, created_by, created_at)
                        select :id, :s, :u, :o, ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), 'POLYGON', :ps, :r, :by, :now
                         where GeometryType(ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326)) = 'POLYGON'""")
                        .param("id", UUID.randomUUID()).param("s", h.site()).param("u", u).param("o", h.unit()).param("g", geo).param("ps", site).param("r", request).param("by", by).param("now", Db.ts(now)).update();
            }
        }
        jdbc.sql("""
                update site c set parent_id = :camp from site p join site_geometry_version v on v.site_id = p.id and v.version = p.geometry_version
                 where c.id = :s and p.id = :camp and ST_Area(ST_Difference(ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), v.geom)::geography) <= :tol""")
                .param("camp", camp).param("s", site).param("g", geo).param("tol", TOLERANCE_M2).update();
    }

    // ---- time ---------------------------------------------------------------------------------------------------------

    /** The attachment a piece rested on is over: the piece stays, both sides are told once, and it is marked until somebody ends it. */
    @Scheduled(fixedDelayString = "${tmrkz.land-part.poll-ms:60000}", initialDelay = 40000)
    @Transactional
    public void tick() {
        jdbc.sql("""
                with recursive up(start, id, parent_id) as (select p.id, o.id, o.parent_id from land_part p join organization o on o.id = p.unit_id where p.ended_at is null
                  union select up.start, o.id, o.parent_id from organization o join up on o.id = up.parent_id),
                held as (select p.id from land_part p where p.ended_at is null and (exists (select 1 from up where up.start = p.id and up.id = p.owner_id)
                   or exists (select 1 from up join unit_attachment a on a.unit_id = up.id and a.host_id = p.owner_id and a.ended_at is null and (a.ends_on is null or a.ends_on >= :today)
                               and (a.include_descendants or a.unit_id = p.unit_id) where up.start = p.id)))
                update land_part p set loose_since = case when h.id is null then coalesce(p.loose_since, :now) end
                  from land_part q left join held h on h.id = q.id where q.id = p.id and p.ended_at is null and (p.loose_since is null) = (h.id is null)
                returning p.unit_id, p.owner_id, p.loose_since, (select name from organization where id = p.unit_id) as unit, (select name from site where id = p.site_id) as site""")
                .param("now", Db.ts(clock.instant())).param("today", java.time.LocalDate.ofInstant(clock.instant(), Times.DISPLAY_ZONE)).query().listOfRows().stream()
                .filter(r -> r.get("loose_since") != null).forEach(r -> {
                    String body = "انتهى إلحاق «" + r.get("unit") + "»، وما زال جزؤها من «" + r.get("site") + "» قائماً. يبقى حتى تنهيه الوحدة صاحبة الأرض أو يُجدَّد الإلحاق.";
                    tell((UUID) r.get("owner_id"), null, "جزء ينتظر قراركم", body);
                    tell((UUID) r.get("unit_id"), null, "انتهى الإلحاق والجزء قائم", body);
                });
    }

    private void tell(UUID unit, UUID except, String title, String body) {
        Set<UUID> people = new LinkedHashSet<>(places.scope(PlaceResolver.UNIT_OPERATIONS_ROLE, unit).people());
        people.addAll(places.scope("UNIT_ACCESS_MANAGER", unit).people());
        people.remove(except);
        for (UUID person : people) {
            jdbc.sql("insert into notification(id, person_id, kind, title, body, created_at, link) values (:id, :p, 'LAND_PART', :t, :b, :now, :l)")
                    .param("id", UUID.randomUUID()).param("p", person).param("t", title).param("b", body).param("now", Db.ts(clock.instant())).param("l", "#org/" + unit).update();
        }
    }
}
