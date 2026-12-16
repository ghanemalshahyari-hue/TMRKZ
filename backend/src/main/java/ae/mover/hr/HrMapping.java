package ae.mover.hr;

import java.math.BigDecimal;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The HR read contract, compatible with TNQL: business semantics are fixed in code (canonical fields and which are
 * required); the source implementation (view and column names) comes from a published mapping version. Only identity,
 * affiliation, status, position and rank fields exist here — health, passport, contact and similar data cannot be
 * mapped, so they are never selected. Rank was added on the owner's request of 16 Nov 2026 (separate الرتبة column in
 * «إدارة الصلاحيات», as TNQL), optional.
 */
public final class HrMapping {

    private HrMapping() {
    }

    public enum Entity { UNIT, PERSON }

    public record Canonical(Entity entity, String field, boolean required, String label) {
    }

    public static final List<Canonical> CANONICAL = List.of(
            new Canonical(Entity.UNIT, "external_unit_id", true, "معرف الجهة في المصدر"),
            new Canonical(Entity.UNIT, "name", true, "اسم الجهة"),
            new Canonical(Entity.UNIT, "parent_external_unit_id", true, "معرف الجهة الأم (فارغ للجذر)"),
            new Canonical(Entity.UNIT, "status", true, "حالة الجهة"),
            new Canonical(Entity.UNIT, "code", false, "رمز الجهة"),
            new Canonical(Entity.UNIT, "name_en", false, "الاسم بالإنجليزية"),
            new Canonical(Entity.UNIT, "level", false, "مستوى الجهة"),
            // the main unit (owner, 16 Nov 2026): a unit whose MAIN_UNIT_ID is its own ID; never a flag, never a name
            new Canonical(Entity.UNIT, "main_external_unit_id", false, "معرف الوحدة الرئيسية (MAIN_UNIT_ID) — الوحدة الرئيسية هي التي يشير فيها إلى نفسها"),
            new Canonical(Entity.PERSON, "external_person_id", true, "معرف الشخص في المصدر"),
            new Canonical(Entity.PERSON, "employee_number", true, "الرقم الوظيفي"),
            new Canonical(Entity.PERSON, "full_name", true, "الاسم الكامل"),
            new Canonical(Entity.PERSON, "unit_external_id", true, "معرف جهة الانتماء"),
            new Canonical(Entity.PERSON, "status_text", true, "حالة الخدمة"),
            new Canonical(Entity.PERSON, "legacy_employee_number", false, "الرقم الوظيفي السابق"),
            new Canonical(Entity.PERSON, "domain_account", false, "حساب النطاق"),
            new Canonical(Entity.PERSON, "position_id", false, "معرف المنصب"),
            new Canonical(Entity.PERSON, "position", false, "المنصب"),
            new Canonical(Entity.PERSON, "job", false, "الوظيفة"),
            // TNQL's GRADE_NAME; shown in its own column of «إدارة الصلاحيات» (owner, 16 Nov 2026)
            new Canonical(Entity.PERSON, "rank", false, "الرتبة"),
            // TNQL leaves out approvers HR marks away; any value here means away now, empty means available (ADR-059)
            new Canonical(Entity.PERSON, "leave_status", false, "حالة الإجازة أو الغياب (فارغ = متاح)"));

    /**
     * {@code path_parent} (TNQL compatibility, owner 11 Nov 2026): TNQL's unit view carries no direct parent column; the
     * parent is the second-to-last segment of the ID path UNIT_PATH («\1\2\3»), as TNQL's own organisation sync reads it.
     */
    public static final Set<String> TRANSFORMS = Set.of("none", "trim", "upper", "lower", "first_non_empty", "path_parent");
    public static final Set<String> OPERATORS = Set.of("EQUALS", "IN", "NOT_EQUALS");

    /** View names may be schema-qualified; columns are plain identifiers. Both are checked against metadata too. */
    static final Pattern VIEW_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_$#]{0,127}(\\.[A-Za-z][A-Za-z0-9_$#]{0,127})?$");
    static final Pattern COLUMN_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_$#]{0,127}$");

    public record Field(Entity entity, String field, String column, String transform, List<String> alternates, boolean enabled) {
    }

    public record Rule(String column, String operator, List<String> values) {
    }

    public record Definition(List<Field> fields, Map<Entity, Rule> rules) {
    }

