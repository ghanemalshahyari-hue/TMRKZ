package ae.mover.stationing;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.access.Grant;
import ae.mover.access.Permission;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Times;
import ae.mover.requests.DecisionService;
import ae.mover.requests.RequestViews;

/**
 * «متابعة الطلبات» read a page at a time (owner, 31 Dec 2026: «نفكر إنه عندنا 100,000 طلب»; ADR-173). The database finds, counts and
 * orders; only the rows of the page are built, by the same code and the same rights as an opened request. The number is searched
 * by its parts as in the movement programme: any of the year, the unit number and the serial, leading zeros not needed.
 */
@Service
public class RequestBoardService {

    static final int PAGE = 25;

    /** What the table is asked for. {@code chip}: all, needs, running, approved, rejected, cancelled, drafts. */
    public record Query(String chip, boolean mine, boolean facilities, String q, String year, String unitNo, String seq, String type,
                        List<String> states, List<UUID> units, boolean sub, String from, String to, Integer page, Integer size) {
    }

    private static final String S_APPROVED = "'APPROVED_NOT_ACTIVATED','ACTIVATED_PERMANENT','TEMPORARY_SCHEDULED','ACTIVE_TEMPORARY','TEMPORARY_RETURNED','EXTENSION_ACTIVATED'";
    private static final String S_CANCELLED = "'CANCELLED_BEFORE_ACTIVATION','TEMPORARY_CANCELLED_BEFORE_START'";
    private static final Map<String, String> CHIPS = new LinkedHashMap<>();
    static {
        CHIPS.put("all", "b.state <> 'DRAFT' and not b.cancelled");
        CHIPS.put("needs", "b.need");
        CHIPS.put("running", "(b.need or b.running) and not b.approved");
        CHIPS.put("approved", "b.approved");
        CHIPS.put("rejected", "b.state = 'REJECTED'");
        CHIPS.put("cancelled", "b.cancelled");
        CHIPS.put("drafts", "b.state = 'DRAFT'");
    }

    private final JdbcClient jdbc;
    private final RestationingService requests;
    private final RestationingLifecycle lifecycle;
    private final RequestViews facilities;
    private final DecisionService decisions;
    private final AccessService access;

    public RequestBoardService(JdbcClient jdbc, RestationingService requests, RestationingLifecycle lifecycle, RequestViews facilities,
                               DecisionService decisions, AccessService access) {
        this.jdbc = jdbc;
        this.requests = requests;
        this.lifecycle = lifecycle;
        this.facilities = facilities;
        this.decisions = decisions;
        this.access = access;
    }

    /** One page of the table with the counts over everything found. */
    public Map<String, Object> page(AccessContext ctx, Query f) {
        String chip = f.chip() == null || f.chip().isBlank() ? "all" : f.chip();
        String shown = CHIPS.get(chip);
        if (shown == null) {
            throw ApiException.validation("قائمة غير معروفة.");
        }
        Needs needs = needs(ctx, f.facilities());
        Map<String, Object> p = new HashMap<>();
        StringBuilder with = new StringBuilder();
        String where = search(f, p, with);
        String base = "with recursive " + with + rows(ctx, f.facilities(), needs, p);
        int size = f.size() == null ? PAGE : Math.clamp(f.size(), 1, 100);
        int page = f.page() == null ? 0 : Math.max(0, f.page());

        Map<String, Object> counts = new LinkedHashMap<>();
        StringBuilder sums = new StringBuilder();
        CHIPS.forEach((k, v) -> sums.append(sums.isEmpty() ? "" : ", ").append("count(*) filter (where ").append(v).append(") as ").append(k));
        counts.putAll(jdbc.sql(base + " select " + sums + " from b where " + where).params(p).query().singleRow());
        long total = ((Number) counts.get(chip)).longValue();

        p.put("needs_order", Db.ids(needs.order()));
        // a number typed alone: the requests whose serial it is come before those that only contain it
        Long serial = number(f.q());
        p.put("serial", serial == null ? -1L : serial);
        String order = "drafts".equals(chip) ? "b.updated_at desc, b.id"
                : "(b.number_seq = :serial) desc nulls last, array_position(string_to_array(:needs_order, ',')::uuid[], b.id) nulls last, b.created_at desc, b.id";
        List<Map.Entry<String, UUID>> ids = jdbc.sql(base + " select b.src, b.id from b where " + where + " and " + shown + " order by " + order
                        + " limit " + size + " offset " + (long) page * size).params(p)
                .query((rs, n) -> Map.entry(rs.getString("src"), Db.uuid(rs, "id"))).list();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", build(ctx, ids, needs));
        out.put("page", page);
        out.put("size", size);
        out.put("total", total);
        out.put("counts", counts);
        return out;
    }

