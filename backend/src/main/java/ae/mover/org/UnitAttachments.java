package ae.mover.org;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Times;
import ae.mover.workflow.PlaceResolver;

/**
 * «إلحاق الوحدات» (owner, 29 Dec 2026; ADR-146), as the general attachment of «تنقل»: whoever is responsible for a unit records
 * that it is with another one. It takes effect at once and the host is told. It says where a unit is and nothing more: the
 * hierarchy, the permissions and the approval chain stay as they are. A unit may be with several hosts; a record is ended, never
 * deleted (only «حذف الوحدة» removes it with its unit).
 */
@Service
public class UnitAttachments {

    private static final Logger log = LoggerFactory.getLogger(UnitAttachments.class);
    /** The end is announced this many days before it; for an attachment no longer than that, the day before. */
    static final int WARN_DAYS = 7;
    private static final int LIST_MAX = 200;
    private static final int HOSTS_MAX = 30;
    private static final int NOTE_MAX = 300;
    private static final String OVER = "انتهت المدة المحددة";
    private static final String ENDED = "أنهاه المسؤول عن الوحدة";
    private static final String RETIRED = "أُوقفت إحدى الوحدتين";

    private final JdbcClient jdbc;
    private final PlaceResolver places;
    private final AuditService audit;
    private final Clock clock;

    public UnitAttachments(JdbcClient jdbc, PlaceResolver places, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.places = places;
        this.audit = audit;
        this.clock = clock;
    }

    /** {@code endsOn}: the last day of the attachment, or none. {@code includeDescendants} is asked every time, never assumed. */
    public record AttachInput(String hostId, Boolean includeDescendants, String endsOn, String note) {
    }

    public record EndInput(String reason) {
    }

    private record Unit(UUID id, String name) {
    }

    private record Open(UUID id, Unit unit, Unit host, boolean subs, LocalDate endsOn, String note) {
    }