    /**
     * The main unit («الوحدة الرئيسية», owner 16 Nov 2026): the root of its branch, the unit every unit below it reports to.
     * It is told by the data alone — its MAIN_UNIT_ID points to its own ID; a unit below it points up to it. Never by its
     * name («قيادة», «مديرية», «إدارة» are functional labels) and never by a flag column (set to one default value on nearly
     * every row in the source, it carries no meaning). MAIN_UNIT_ID is therefore not the direct parent: a main unit would
     * be its own parent; the parent comes from the ID path (UNIT_PATH with path_parent). UTP_ID is a unit type, neither.
     */
    public static final String MAIN_FIELD = "main_external_unit_id";
    static final String LEGACY_MAIN_FLAG = "is_main";
    static final String MAIN_FLAG_REFUSED = "علم الوحدة الرئيسية لا يُعتمد عليه: الوحدة الرئيسية هي التي يشير فيها MAIN_UNIT_ID إلى معرفها نفسه"
            + " — عيّن الحقل main_external_unit_id بدلاً منه";
    static final String MAIN_IS_NOT_PARENT = "MAIN_UNIT_ID يدل على الوحدة الرئيسية وليس على الجهة الأم (الوحدة الرئيسية تشير فيه إلى نفسها)"
            + " — خذ الجهة الأم من مسار المعرفات UNIT_PATH بالتحويل path_parent";

    /**
     * True when the unit row says it is a main unit: its main-unit reference is its own ID, and the unit is open. HR keeps the
     * closed copies of a restructured command beside the live one with the same self-reference (ADR-132, as TNQL).
     */
    public static boolean isMain(Map<String, String> unit) {
        String id = unit.get("external_unit_id");
        String main = unit.get(MAIN_FIELD);
        return id != null && main != null && id.trim().equals(main.trim()) && Boolean.parseBoolean(unit.get("active"));
    }

    private static Field unitField(Definition def, String name) {
        return def.fields().stream().filter(f -> f.entity() == Entity.UNIT && name.equals(f.field()) && f.enabled()).findFirst().orElse(null);
    }

    public static Canonical canonical(Entity entity, String field) {
        return CANONICAL.stream().filter(c -> c.entity() == entity && c.field().equals(field)).findFirst().orElse(null);
    }