    /** How many stationing requests of this type and these states this person may see. */
    long count(AccessContext ctx, String type, List<String> states) {
        Map<String, Object> p = new HashMap<>(Map.of("type", type, "states", String.join(",", states)));
        return jdbc.sql("with " + rows(ctx, false, new Needs(List.of(), Set.of(), Set.of()), p) + " select count(*) from b where b.type = :type and b.state = any(string_to_array(:states, ','))")
                .params(p).query(Long.class).single();
    }

    /** One request as a row of the table, whatever page it is on; empty when this person may not see it. */
    public List<Map<String, Object>> one(AccessContext ctx, UUID id, boolean facility) {
        return build(ctx, List.of(Map.entry(facility ? "f" : "s", id)), needs(ctx, facility));
    }

    /** What there is to choose from in the search: the types, the states and the units with requests, each with how many. */
    public Map<String, Object> choices(AccessContext ctx, boolean withFacilities) {
        Map<String, Object> p = new HashMap<>();
        String base = "with recursive " + rows(ctx, withFacilities, new Needs(List.of(), Set.of(), Set.of()), p);
        List<Map<String, Object>> states = new ArrayList<>();
        List<Map<String, Object>> units = new ArrayList<>();
        Set<String> types = new java.util.TreeSet<>();
        jdbc.sql(base + " select b.type, b.src, b.state, b.unit, count(*) as n from b where b.state <> 'DRAFT' group by grouping sets ((b.type), (b.src, b.state), (b.unit))")
                .params(p).query((rs, n) -> {
                    if (rs.getString("type") != null) {
                        types.add(rs.getString("type"));
                    } else if (rs.getString("state") != null) {
                        states.add(Map.of("source", rs.getString("src"), "state", rs.getString("state")));
                    } else if (rs.getString("unit") != null) {
                        units.add(Map.of("id", rs.getString("unit"), "count", rs.getLong("n")));
                    }
                    return null;
                }).list();
        return Map.of("types", types, "states", states, "units", units);
    }

    // ---- what this person may see ------------------------------------------------------------------------------

