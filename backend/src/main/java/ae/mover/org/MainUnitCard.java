package ae.mover.org;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Ref;
import ae.mover.stationing.OrgHierarchy;
import ae.mover.stationing.OrgUnit;

/**
 * «الوحدة الرئيسية» on «الوحدات» (owner-approved 16 Dec 2026; ADR-132): whether a unit is a main unit and its identifier is
 * right, or which main unit it belongs to, with what HR says of it. HR decides (MAIN_UNIT_ID = ID on an open unit, at any level);
 * where it says nothing — the units are here but HR is not connected yet — the system administrator may declare the main unit
 * (owner, 17 Dec 2026; ADR-136), until HR says it. Everything below a main unit, at every level without end, is its
 * sub-unit: the tree says so, never MAIN_UNIT_ID alone; another main unit inside the branch is the limit. The facts are those of the
 * last synchronisation, whose date the card shows.
 */
@Service
public class MainUnitCard {

    /** Sub-units listed before «عرض الكل», and the most listed at once. */
    static final int ROWS = 50;
    static final int ROWS_ALL = 5000;

    public enum Kind { MAIN, SUB, WARN }

    public record SubUnit(String id, String name, Integer level, int depth, String number, String mainNumber) {
    }

    public record LevelCount(Integer level, int units) {
    }

    /** @param main the main unit it belongs to (null on a main unit, and where none is known) */
    public record Card(String id, String name, Kind kind, String title, String text, Ref main, String number, String mainNumber,
                       Integer level, int below, String hrState, String syncedAt, List<LevelCount> levels, List<SubUnit> units,
                       boolean declared, boolean canDeclare) {
    }

    /** One unit the search of «الوحدات الرئيسية» found: whether it is a main unit, by whose word, or under which one it stands. */
    public record Found(String id, String name, String code, String number, boolean active, boolean main, boolean declared, Ref under, String path,
                        boolean canDeclare, boolean directory) {
    }

    /** @param units every unit in TMRKZ's database; {@code mains}: the main ones; {@code hr}: HR is connected and switched on */
    public record Search(long units, long mains, boolean hr, String syncedAt, List<Found> found) {
    }

    public record DeclareInput(Boolean main, String reason) {
    }

    private record Hr(String mainNumber, boolean active, boolean main) {
    }

    private static final String SNAPSHOT = "(select s.id from hr_snapshot s where s.status = 'PUBLISHED')";

    /** The branch of {@code :id}, top first and each unit under its parent, down to — and without — the next main units. */
    private static final String BELOW = """
            with recursive mains as materialized (
              select organization_id as id from main_unit),
            t(id, depth, path) as (
              select cast(:id as uuid), 0, array[]::text[]
              union all
              select o.id, t.depth + 1, t.path || (o.name || o.id::text) from organization o join t on o.parent_id = t.id
               where o.status = 'ACTIVE' and t.depth < 64 and not exists (select 1 from mains m where m.id = o.id))
            """;

    private final JdbcClient jdbc;
    private final OrgHierarchy hierarchy;

    private final AuditService audit;

    public MainUnitCard(JdbcClient jdbc, OrgHierarchy hierarchy, AuditService audit) {
        this.jdbc = jdbc;
        this.hierarchy = hierarchy;
        this.audit = audit;
    }

    // ---- looking for one, and declaring one (ADR-136) ---------------------------------------------------------------