    /** Structural problems of a definition, independent of the source (unknown fields, transforms, identifiers). */
    public static List<String> structuralProblems(Definition def) {
        List<String> problems = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Field f : def.fields()) {
            if (f.entity() == Entity.UNIT && LEGACY_MAIN_FLAG.equals(f.field())) {
                problems.add(MAIN_FLAG_REFUSED);
                continue;
            }
            if (f.entity() == null || canonical(f.entity(), f.field()) == null) {
                problems.add("حقل غير معروف في العقد: " + f.field());
                continue;
            }
            if (!seen.add(f.entity() + ":" + f.field())) {
                problems.add("الحقل مكرر في التعيين: " + f.field());
            }
            if (f.column() == null || !COLUMN_NAME.matcher(f.column()).matches()) {
                problems.add("اسم عمود غير صالح للحقل " + f.field());
            }
            String t = f.transform() == null ? "none" : f.transform();
            if (!TRANSFORMS.contains(t)) {
                problems.add("تحويل غير مسموح للحقل " + f.field());
            }
            if ("path_parent".equals(t) && !(f.entity() == Entity.UNIT && "parent_external_unit_id".equals(f.field()))) {
                problems.add("التحويل path_parent لحقل الجهة الأم فقط");
            }
            if ("first_non_empty".equals(t) && (f.alternates() == null || f.alternates().isEmpty())) {
                problems.add("التحويل first_non_empty يحتاج عموداً بديلاً واحداً على الأقل للحقل " + f.field());
            }
            for (String alt : f.alternates() == null ? List.<String>of() : f.alternates()) {
                if (!COLUMN_NAME.matcher(alt).matches()) {
                    problems.add("اسم عمود بديل غير صالح للحقل " + f.field());
                }
            }
        }
        Field parent = unitField(def, "parent_external_unit_id");
        Field main = unitField(def, MAIN_FIELD);
        if (parent != null && main != null && parent.column() != null && parent.column().equalsIgnoreCase(main.column())
                && !"path_parent".equals(parent.transform())) {
            problems.add(MAIN_IS_NOT_PARENT);
        }
        for (Canonical c : CANONICAL) {
            if (c.required() && def.fields().stream().noneMatch(f -> f.entity() == c.entity() && f.field().equals(c.field()) && f.enabled())) {
                problems.add("الحقل الإلزامي غير معيّن: " + c.field());
            }
        }
        for (Entity e : Entity.values()) {
            Rule r = def.rules() == null ? null : def.rules().get(e);
            if (r == null || r.column() == null || !COLUMN_NAME.matcher(r.column()).matches() || !OPERATORS.contains(r.operator())
                    || r.values() == null || r.values().isEmpty()) {
                problems.add("قاعدة السجل النشط غير مكتملة لـ " + (e == Entity.UNIT ? "الجهات" : "الأشخاص"));
            }
        }
        return problems;
    }

    /** Problems against discovered metadata: every chosen column must exist in its view (case-insensitive). */
    public static List<String> metadataProblems(Definition def, Map<Entity, List<String>> discovered) {
        List<String> problems = new ArrayList<>(structuralProblems(def));
        for (Entity e : Entity.values()) {
            if (discovered == null || discovered.get(e) == null || discovered.get(e).isEmpty()) {
                problems.add("لم تُكتشف أعمدة " + (e == Entity.UNIT ? "عرض الجهات" : "عرض الأشخاص") + " بعد.");
            }
        }
        if (!problems.isEmpty()) {
            return problems;
        }
        for (Field f : def.fields()) {
            if (!f.enabled()) {
                continue;
            }
            for (String col : columnsOf(f)) {
                if (resolve(discovered.get(f.entity()), col) == null) {
                    problems.add("العمود غير موجود في المصدر للحقل " + f.field() + ": " + col);
                }
            }
        }
        for (Entity e : Entity.values()) {
            if (resolve(discovered.get(e), def.rules().get(e).column()) == null) {
                problems.add("عمود قاعدة السجل النشط غير موجود في المصدر: " + def.rules().get(e).column());
            }
        }
        return problems;
    }

    private static List<String> columnsOf(Field f) {
        List<String> cols = new ArrayList<>();
        cols.add(f.column());
        if ("first_non_empty".equals(f.transform()) && f.alternates() != null) {
            cols.addAll(f.alternates());
        }
        return cols;
    }

    static String resolve(List<String> available, String column) {
        if (available == null || column == null) {
            return null;
        }
        for (String a : available) {
            if (a.equalsIgnoreCase(column)) {
                return a;
            }
        }
        return null;
    }

    /** A mapping bound to the exact column spellings reported by the source metadata. */
    public static final class Compiled {
        private final Map<Entity, List<String>> select = new EnumMap<>(Entity.class);
        private final Map<Entity, List<Field>> fields = new EnumMap<>(Entity.class);
        private final Map<Entity, Rule> rules = new EnumMap<>(Entity.class);
        private final Map<String, String> exact = new LinkedHashMap<>();

        public List<String> columns(Entity e) {
            return select.get(e);
        }

        /** Canonical values of one source row (column → raw value), plus {@code active} from the active rule. */
        public Map<String, String> convert(Entity e, Map<String, Object> row) {
            Map<String, String> out = new LinkedHashMap<>();
            for (Field f : fields.get(e)) {
                String value = null;
                if ("first_non_empty".equals(f.transform())) {
                    for (String col : columnsOf(f)) {
                        value = text(row.get(exact.get(e + ":" + col.toUpperCase(Locale.ROOT))));
                        if (value != null) {
                            break;
                        }
                    }
                } else {
                    value = text(row.get(exact.get(e + ":" + f.column().toUpperCase(Locale.ROOT))));
                    if (value != null && "path_parent".equals(f.transform())) {
                        value = pathParent(value);
                    } else if (value != null && "upper".equals(f.transform())) {
                        value = value.toUpperCase(Locale.ROOT);
                    } else if (value != null && "lower".equals(f.transform())) {
                        value = value.toLowerCase(Locale.ROOT);
                    }
                }
                out.put(f.field(), value);
            }
            // a unit is never its own parent (a path of one segment, or a source that repeats the unit)
            if (e == Entity.UNIT && out.get("parent_external_unit_id") != null && out.get("parent_external_unit_id").equals(out.get("external_unit_id"))) {
                out.put("parent_external_unit_id", null);
            }
            Rule r = rules.get(e);
            String actual = text(row.get(exact.get(e + ":" + r.column().toUpperCase(Locale.ROOT))));
            boolean match = actual != null && r.values().stream().anyMatch(v -> v.trim().equals(actual));
            out.put("active", String.valueOf("NOT_EQUALS".equals(r.operator()) ? actual != null && !match : match));
            return out;
        }

        /**
         * A field's value as {@link #convert} reads it, as SQL for a WHERE clause (ADR-065: people are read by key, never all of
         * them): the exact column spelling from the source metadata, quoted, with the transform applied where it changes the
         * value. A plain column stays bare so the source can use its index. Null when the field is not mapped.
         */
        String expression(Entity e, String field) {
            Field f = fields.get(e).stream().filter(x -> x.field().equals(field)).findFirst().orElse(null);
            if (f == null || "path_parent".equals(f.transform())) {
                return null;
            }
            List<String> cols = new ArrayList<>();
            for (String col : columnsOf(f)) {
                cols.add(quoted(exact.get(e + ":" + col.toUpperCase(Locale.ROOT))));
            }
            return switch (f.transform() == null ? "none" : f.transform()) {
                case "trim" -> "TRIM(" + cols.get(0) + ")";
                case "upper" -> "UPPER(TRIM(" + cols.get(0) + "))";
                case "lower" -> "LOWER(TRIM(" + cols.get(0) + "))";
                case "first_non_empty" -> "COALESCE(" + String.join(", ", cols.stream().map(c -> "NULLIF(TRIM(" + c + "), '')").toList()) + ")";
                default -> cols.get(0);
            };
        }

        /** {@code field IN (?, …)} over at most {@link Condition#MAX_LIST} values (Oracle's limit for one list); null when unmapped. */
        public Condition in(Entity e, String field, java.util.Collection<String> values) {
            String expr = expression(e, field);
            if (expr == null || values.isEmpty() || values.size() > Condition.MAX_LIST) {
                return null;
            }
            return new Condition(expr + " IN (" + String.join(", ", java.util.Collections.nCopies(values.size(), "?")) + ")",
                    List.copyOf(values));
        }

        /** {@code LOWER(field) = ?} with the value lower-cased; null when the field is not mapped. */
        public Condition equalsIgnoreCase(Entity e, String field, String value) {
            String expr = expression(e, field);
            return expr == null || value == null ? null : new Condition("LOWER(" + expr + ") = ?", List.of(value.toLowerCase(Locale.ROOT)));
        }
    }

    private static String quoted(String column) {
        if (column == null || !COLUMN_NAME.matcher(column).matches()) {
            throw new ContractException(List.of("اسم عمود غير صالح في بيانات المصدر."));
        }
        return "\"" + column + "\"";
    }

    /**
     * A WHERE clause over mapped columns (ADR-065): identifiers come from the source metadata through {@link Compiled} only, and
     * every value is a bind parameter, never part of the text.
     */
    public static final class Condition {
        public static final int MAX_LIST = 1000;
        private final String sql;
        private final List<String> binds;

        private Condition(String sql, List<String> binds) {
            this.sql = sql;
            this.binds = binds;
        }

        public String sql() {
            return sql;
        }

        public List<String> binds() {
            return binds;
        }

        /** Either condition; null stands for none. */
        public static Condition or(Condition a, Condition b) {
            if (a == null || b == null) {
                return a == null ? b : a;
            }
            List<String> all = new ArrayList<>(a.binds);
            all.addAll(b.binds);
            return new Condition("(" + a.sql + ") OR (" + b.sql + ")", List.copyOf(all));
        }
    }

    /** The second-to-last segment of an ID path («\1\2\3» → «2»); null for a root (one segment). */
    static String pathParent(String path) {
        List<String> parts = new ArrayList<>();
        for (String s : path.split("[\\\\/]")) {
            if (!s.isBlank()) {
                parts.add(s.trim());
            }
        }
        return parts.size() >= 2 ? parts.get(parts.size() - 2) : null;
    }

    public static Compiled compile(Definition def, Map<Entity, List<String>> discovered) {
        List<String> problems = metadataProblems(def, discovered);
        if (!problems.isEmpty()) {
            throw new ContractException(problems);
        }
        Compiled c = new Compiled();
        for (Entity e : Entity.values()) {
            Set<String> cols = new LinkedHashSet<>();
            List<Field> fs = new ArrayList<>();
            for (Field f : def.fields()) {
                if (f.entity() != e || !f.enabled()) {
                    continue;
                }
                fs.add(f);
                for (String col : columnsOf(f)) {
                    String exact = resolve(discovered.get(e), col);
                    cols.add(exact);
                    c.exact.put(e + ":" + col.toUpperCase(Locale.ROOT), exact);
                }
            }
            String ruleCol = resolve(discovered.get(e), def.rules().get(e).column());
            cols.add(ruleCol);
            c.exact.put(e + ":" + def.rules().get(e).column().toUpperCase(Locale.ROOT), ruleCol);
            c.select.put(e, List.copyOf(cols));
            c.fields.put(e, fs);
            c.rules.put(e, def.rules().get(e));
        }
        return c;
    }

    /** Normalises a JDBC value to text: Oracle NUMBER arrives as BigDecimal, so 1 and "1" compare equal. */
    static String text(Object value) {
        if (value == null) {
            return null;
        }
        String s;
        if (value instanceof BigDecimal d) {
            s = d.stripTrailingZeros().toPlainString();
        } else if (value instanceof Number n) {
            s = new BigDecimal(n.toString()).stripTrailingZeros().toPlainString();
        } else if (value instanceof java.sql.Timestamp t) {
            s = t.toInstant().toString();
        } else if (value instanceof TemporalAccessor || value instanceof java.util.Date) {
            s = value.toString();
        } else {
            s = value.toString();
        }
        s = s.strip();
        return s.isEmpty() ? null : s;
    }

    /** The mapping does not fit the source; nothing is guessed and the mirror is not touched. */
    public static final class ContractException extends RuntimeException {
        private final List<String> problems;

        public ContractException(List<String> problems) {
            super(String.join("؛ ", problems));
            this.problems = List.copyOf(problems);
        }

        public List<String> problems() {
            return problems;
        }
    }
}