    /**
     * The requests within this person's reach, as {@link RestationingService#visible} and the facility requests' own predicate
     * decide them, asked of the database once. Each row built is confirmed again by the same rule.
     */
    private String rows(AccessContext ctx, boolean withFacilities, Needs needs, Map<String, Object> p) {
        // thousands of units may be under this person; only those with a request are confirmed
        Set<UUID> asked = new HashSet<>(jdbc.sql("select requesting_unit_id from restationing_request union select unnest(scope_units) from restationing_request union select owner_org_id from request")
                .query(UUID.class).list());
        p.put("me", ctx.personId());
        p.put("needs", Db.ids(needs.order()));
        List<String> ors = new ArrayList<>(List.of("q.requester_id = :me"));
        for (Permission x : List.of(Permission.VIEW, Permission.CREATE_RESTATIONING, Permission.DECIDE_UNIT_OPERATIONS, Permission.FINAL_APPROVE_STATIONING)) {
            within(ctx, x, "q.requesting_unit_id", p, asked).ifPresent(ors::add);
        }
        within(ctx, Permission.REQUEST_SITE_REGISTRATION, "q.requesting_unit_id", p, asked)
                .ifPresent(x -> ors.add("(q.purpose = '" + RestationingChecks.SITE_REGISTRATION + "' and " + x + ")"));
        if (ctx.canEverywhere(Permission.VIEW)) {
            ors.add("true");
        } else if (ctx.has(Permission.VIEW)) {
            ors.add("q.scope_units && string_to_array(:r_VIEW, ',')::uuid[]");
        }
        ors.add("""
                (q.state not in ('CANCELLED_BEFORE_ACTIVATION', 'LAPSED_NOT_ACTIVATED') and q.id in (select f.request_id from restationing_fyi f
                  where f.ended_at is null and f.organization_id in (select a.organization_id from affiliation a where a.person_id = :me and a.valid_to is null
                    union select um.organization_id from unit_member um where um.person_id = :me and um.ended_at is null)))""");
        // the units whose own approver this person is, and the units a stage was directed to where they hold its approval
        List<String> seats = new ArrayList<>();
        for (Grant g : ctx.grants()) {
            if (!g.isAll() && g.orgId() != null) {
                for (Permission x : Permission.values()) {
                    if (g.has(x)) {
                        seats.add(x.name() + ":" + g.orgId());
                    }
                }
            }
        }
        jdbc.sql("select distinct permission, directed_to from restationing_stage where directed_to is not null").query((rs, n) -> {
            UUID to = Db.uuid(rs, "directed_to");
            Permission.parse(rs.getString("permission")).filter(x -> ctx.canFor(x, to)).ifPresent(x -> seats.add("D" + x.name() + ":" + to));
            return null;
        }).list();
        if (!seats.isEmpty()) {
            p.put("seats", String.join(",", new HashSet<>(seats)));
            ors.add("""
                    q.id in (select st.request_id from restationing_stage st join restationing_request qq on qq.id = st.request_id and qq.route_no = st.route_no
                      where st.permission || ':' || st.unit_id = any(string_to_array(:seats, ','))
                         or 'D' || st.permission || ':' || st.directed_to = any(string_to_array(:seats, ',')))""");
        }
        String sql = """
                needed(id) as materialized (select unnest(string_to_array(:needs, ',')::uuid[])),
                b as materialized (
                  select 's' as src, q.id, q.purpose as type, q.requesting_unit_id as unit, q.requester_id as person, q.state, q.created_at, q.updated_at,
                         q.number_year, q.number_unit, q.number_seq, q.number_key, q.site_words as words, q.scope_units, coalesce(q.to_site, q.site_id) as to_site,
                         q.id in (select id from needed) as need,
                         q.state in (%s) as approved, q.state in (%s) as cancelled,
                         q.state in ('UNDER_REVIEW','RETURNED_FOR_CHANGES','PAUSED_HIERARCHY_CHANGED','CANCELLATION_PENDING','START_HELD_PENDING_CANCELLATION') as running
                    from restationing_request q where %s""".formatted(S_APPROVED, S_CANCELLED, "(" + String.join(" or ", ors) + ")");
        if (withFacilities) {
            // the unit of a request this person sees only in summary is not named to them, so it is neither searched nor counted
            String named = within(ctx, Permission.VIEW, "r.owner_org_id", p, asked).orElse("false");
            sql += """
                     union all
                      select 'f', r.id, 'FACILITY', case when r.created_by = :me or %s then r.owner_org_id end, null, r.status, r.created_at, r.updated_at,
                             r.number_year, null, r.number_seq, r.number_key, fold_ar(t.name || ' ' || case when r.created_by = :me or %s then coalesce(r.draft->>'subject', '') else '' end),
                             '{}'::uuid[], null::uuid, r.id in (select id from needed), r.status in ('APPROVED','CLOSED'), r.status = 'CANCELLED', r.status in ('SUBMITTED','RETURNED')
                        from request r join request_type t on t.code = r.type_code where %s and t.kind <> 'ACCESS'""".formatted(named, named, access.requestPredicate(ctx, p));
        }
        return sql + ")";
    }

    /** «this unit is where the person holds this right», or nothing when they hold it nowhere; {@code asked}: the units any request names. */
    private java.util.Optional<String> within(AccessContext ctx, Permission right, String unit, Map<String, Object> p, Set<UUID> asked) {
        if (!ctx.has(right)) {
            return java.util.Optional.empty();
        }
        if (ctx.canEverywhere(right)) {
            return java.util.Optional.of("true");
        }
        p.computeIfAbsent("r_" + right.name(), k -> Db.ids(requests.reach(ctx, right, asked)));
        return java.util.Optional.of(unit + " = any(string_to_array(:r_" + right.name() + ", ',')::uuid[])");
    }