    /**
     * The units already in TMRKZ's database whose name, code or HR number holds {@code q} — every main unit when nothing is written —
     * each with whether it is a main unit. It asks the database only, so it answers before HR is connected.
     */
    public Search search(AccessContext ctx, String q) {
        ctx.require(Permission.CONFIGURE);
        String key = q == null ? "" : q.trim();
        if (key.length() > 120) {
            throw ApiException.validation("نص البحث أطول من المسموح.");
        }
        String base = "select o.id, o.name, o.code, o.source_external_id, o.status = 'ACTIVE' as active, mu.said_by, " + SILENT + " as silent"
                + " from organization o left join main_unit mu on mu.organization_id = o.id where ";
        List<Found> found = (key.isEmpty()
                ? jdbc.sql(base + "mu.organization_id is not null order by o.name limit 300")
                : jdbc.sql(base + "(o.name ilike :q or o.code ilike :q or o.source_external_id ilike :q)"
                        + " order by (o.source_external_id = :k or o.code = :k or o.name = :k) desc nulls last, mu.organization_id is null, o.name limit 40")
                        .param("q", "%" + key.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%").param("k", key))
                .query((rs, n) -> {
                    UUID id = Db.uuid(rs, "id");
                    boolean main = rs.getString("said_by") != null;
                    List<OrgUnit> path = hierarchy.path(id);
                    OrgUnit under = main ? null : path.stream().filter(OrgUnit::main).findFirst().orElse(null);
                    List<String> above = new java.util.ArrayList<>(path.stream().skip(1).limit(3).map(OrgUnit::name).toList());
                    java.util.Collections.reverse(above);
                    return new Found(id.toString(), rs.getString("name"), rs.getString("code"), rs.getString("source_external_id"), rs.getBoolean("active"),
                            main, "LOCAL".equals(rs.getString("said_by")), under == null ? null : Ref.of(under.id(), under.name()),
                            String.join(" ‹ ", above), rs.getBoolean("active") && rs.getBoolean("silent"), "DIRECTORY".equals(rs.getString("said_by")));
                }).list();
        return new Search(jdbc.sql("select count(*) from organization where status = 'ACTIVE'").query(Long.class).single(),
                jdbc.sql("select count(*) from main_unit").query(Long.class).single(),
                jdbc.sql("select count(*) from hr_source where enabled").query(Long.class).single() > 0, synced(), found);
    }

    /** HR says nothing about which main unit {@code o} belongs to: only then may it be said here. */
    private static final String SILENT = "not exists (select 1 from hr_unit h where h.external_id = o.source_external_id"
            + " and (h.is_main or h.main_external_id is not null) and h.snapshot_id = " + SNAPSHOT + ")";

    private String synced() {
        return jdbc.sql("select published_at from hr_snapshot where status = 'PUBLISHED'").query((rs, n) -> Db.iso(rs, "published_at")).optional().orElse(null);
    }

    private boolean silent(UUID id) {
        return jdbc.sql("select count(*) from organization o where o.id = :id and o.status = 'ACTIVE' and " + SILENT).param("id", id).query(Integer.class).single() > 0;
    }

    /** «تحديد كوحدة رئيسية», or taking that back: where HR has not said which main unit this is or belongs to. */
    @Transactional
    public Card declare(AccessContext ctx, UUID id, DeclareInput in) {
        ctx.require(Permission.CONFIGURE);
        String why = in == null || in.reason() == null ? "" : in.reason().trim();
        if (why.length() < 3) {
            throw ApiException.validation("اكتب السبب.");
        }
        String name = jdbc.sql("select name from organization where id = :id for update").param("id", id).query(String.class).optional()
                .orElseThrow(ApiException::notFound);
        boolean main = Boolean.TRUE.equals(in.main());
        if (main && !silent(id)) {
            throw ApiException.validation("حددت الموارد البشرية الوحدة الرئيسية لهذه الوحدة (أو الوحدة متوقفة)؛ لا تُحدَّد هنا.");
        }
        int changed = main
                ? jdbc.sql("insert into unit_main_local(organization_id, declared_by, reason) values (:id, :by, :why) on conflict (organization_id) do nothing")
                        .param("id", id).param("by", ctx.personId()).param("why", why).update()
                : jdbc.sql("delete from unit_main_local where organization_id = :id").param("id", id).update();
        if (changed > 0) {
            audit.recordAs(ctx.actor(), main ? "MAIN_UNIT_DECLARED" : "MAIN_UNIT_WITHDRAWN", "ORGANIZATION", id.toString(), name, java.util.Map.of(), why);
        }
        return of(ctx, id, false);
    }

    public Card of(AccessContext ctx, UUID id, boolean everything) {
        ctx.require(Permission.CONFIGURE);
        List<OrgUnit> path = hierarchy.path(id);
        if (path.isEmpty()) {
            throw ApiException.notFound();
        }
        OrgUnit unit = path.get(0);
        String number = unit.externalId();
        Hr hr = hr(number);
        OrgUnit main = path.stream().filter(OrgUnit::main).findFirst().orElse(null);
        String synced = synced();
        String declared = jdbc.sql("select to_char(l.declared_at at time zone 'Asia/Dubai', 'YYYY-MM-DD') || coalesce(' — ' || p.display_name, '') from unit_main_local l"
                + " join main_unit mu on mu.organization_id = l.organization_id and mu.said_by = 'LOCAL' left join person p on p.id = l.declared_by"
                + " where l.organization_id = :id").param("id", id).query(String.class).optional().orElse(null);
        List<LevelCount> levels = jdbc.sql(BELOW + "select h.level, count(*) as n from t join organization o on o.id = t.id"
                        + " left join hr_unit h on h.external_id = o.source_external_id and h.snapshot_id = " + SNAPSHOT
                        + " where t.depth > 0 group by h.level order by h.level nulls last").param("id", id)
                .query((rs, n) -> new LevelCount((Integer) rs.getObject("level"), rs.getInt("n"))).list();
        int below = levels.stream().mapToInt(LevelCount::units).sum();
        List<SubUnit> units = jdbc.sql(BELOW + "select o.id, o.name, h.level, t.depth, o.source_external_id, h.main_external_id from t"
                        + " join organization o on o.id = t.id"
                        + " left join hr_unit h on h.external_id = o.source_external_id and h.snapshot_id = " + SNAPSHOT
                        + " where t.depth > 0 order by t.path limit :max").param("id", id).param("max", everything ? ROWS_ALL : ROWS)
                .query((rs, n) -> new SubUnit(rs.getString("id"), rs.getString("name"), (Integer) rs.getObject("level"), rs.getInt("depth"),
                        rs.getString("source_external_id"), rs.getString("main_external_id"))).list();
        String[] said = declared != null ? new String[] {"MAIN", "هذه وحدة رئيسية — محددة في تمركز",
                "حُددت هنا " + declared + ". إذا ذكرت الموارد البشرية وحدتها الرئيسية لاحقاً فقولها هو المعتمد."} : verdict(id, unit, hr, main, synced);
        return new Card(id.toString(), unit.name(), Kind.valueOf(said[0]), said[1], said[2],
                main == null || main.id().equals(id) ? null : Ref.of(main.id(), main.name()), number, hr == null ? null : hr.mainNumber(),
                unit.level(), below, state(number, hr), synced, levels, units,
                declared != null, silent(id));
    }

    private Hr hr(String number) {
        return number == null ? null : jdbc.sql("select main_external_id, active, is_main from hr_unit where external_id = :e and snapshot_id = " + SNAPSHOT)
                .param("e", number).query((rs, n) -> new Hr(rs.getString("main_external_id"), rs.getBoolean("active"), rs.getBoolean("is_main")))
                .optional().orElse(null);
    }

    private static String state(String number, Hr hr) {
        return number == null ? "محلية — لا رقم لها" : hr == null ? "غير موجودة في آخر مزامنة" : hr.active() ? "نشطة" : "مغلقة";
    }

    /** Kind, title and the sentence under it. */
    private String[] verdict(UUID id, OrgUnit unit, Hr hr, OrgUnit main, String synced) {
        String number = unit.externalId();
        String points = hr == null ? null : hr.mainNumber();
        boolean self = number != null && number.equals(points);
        if (self && !hr.active()) {
            return new String[] {"WARN", "كانت وحدة رئيسية، ولم تعد نشطة في الموارد البشرية", "رقمها " + number + " يساوي رقم الوحدة الرئيسية، وهي مغلقة."};
        }
        if (self && unit.main()) {
            return new String[] {"MAIN", "هذه وحدة رئيسية — المعرّف صحيح", "رقمها " + number + " يساوي رقم الوحدة الرئيسية في الموارد البشرية."};
        }
        String directory = jdbc.sql("select coalesce(d.main_name, '') || coalesce('، رقمها ' || d.main_number, '') from unit_main_directory d"
                + " join main_unit mu on mu.organization_id = d.organization_id and mu.said_by = 'DIRECTORY' where d.organization_id = :id")
                .param("id", id).query(String.class).optional().orElse(null);
        if (directory != null) {
            return new String[] {"MAIN", "هذه وحدة رئيسية — معروفة من بيانات الدخول", "يذكرها الدليل المؤسسي وحدةً رئيسية لمنسوبيها: " + directory + "."};
        }
        if (self || unit.main()) {
            // rows stored before the rule last changed: the next synchronisation settles them
            return new String[] {"WARN", "تُحدَّث مع المزامنة القادمة", "رقمها " + number + "، ورقم الوحدة الرئيسية عندها " + or(points) + "."};
        }
        if (main != null) {
            String name = "«" + main.name() + "»";
            if (number == null) {
                return sub(name, "وحدة محلية بلا رقم في الموارد البشرية؛ تتبع " + name + " في الهيكل.");
            }
            if (points == null) {
                return sub(name, "رقمها " + number + "، ولا رقم وحدة رئيسية لها في الموارد البشرية؛ تتبع " + name + " في الهيكل.");
            }
            if (points.equals(main.externalId())) {
                return sub(name, "رقمها " + number + "، ورقم الوحدة الرئيسية عندها " + points + " وهو رقم " + name + ".");
            }
            String end = mainByNumber(points);
            return Objects.equals(end, main.externalId())
                    ? sub(name, "رقمها " + number + "، ورقم الوحدة الرئيسية عندها " + points + " ويصل إلى " + name + " (" + end + ").")
                    : new String[] {"WARN", "الهيكل يضعها تحت " + name + "، والموارد البشرية تشير إلى غيرها",
                            "رقمها " + number + "، ورقم الوحدة الرئيسية عندها " + points + "، ورقم " + name + " هو " + main.externalId() + "."};
        }
        if (synced == null) {
            return new String[] {"WARN", "لا تُعرف لها وحدة رئيسية", "تُعرف تلقائياً من الموارد البشرية، أو من بيانات الدخول عند دخول أحد منسوبيها."};
        }
        long mains = jdbc.sql("""
                with recursive t(id, depth) as (select cast(:id as uuid), 0
                  union all select o.id, t.depth + 1 from organization o join t on o.parent_id = t.id where o.status = 'ACTIVE' and t.depth < 64)
                select count(*) from t join main_unit mu on mu.organization_id = t.id""").param("id", id).query(Long.class).single();
        return mains > 0
                ? new String[] {"WARN", "ليست رئيسية ولا فرعية: هي فوق الوحدات الرئيسية", "عدد الوحدات الرئيسية تحتها: " + mains + "."}
                : new String[] {"WARN", "لا تُعرف لها وحدة رئيسية", "لا توجد وحدة رئيسية فوقها في الهيكل ولا تحتها."};
    }

    private static String[] sub(String name, String text) {
        return new String[] {"SUB", "هذه وحدة فرعية — وحدتها الرئيسية " + name, text};
    }

    private static String or(String s) {
        return s == null ? "—" : s;
    }

    /** The main unit a MAIN_UNIT_ID leads to: the number is followed up to the unit that names itself; null when it leads nowhere. */
    private String mainByNumber(String number) {
        Set<String> seen = new HashSet<>();
        String at = number;
        while (at != null && seen.add(at)) {
            Hr hr = hr(at);
            if (hr == null) {
                return null;
            }
            if (at.equals(hr.mainNumber())) {
                return hr.active() ? at : null;
            }
            at = hr.mainNumber();
        }
        return null;
    }
}