    private static final String DOWN = """
            with recursive down(id) as (select id from organization where id = :id
              union select o.id from organization o join down on o.parent_id = down.id) """;
    private static final String VIEW = """
            select a.id, a.unit_id, u.name as unit_name, a.host_id, h.name as host_name, a.include_descendants, a.ends_on, a.note, a.created_at,
                   cb.display_name as created_by_name, a.ended_at, a.end_reason, eb.display_name as ended_by_name,
                   case when a.include_descendants then (with recursive d(id) as (select o.id from organization o where o.parent_id = a.unit_id and o.status = 'ACTIVE'
                     union select o.id from organization o join d on o.parent_id = d.id where o.status = 'ACTIVE') select count(*) from d) else 0 end as subs
              from unit_attachment a join organization u on u.id = a.unit_id join organization h on h.id = a.host_id
              left join person cb on cb.id = a.created_by left join person eb on eb.id = a.ended_by """;
    /** In force: not ended, and its last day has not passed (the minute's tick closes it a moment later). */
    private static final String NOW = " a.ended_at is null and (a.ends_on is null or a.ends_on >= :today) ";

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), Times.DISPLAY_ZONE);
    }

    // ---- reading -----------------------------------------------------------------------------------------------

    /**
     * What a unit's page shows: where it is attached (itself, or with a unit above it), who is attached to it or to a unit
     * below it, where the units below it are, and what ended. The names of the other side are shown even outside the
     * reader's units: that is what the attachment tells both sides, and nothing else of that unit is opened by it.
     */
    public Map<String, Object> of(AccessContext ctx, UUID org) {
        boolean reader = List.of(Permission.VIEW, Permission.VIEW_SUMMARY, Permission.MANAGE_ACCESS, Permission.CONFIGURE).stream().anyMatch(p -> ctx.canFor(p, org));
        if (!reader) {
            // a unit shown only as context (above the reader's own) answers as one that does not exist
            throw ApiException.notFound();
        }
        unit(org, false);
        boolean may = manages(ctx, org);
        Map<UUID, Boolean> known = new java.util.HashMap<>(Map.of(org, may));
        String below = DOWN + VIEW;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("canAttach", may);
        out.put("out", rows(ctx, known, """
                with recursive up(id, parent_id) as (select id, parent_id from organization where id = :id
                  union select o.id, o.parent_id from organization o join up on o.id = up.parent_id) """ + VIEW
                + " where " + NOW + " and (a.unit_id = :id or (a.include_descendants and a.unit_id in (select id from up))) order by a.created_at desc limit " + LIST_MAX, org));
        out.put("in", rows(ctx, known, below + " where " + NOW
                + " and (a.host_id = :id or (a.host_id in (select id from down) and a.unit_id not in (select id from down))) order by h.name, u.name limit " + LIST_MAX, org));
        out.put("below", rows(ctx, known, below + " where " + NOW
                + " and a.unit_id <> :id and a.unit_id in (select id from down) order by u.name, h.name limit " + LIST_MAX, org));
        out.put("ended", rows(ctx, known, VIEW + " where not (" + NOW + ") and (a.unit_id = :id or a.host_id = :id) order by coalesce(a.ended_at, a.created_at) desc limit 50", org));
        return out;
    }

    private List<Map<String, Object>> rows(AccessContext ctx, Map<UUID, Boolean> known, String sql, UUID org) {
        LocalDate today = today();
        List<Map<String, Object>> found = jdbc.sql(sql).param("id", org).param("today", today).query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            LocalDate ends = rs.getObject("ends_on", LocalDate.class);
            m.put("id", rs.getString("id"));
            m.put("unit", Map.of("id", rs.getString("unit_id"), "name", rs.getString("unit_name")));
            m.put("host", Map.of("id", rs.getString("host_id"), "name", rs.getString("host_name")));
            m.put("includeDescendants", rs.getBoolean("include_descendants"));
            m.put("subUnits", rs.getInt("subs"));
            m.put("since", Db.iso(rs, "created_at"));
            m.put("endsOn", ends == null ? null : ends.toString());
            m.put("daysLeft", ends == null ? null : ChronoUnit.DAYS.between(today, ends));
            m.put("note", rs.getString("note"));
            m.put("by", rs.getString("created_by_name"));
            m.put("endedAt", Db.iso(rs, "ended_at"));
            m.put("endReason", rs.getString("end_reason"));
            m.put("endedBy", rs.getString("ended_by_name"));
            return m;
        }).list();
        for (Map<String, Object> m : found) {
            UUID unit = UUID.fromString((String) ((Map<?, ?>) m.get("unit")).get("id"));
            boolean mine = known.computeIfAbsent(unit, u -> manages(ctx, u));
            m.put("canChange", mine && m.get("endedAt") == null);
            if (!mine) {
                // people of another unit are not named to the other side
                m.put("by", null);
                m.put("endedBy", null);
            }
        }
        return found;
    }

    /**
     * The units to choose the host from, as «تنقل»: by name among all of them, or the tree from the main units down one level at a
     * time ({@code parent}). A unit in the attached unit's own chain is shown, to open what lies below it, and marked as not a host.
     */
    public List<Map<String, Object>> hosts(AccessContext ctx, UUID unit, String q, UUID parent) {
        require(ctx, unit);
        String text = q == null ? "" : q.trim();
        if (!text.isEmpty() && text.length() < 2) {
            return List.of();
        }
        String which = !text.isEmpty() ? " and position(lower(:q) in lower(o.name)) > 0 order by position(lower(:q) in lower(o.name)), length(o.name), o.name limit " + HOSTS_MAX
                : parent != null ? " and o.parent_id = :parent order by o.name"
                : " and (o.id in (select organization_id from main_unit) or o.parent_id is null and not exists (select 1 from main_unit m join organization x on x.id = m.organization_id and x.status = 'ACTIVE')) order by o.name";
        var query = jdbc.sql(DOWN + """
                , up(id, parent_id) as (select id, parent_id from organization where id = :id
                  union select o.id, o.parent_id from organization o join up on o.id = up.parent_id)
                select o.id, o.name, (o.id in (select id from down) or o.id in (select id from up)) as own,
                       (select count(*) from organization c where c.parent_id = o.id and c.status = 'ACTIVE') as kids,
                       (with recursive a(id, name, parent_id, depth) as (select p.id, p.name, p.parent_id, 1 from organization p where p.id = o.parent_id
                         union all select p.id, p.name, p.parent_id, a.depth + 1 from organization p join a on p.id = a.parent_id where a.depth < 40)
                       select string_agg(a.name, ' ‹ ' order by a.depth desc) from a) as path
                  from organization o where o.status = 'ACTIVE'""" + which).param("id", unit);
        if (!text.isEmpty()) {
            query = query.param("q", text);
        } else if (parent != null) {
            query = query.param("parent", parent);
        }
        return query.query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("id"));
            m.put("name", rs.getString("name"));
            m.put("path", rs.getString("path"));
            m.put("childCount", rs.getInt("kids"));
            m.put("own", rs.getBoolean("own"));
            return m;
        }).list();
    }

    /** «مدير صلاحيات الوحدة» over the unit, and nothing more (owner, 29 Dec 2026): no separate right is asked for. */
    private static boolean manages(AccessContext ctx, UUID unit) {
        return ctx.canFor(Permission.MANAGE_ACCESS, unit);
    }

    private static void require(AccessContext ctx, UUID unit) {
        ctx.require(Permission.MANAGE_ACCESS);
        if (!manages(ctx, unit)) {
            throw ApiException.forbidden("الإلحاق لمدير صلاحيات الوحدة المُلحقة أو وحدة أعلى منها.");
        }
    }

    // ---- changing ----------------------------------------------------------------------------------------------

    @Transactional
    public Map<String, Object> attach(AccessContext ctx, UUID unitId, AttachInput in) {
        require(ctx, unitId);
        if (in == null || in.hostId() == null || in.hostId().isBlank()) {
            throw ApiException.validation("اختر الجهة التي تُلحق بها الوحدة.");
        }
        boolean subs = subs(in);
        LocalDate ends = ends(in);
        String note = note(in);
        Unit unit = unit(unitId, true);
        Unit host = unit(uuid(in.hostId()), true);
        if (related(unit.id(), host.id())) {
            throw ApiException.validation("الوحدتان في سلسلة واحدة: إحداهما تتبع الأخرى في الهيكل، فلا حاجة إلى الإلحاق.");
        }
        close(" and unit_id = :u and host_id = :h", unit.id(), host.id());
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    insert into unit_attachment(id, unit_id, host_id, include_descendants, ends_on, note, created_by, created_at)
                    values (:id, :u, :h, :s, :e, :n, :by, :now)""")
                    .param("id", id).param("u", unit.id()).param("h", host.id()).param("s", subs).param("e", ends).param("n", note)
                    .param("by", ctx.personId()).param("now", Db.ts(clock.instant())).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.validation("«" + unit.name() + "» ملحقة بـ«" + host.name() + "» الآن؛ عدّل الإلحاق القائم أو أنهِه.");
        }
        record(ctx, "UNIT_ATTACHED", new Open(id, unit, host, subs, ends, note), Map.of(), note);
        String how = "«" + unit.name() + "»" + (subs ? " مع وحداتها الفرعية" : "");
        String until = ends == null ? "." : " حتى " + ends + ".";
        boolean told = tell(host.id(), ctx.personId(), "أُلحقت بكم وحدة", "أُلحقت " + how + " بـ«" + host.name() + "»" + until, host.id());
        tell(unit.id(), ctx.personId(), "أُلحقت وحدتكم بجهة أخرى", "أُلحقت " + how + " بـ«" + host.name() + "»" + until + " تبعيتها وصلاحياتها كما هي.", unit.id());
        return Map.of("id", id.toString(), "hostTold", told);
    }

    /** The last day, the sub-units and the note; another host is another attachment. */
    @Transactional
    public void change(AccessContext ctx, UUID id, AttachInput in) {
        Open now = open(ctx, id);
        if (in == null) {
            throw ApiException.validation("لا تعديل في الطلب.");
        }
        boolean subs = subs(in);
        LocalDate ends = ends(in);
        String note = note(in);
        boolean same = subs == now.subs() && java.util.Objects.equals(ends, now.endsOn());
        if (same && java.util.Objects.equals(note, now.note())) {
            return;
        }
        jdbc.sql("""
                update unit_attachment set include_descendants = :s, ends_on = :e, note = :n,
                       warned_at = case when ends_on is distinct from cast(:e as date) then null else warned_at end where id = :id""")
                .param("s", subs).param("e", ends).param("n", note).param("id", id).update();
        record(ctx, "UNIT_ATTACHMENT_CHANGED", new Open(id, now.unit(), now.host(), subs, ends, note),
                Map.of("oldIncludeDescendants", now.subs(), "oldEndsOn", String.valueOf(now.endsOn())), note);
        if (!same) {
            tell(now.host().id(), ctx.personId(), "عُدّل إلحاق وحدة بكم", "إلحاق «" + now.unit().name() + "» بـ«" + now.host().name() + "»: "
                    + (subs ? "مع وحداتها الفرعية" : "الوحدة وحدها") + (ends == null ? "، بلا تاريخ انتهاء." : "، حتى " + ends + "."), now.host().id());
        }
    }

    @Transactional
    public void end(AccessContext ctx, UUID id, EndInput in) {
        Open now = open(ctx, id);
        String why = in == null || in.reason() == null ? "" : in.reason().trim();
        if (why.length() > NOTE_MAX) {
            throw ApiException.validation("السبب أطول من " + NOTE_MAX + " حرف.");
        }
        if (why.isEmpty()) {
            why = ENDED;
        }
        jdbc.sql("update unit_attachment set ended_at = :now, ended_by = :by, end_reason = :r where id = :id")
                .param("now", Db.ts(clock.instant())).param("by", ctx.personId()).param("r", why).param("id", id).update();
        record(ctx, "UNIT_ATTACHMENT_ENDED", now, Map.of(), why);
        tellBoth(now, ctx.personId(), "انتهى إلحاق وحدة", "انتهى إلحاق «" + now.unit().name() + "» بـ«" + now.host().name() + "»" + (ENDED.equals(why) ? "." : ". السبب: " + why));
    }

    // ---- time --------------------------------------------------------------------------------------------------

    /** Each minute: what passed its last day (or whose unit was stopped) ends, and the end that is near is announced once. */
    @Scheduled(fixedDelayString = "${tmrkz.attachment.poll-ms:60000}", initialDelay = 30000)
    @Transactional
    public void tick() {
        int ended = close("", null, null);
        LocalDate today = today();
        List<Open> near = opens("""
                 where a.ended_at is null and a.warned_at is null and a.ends_on >= :today
                   and cast(a.created_at at time zone 'Asia/Dubai' as date) < cast(:today as date)
                   and a.ends_on - cast(:today as date) <= case when a.ends_on - cast(a.created_at at time zone 'Asia/Dubai' as date) <= :days then 1 else :days end
                 for update of a skip locked""", Map.of("today", today, "days", WARN_DAYS));
        for (Open a : near) {
            jdbc.sql("update unit_attachment set warned_at = :now where id = :id").param("now", Db.ts(clock.instant())).param("id", a.id()).update();
            tellBoth(a, null, "إلحاق يقترب من نهايته", "ينتهي إلحاق «" + a.unit().name() + "» بـ«" + a.host().name() + "» بنهاية يوم " + a.endsOn()
                    + ". لتمديده يعدّل المسؤول عن الوحدة تاريخ الانتهاء.");
        }
        if (ended + near.size() > 0) {
            log.info("Unit attachments: {} ended, {} announced as ending", ended, near.size());
        }
    }

    private int close(String only, UUID unit, UUID host) {
        Map<String, Object> p = new LinkedHashMap<>(Map.of("today", today()));
        if (unit != null) {
            p.put("u", unit);
            p.put("h", host);
        }
        List<Open> over = opens(" where a.ended_at is null and (a.ends_on < :today or u.status <> 'ACTIVE' or h.status <> 'ACTIVE')"
                + only.replace("unit_id", "a.unit_id").replace("host_id", "a.host_id") + " for update of a skip locked", p);
        for (Open a : over) {
            String why = a.endsOn() != null && a.endsOn().isBefore(today()) ? OVER : RETIRED;
            jdbc.sql("update unit_attachment set ended_at = :now, end_reason = :r where id = :id")
                    .param("now", Db.ts(clock.instant())).param("r", why).param("id", a.id()).update();
            audit.system("UNIT_ATTACHMENT_ENDED", "ORGANIZATION", a.unit().id().toString(), a.unit().name(), facts(a, Map.of("reason", why)));
            tellBoth(a, null, "انتهى إلحاق وحدة", "انتهى إلحاق «" + a.unit().name() + "» بـ«" + a.host().name() + "»: " + why + ".");
        }
        return over.size();
    }

    // ---- parts -------------------------------------------------------------------------------------------------

    private List<Open> opens(String where, Map<String, Object> params) {
        return jdbc.sql("""
                select a.id, a.unit_id, u.name as unit_name, a.host_id, h.name as host_name, a.include_descendants, a.ends_on, a.note
                  from unit_attachment a join organization u on u.id = a.unit_id join organization h on h.id = a.host_id
                """ + where)
                .params(params).query((rs, n) -> new Open(Db.uuid(rs, "id"), new Unit(Db.uuid(rs, "unit_id"), rs.getString("unit_name")),
                        new Unit(Db.uuid(rs, "host_id"), rs.getString("host_name")), rs.getBoolean("include_descendants"),
                        rs.getObject("ends_on", LocalDate.class), rs.getString("note"))).list();
    }

    /** An attachment in force, for whoever is responsible for the attached unit; the host reads it and does not change it. */
    private Open open(AccessContext ctx, UUID id) {
        Open a = opens(" where a.id = :id and a.ended_at is null for update of a", Map.of("id", id)).stream().findFirst()
                .orElseThrow(() -> ApiException.validation("هذا الإلحاق غير موجود أو انتهى."));
        require(ctx, a.unit().id());
        return a;
    }

    private Unit unit(UUID id, boolean active) {
        Map<String, Object> o = jdbc.sql("select name, status from organization where id = :id").param("id", id).query().listOfRows().stream()
                .findFirst().orElseThrow(ApiException::notFound);
        if (active && !"ACTIVE".equals(o.get("status"))) {
            throw ApiException.validation("«" + o.get("name") + "» متوقفة؛ لا تُلحق ولا يُلحق بها.");
        }
        return new Unit(id, (String) o.get("name"));
    }

    private boolean related(UUID a, UUID b) {
        return a.equals(b) || jdbc.sql("""
                with recursive up(start, id, parent_id) as (select id, id, parent_id from organization where id in (:a, :b)
                  union select up.start, o.id, o.parent_id from organization o join up on o.id = up.parent_id)
                select count(*) from up where (start = :a and id = :b) or (start = :b and id = :a)""").param("a", a).param("b", b).query(Long.class).single() > 0;
    }

    private static boolean subs(AttachInput in) {
        if (in.includeDescendants() == null) {
            throw ApiException.validation("حدّد: الوحدة وحدها، أم مع وحداتها الفرعية.");
        }
        return in.includeDescendants();
    }

    private LocalDate ends(AttachInput in) {
        if (in.endsOn() == null || in.endsOn().isBlank()) {
            return null;
        }
        LocalDate d = Times.parseDate(in.endsOn(), "تاريخ الانتهاء");
        if (d.isBefore(today())) {
            throw ApiException.validation("تاريخ الانتهاء مضى؛ اختر اليوم أو ما بعده.");
        }
        return d;
    }

    private static String note(AttachInput in) {
        String n = in.note() == null ? "" : in.note().trim();
        if (n.length() > NOTE_MAX) {
            throw ApiException.validation("الملاحظة أطول من " + NOTE_MAX + " حرف.");
        }
        return n.isEmpty() ? null : n;
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("الجهة المختارة غير صحيحة.");
        }
    }

    private static Map<String, Object> facts(Open a, Map<String, Object> more) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("attachmentId", a.id().toString());
        f.put("organizationId", a.unit().id().toString());
        f.put("hostId", a.host().id().toString());
        f.put("hostName", a.host().name());
        f.put("includeDescendants", a.subs());
        f.put("endsOn", String.valueOf(a.endsOn()));
        f.putAll(more);
        return f;
    }

    private void record(AccessContext ctx, String action, Open a, Map<String, Object> more, String reason) {
        audit.recordAs(ctx.actor(), action, "ORGANIZATION", a.unit().id().toString(), a.unit().name(), facts(a, more), reason);
    }

    private void tellBoth(Open a, UUID except, String title, String body) {
        tell(a.host().id(), except, title, body, a.host().id());
        tell(a.unit().id(), except, title, body, a.unit().id());
    }

    /** The unit operations approvers and the access managers nearest the unit; whoever did it is not told of it. False: nobody holds either there. */
    private boolean tell(UUID unit, UUID except, String title, String body, UUID open) {
        Set<UUID> people = new LinkedHashSet<>(places.scope(PlaceResolver.UNIT_OPERATIONS_ROLE, unit).people());
        people.addAll(places.scope("UNIT_ACCESS_MANAGER", unit).people());
        boolean somebody = !people.isEmpty();
        people.remove(except);
        for (UUID person : people) {
            jdbc.sql("""
                    insert into notification(id, person_id, kind, title, body, created_at, link)
                    values (:id, :p, 'UNIT_ATTACHMENT', :t, :b, :now, :l)""")
                    .param("id", UUID.randomUUID()).param("p", person).param("t", title).param("b", body)
                    .param("now", Db.ts(clock.instant())).param("l", "#org/" + open).update();
        }
        return somebody;
    }
}