    // ---- what waits for this person ----------------------------------------------------------------------------

    /** The requests that wait for this person, the longest waiting first; {@code toDecide}: the facility ones with a task open for them. */
    record Needs(List<UUID> order, Set<UUID> toDecide, Set<UUID> waiting) {
    }

    private Needs needs(AccessContext ctx, boolean withFacilities) {
        Map<UUID, Instant> since = new HashMap<>();
        requests.waitingFor(ctx).forEach((id, w) -> since.put(id, w.since()));
        Set<UUID> waiting = Set.copyOf(since.keySet());
        lifecycle.waitingFor(ctx).forEach(since::putIfAbsent);
        Set<UUID> toDecide = new HashSet<>();
        if (withFacilities) {
            if (ctx.has(Permission.REVIEW)) {
                decisions.myTasks(ctx).forEach(t -> toDecide.add(UUID.fromString(t.requestId())));
            }
            jdbc.sql("select id, updated_at from request where id = any(string_to_array(:ids, ',')::uuid[]) or (:edit and status = 'RETURNED' and created_by = :me)")
                    .param("ids", Db.ids(toDecide)).param("edit", ctx.has(Permission.EDIT)).param("me", ctx.personId())
                    .query((rs, n) -> since.put(Db.uuid(rs, "id"), Db.instant(rs, "updated_at"))).list();
        }
        return new Needs(since.entrySet().stream().sorted(Map.Entry.<UUID, Instant>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey).toList(), toDecide, waiting);
    }

    private List<Map<String, Object>> build(AccessContext ctx, List<Map.Entry<String, UUID>> ids, Needs needs) {
        Map<UUID, Map<String, Object>> rows = new HashMap<>();
        lifecycle.markPending(ctx, requests.rows(ctx, ids.stream().filter(e -> "s".equals(e.getKey())).map(Map.Entry::getValue).toList(), needs.waiting()))
                .forEach(m -> rows.put(UUID.fromString((String) m.get("id")), Map.of("source", "stationing", "request", m)));
        facilities.rows(ctx, ids.stream().filter(e -> "f".equals(e.getKey())).map(Map.Entry::getValue).toList())
                .forEach(r -> rows.put(UUID.fromString(r.id()), Map.of("source", "facility", "request", r, "toDecide", needs.toDecide().contains(UUID.fromString(r.id())))));
        return ids.stream().map(e -> rows.get(e.getValue())).filter(java.util.Objects::nonNull).toList();
    }

    // ---- the search --------------------------------------------------------------------------------------------

    private static final Pattern PARTS = Pattern.compile("(?i)(?:TMRKZ[\\s\\-/_]*)?(?:(20\\d\\d)[\\s\\-/_]+)?(\\d{1,15})[\\s\\-/_]+(\\d{1,15})");

    /** Digits typed in any keyboard, without the zeros in front; null when it is empty or not a number. */
    static Long number(String typed) {
        String d = latin(typed).replaceAll("\\s", "");
        return d.matches("\\d{1,15}") ? Long.valueOf(d) : null;
    }

