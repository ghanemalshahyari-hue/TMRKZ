package ae.mover.org;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Ref;
import ae.mover.stationing.OrgHierarchy;
import ae.mover.stationing.OrgUnit;

/**
 * «الوحدة الرئيسية» on «الوحدات» (owner-approved 16 Dec 2026; ADR-132): whether a unit is a main unit and its identifier is
 * right, or which main unit it belongs to, with what HR says of it. READ ONLY: HR decides (MAIN_UNIT_ID = ID on an open unit,
 * at any level) and nobody declares a main unit here. Everything below a main unit, at every level without end, is its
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
                       Integer level, int below, String hrState, String syncedAt, List<LevelCount> levels, List<SubUnit> units) {
    }

    private record Hr(String mainNumber, boolean active, boolean main) {
    }

    private static final String SNAPSHOT = "(select s.id from hr_snapshot s where s.status = 'PUBLISHED')";

    /** The branch of {@code :id}, top first and each unit under its parent, down to — and without — the next main units. */
    private static final String BELOW = """
            with recursive mains as materialized (
              select o.id from organization o join hr_unit h on h.external_id = o.source_external_id and h.is_main and h.snapshot_id = %1$s),
            t(id, depth, path) as (
              select cast(:id as uuid), 0, array[]::text[]
              union all
              select o.id, t.depth + 1, t.path || (o.name || o.id::text) from organization o join t on o.parent_id = t.id
               where o.status = 'ACTIVE' and t.depth < 64 and not exists (select 1 from mains m where m.id = o.id))
            """.formatted(SNAPSHOT);

    private final JdbcClient jdbc;
    private final OrgHierarchy hierarchy;

    public MainUnitCard(JdbcClient jdbc, OrgHierarchy hierarchy) {
        this.jdbc = jdbc;
        this.hierarchy = hierarchy;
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
        String synced = jdbc.sql("select published_at from hr_snapshot where status = 'PUBLISHED'")
                .query((rs, n) -> Db.iso(rs, "published_at")).optional().orElse(null);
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
        String[] said = verdict(id, unit, hr, main, synced);
        return new Card(id.toString(), unit.name(), Kind.valueOf(said[0]), said[1], said[2],
                main == null || main.id().equals(id) ? null : Ref.of(main.id(), main.name()), number, hr == null ? null : hr.mainNumber(),
                unit.level(), below, state(number, hr), synced, levels, units);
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
            return new String[] {"WARN", "كانت وحدة رئيسية، ولم تعد نشطة في الموارد البشرية", "رقمها " + number + " يساوي MAIN_UNIT_ID، وهي مغلقة."};
        }
        if (self && unit.main()) {
            return new String[] {"MAIN", "هذه وحدة رئيسية — المعرّف صحيح", "رقمها " + number + " يساوي MAIN_UNIT_ID في الموارد البشرية."};
        }
        if (self || unit.main()) {
            // rows stored before the rule last changed: the next synchronisation settles them
            return new String[] {"WARN", "تُحدَّث مع المزامنة القادمة", "رقمها " + number + "، وMAIN_UNIT_ID عندها " + or(points) + "."};
        }
        if (main != null) {
            String name = "«" + main.name() + "»";
            if (number == null) {
                return sub(name, "وحدة محلية بلا رقم في الموارد البشرية؛ تتبع " + name + " في الهيكل.");
            }
            if (points == null) {
                return sub(name, "رقمها " + number + "، ولا MAIN_UNIT_ID لها في الموارد البشرية؛ تتبع " + name + " في الهيكل.");
            }
            if (points.equals(main.externalId())) {
                return sub(name, "رقمها " + number + "، وMAIN_UNIT_ID عندها " + points + " وهو رقم " + name + ".");
            }
            String end = mainByNumber(points);
            return Objects.equals(end, main.externalId())
                    ? sub(name, "رقمها " + number + "، وMAIN_UNIT_ID عندها " + points + " ويصل إلى " + name + " (" + end + ").")
                    : new String[] {"WARN", "الهيكل يضعها تحت " + name + "، والموارد البشرية تشير إلى غيرها",
                            "رقمها " + number + "، وMAIN_UNIT_ID عندها " + points + "، ورقم " + name + " هو " + main.externalId() + "."};
        }
        if (synced == null) {
            return new String[] {"WARN", "لا تُعرف لها وحدة رئيسية", "لم تُزامَن الوحدات من الموارد البشرية بعد."};
        }
        long mains = jdbc.sql("""
                with recursive t(id, depth) as (select cast(:id as uuid), 0
                  union all select o.id, t.depth + 1 from organization o join t on o.parent_id = t.id where o.status = 'ACTIVE' and t.depth < 64)
                select count(*) from t join organization o on o.id = t.id join hr_unit h on h.external_id = o.source_external_id and h.is_main
                  and h.snapshot_id = """ + SNAPSHOT).param("id", id).query(Long.class).single();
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