    private static String latin(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : (s == null ? "" : s.trim()).toCharArray()) {
            b.append(Character.isDigit(c) ? (char) ('0' + Character.digit(c, 10)) : c);
        }
        return b.toString();
    }

    private static String like(String word) {
        return "%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private String search(Query f, Map<String, Object> p, StringBuilder with) {
        List<String> and = new ArrayList<>(List.of("true"));
        if (f.mine()) {
            and.add("(b.src = 's' and b.person = :me or b.src = 'f' and b.id in (select id from request where created_by = :me))");
        }
        part(and, p, "year", number(f.year()), "b.number_year = :no_year");
        part(and, p, "unit", number(f.unitNo()), "b.number_unit = :no_unit");
        part(and, p, "seq", number(f.seq()), "b.number_seq = :no_seq");
        String q = latin(f.q()).replaceAll("\\s+", " ");
        Matcher m = PARTS.matcher(q);
        if (m.matches()) {
            // «300102-22» or «2026-300102-22»: the parts of a number, zeros in front not needed; «2026-14»: a year and a serial
            p.put("q_unit", Long.valueOf(m.group(2)).toString());
            p.put("q_seq", Long.valueOf(m.group(3)));
            p.put("q_year", m.group(1) == null ? null : Integer.valueOf(m.group(1)));
            p.put("q_key", like(q.replaceAll("[\\s\\-/_]", "").toUpperCase(java.util.Locale.ROOT)));
            and.add("""
                    ((b.number_unit = :q_unit or b.number_year::text = :q_unit) and b.number_seq = :q_seq
                       and (cast(:q_year as int) is null or b.number_year = cast(:q_year as int)) or b.number_key like :q_key)""");
        } else {
            int n = 0;
            for (String word : q.split(" ")) {
                if (word.isBlank() || n == 6) {
                    continue;
                }
                String w = "w" + n++;
                p.put(w, like(word));
                p.put(w + "k", like(word.replaceAll("[\\-/_]", "").toUpperCase(java.util.Locale.ROOT)));
                // (select distinct: without it the database expects millions of units and reads them one by one for every request)
                // a unit by its name, with those under it; the camps by name, and the units that stand in them
                with.append("""
                        %1$s_u(id) as (select id from organization where fold_ar(name) like fold_ar(:%1$s)
                          union select o.id from organization o join %1$s_u on o.parent_id = %1$s_u.id),
                        %1$s_s(id) as materialized (select id from site where fold_ar(name) like fold_ar(:%1$s)),
                        """.formatted(w));
                and.add("""
                        (b.number_key like :%1$sk or b.words like fold_ar(:%1$s) or b.unit in (select distinct id from %1$s_u) or b.to_site in (select id from %1$s_s)
                          or b.person in (select id from person where fold_ar(display_name) like fold_ar(:%1$s))
                          or b.scope_units && array(select organization_id from org_stationing where valid_to is null and site_id in (select id from %1$s_s)))""".formatted(w));
            }
        }
        if (f.type() != null && !f.type().isBlank()) {
            and.add("b.type = :type");
            p.put("type", f.type());
        }
        if (f.states() != null && !f.states().isEmpty()) {
            and.add("b.src || ':' || b.state = any(string_to_array(:states, ','))");
            p.put("states", String.join(",", f.states()));
        }
        if (f.units() != null && !f.units().isEmpty()) {
            with.append("""
                    chosen(id) as (select unnest(string_to_array(:units, ',')::uuid[])
                      union select o.id from organization o join chosen on o.parent_id = chosen.id where :sub),
                    """);
            p.put("units", Db.ids(f.units()));
            p.put("sub", f.sub());
            and.add("b.unit in (select id from chosen)");
        }
        day(f.from()).ifPresent(d -> {
            and.add("b.updated_at >= :day_from");
            p.put("day_from", Db.ts(d.atStartOfDay(Times.DISPLAY_ZONE).toInstant()));
        });
        day(f.to()).ifPresent(d -> {
            and.add("b.updated_at < :day_to");
            p.put("day_to", Db.ts(d.plusDays(1).atStartOfDay(Times.DISPLAY_ZONE).toInstant()));
        });
        return String.join(" and ", and);
    }

    private static void part(List<String> and, Map<String, Object> p, String name, Long value, String sql) {
        if (value != null) {
            // a two-digit year is 20YY
            p.put("no_" + name, "unit".equals(name) ? value.toString() : "year".equals(name) && value < 100 ? 2000 + value : value);
            and.add(sql);
        }
    }

    private static java.util.Optional<LocalDate> day(String v) {
        if (v == null || v.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            LocalDate d = LocalDate.parse(v);
            return d.getYear() < 1900 || d.getYear() > 2200 ? java.util.Optional.empty() : java.util.Optional.of(d);
        } catch (DateTimeParseException e) {
            throw ApiException.validation("تاريخ غير صالح في بحث الطلبات.");
        }
    }
}
