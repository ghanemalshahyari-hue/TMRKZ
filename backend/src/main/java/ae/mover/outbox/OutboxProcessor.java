package ae.mover.outbox;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import ae.mover.access.AccessService;
import ae.mover.access.Permission;
import ae.mover.common.Db;
import ae.mover.common.Json;
import ae.mover.security.Actor;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Delivers outbox events as in-app notifications. Each event is handled in its own transaction together with
 * marking it DONE; notification rows are unique per (event, person, kind), so re-processing after a crash or a
 * worker restart never duplicates an effect. The correspondence connector is not connected (D-04), so no external
 * delivery is attempted or claimed.
 */
@Component
public class OutboxProcessor {

    private static final Logger log = LoggerFactory.getLogger(OutboxProcessor.class);

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final AccessService access;
    private final MeterRegistry meters;
    private final boolean enabled;
    private final ae.mover.stationing.PlaceInfo placeInfo;
    private final ae.mover.workflow.PlaceResolver places;
    private final ae.mover.access.SeparationOfDuties separation;

    public OutboxProcessor(JdbcClient jdbc, Json json, Clock clock, TransactionTemplate tx, AccessService access,
                           MeterRegistry meters, @Value("${mover.outbox.enabled:true}") boolean enabled,
                           ae.mover.stationing.PlaceInfo placeInfo, ae.mover.workflow.PlaceResolver places,
                           ae.mover.access.SeparationOfDuties separation) {
        this.placeInfo = placeInfo;
        this.places = places;
        this.separation = separation;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.tx = tx;
        this.access = access;
        this.meters = meters;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${mover.outbox.poll-ms:2000}", initialDelay = 5000)
    public void poll() {
        if (enabled) {
            processBatch(50);
        }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 15000)
    public void overdueScan() {
        if (!enabled) {
            return;
        }
        scanOverdue();
    }

    /** A permission request has no deadline: nothing is ever late, and a deadline never decides anything. */
    public void scanOverdue() {
        tx.executeWithoutResult(s -> {
            List<Map<String, Object>> rows = jdbc.sql("""
                    select t.id, t.request_id from task_assignment t join request r on r.id = t.request_id join request_type y on y.code = r.type_code
                    where t.status = 'OPEN' and t.due_at < :now and not t.overdue_notified and y.kind <> 'ACCESS'
                    for update of t skip locked limit 100""").param("now", Db.ts(clock.instant())).query().listOfRows();
            for (Map<String, Object> r : rows) {
                jdbc.sql("update task_assignment set overdue_notified = true where id = :id").param("id", r.get("id")).update();
                jdbc.sql("insert into outbox_event(aggregate_type, aggregate_id, event_type, payload) values ('TASK', :id, 'TASK_OVERDUE', cast(:p as jsonb))")
                        .param("id", r.get("id").toString())
                        .param("p", json.write(Map.of("taskId", r.get("id").toString(), "requestId", r.get("request_id").toString())))
                        .update();
            }
        });
    }

    /** Processes up to {@code limit} pending events; returns how many were handled. Safe to run concurrently. */
    public int processBatch(int limit) {
        int handled = 0;
        for (int i = 0; i < limit; i++) {
            long[] current = {-1};
            try {
                Boolean did = tx.execute(s -> {
                    List<Map<String, Object>> rows = jdbc.sql("""
                            select id, event_type, payload::text as payload from outbox_event
                            where delivery_state = 'PENDING' and available_at <= :now order by id
                            for update skip locked limit 1""").param("now", Db.ts(clock.instant())).query().listOfRows();
                    if (rows.isEmpty()) {
                        return false;
                    }
                    Map<String, Object> e = rows.get(0);
                    long id = ((Number) e.get("id")).longValue();
                    current[0] = id;
                    handle(id, (String) e.get("event_type"), json.map((String) e.get("payload")));
                    jdbc.sql("update outbox_event set delivery_state = 'DONE', processed_at = :now, attempts = attempts + 1 where id = :id")
                            .param("now", Db.ts(clock.instant())).param("id", id).update();
                    meters.counter("mover.outbox.delivered", "type", (String) e.get("event_type")).increment();
                    return true;
                });
                if (!Boolean.TRUE.equals(did)) {
                    break;
                }
                handled++;
            } catch (RuntimeException ex) {
                if (current[0] < 0) {
                    throw ex;
                }
                long failed = current[0];
                log.warn("Outbox event {} failed: {}", failed, ex.getMessage());
                meters.counter("mover.outbox.failures").increment();
                // Exponential back-off; after 10 attempts the event is parked as FAILED for an operator.
                tx.executeWithoutResult(s -> jdbc.sql("""
                        update outbox_event set attempts = attempts + 1, last_error = left(:err, 500),
                               available_at = now() + make_interval(secs => least(300, power(2, attempts + 1))),
                               delivery_state = case when attempts + 1 >= 10 then 'FAILED' else 'PENDING' end
                        where id = :id""").param("err", String.valueOf(ex.getMessage())).param("id", failed).update());
            }
        }
        return handled;
    }

    private void handle(long eventId, String type, Map<String, Object> payload) {
        Object rid = payload.get("requestId");
        if (rid == null) {
            return;
        }
        UUID requestId = UUID.fromString(rid.toString());
        Map<String, Object> r = jdbc.sql("""
                select r.number, r.created_by, t.name as type_name,
                       (select string_agg(res.name, '، ' order by res.code) from request_resource rr join resource res on res.id = rr.resource_id
                        where rr.request_id = r.id) as resources
                from request r join request_type t on t.code = r.type_code where r.id = :id""")
                .param("id", requestId).query().listOfRows().stream().findFirst().orElse(null);
        if (r == null) {
            return;
        }
        String number = (String) r.get("number");
        UUID creator = (UUID) r.get("created_by");
        Map<String, Object> asked = jdbc.sql("""
                select a.person_id, array_to_string(a.granted, ',') as granted, a.recommend_reject, a.reviewed_name, o.name as unit,
                       coalesce(nullif(coalesce(h.rank_name, d.rank), '') || ' ', '') || p.display_name as person, q.last_note
                from access_request a join request q on q.id = a.request_id join person p on p.id = a.person_id
                join organization o on o.id = a.unit_org_id left join person_directory_profile d on d.person_id = p.id
                left join hr_person h on p.source = 'HR' and h.external_id = p.source_external_id
                  and h.snapshot_id = (select s.id from hr_snapshot s where s.status = 'PUBLISHED')
                where a.request_id = :r""").param("r", requestId).query().listOfRows().stream().findFirst().orElse(null);
        if (asked != null) {
            accessEvent(eventId, type, payload, requestId, number, asked);
            return;
        }
        switch (type) {
            case "REQUEST_RETURNED" -> notify(eventId, creator, "REQUEST_RETURNED", "أعيد الطلب " + number + " للتعديل",
                    "راجع ملاحظة المراجع وعدّل الطلب ثم أعد تقديمه.", requestId);
            case "REQUEST_REJECTED" -> notify(eventId, creator, "REQUEST_REJECTED", "رُفض الطلب " + number,
                    "اطلع على سبب الرفض في سجل الطلب.", requestId);
            case "REQUEST_APPROVED" -> {
                notify(eventId, creator, "REQUEST_APPROVED", "اعتُمد الطلب " + number, "ثُبت الحجز الإداري وفق الفترة المعتمدة.", requestId);
                notifyInfoRecipients(eventId, requestId, number, (String) r.get("type_name"), (String) r.get("resources"));
                notifyFyi(eventId, requestId, number, (String) r.get("type_name"), (String) r.get("resources"));
            }
            case "TASK_OVERDUE" -> notify(eventId, creator, "TASK_OVERDUE", "تأخر مراجعة الطلب " + number,
                    "تجاوزت إحدى مراحل المراجعة مهلتها المحددة.", requestId);
            default -> {
                // REQUEST_SUBMITTED etc.: reviewers see work through their task list; nothing to deliver.
            }
        }
    }

    private static final String DESK = "#accessInbox";
    private static final String MINE = "#requestAccess";

    /**
     * A permission request tells its people at every turn, as in the movement programme (owner, 17 Dec 2026): whoever may decide
     * the open step when the request reaches it, and the applicant of each step, with what was granted or why it was refused.
     */
    private void accessEvent(long eventId, String type, Map<String, Object> payload, UUID requestId, String number, Map<String, Object> a) {
        UUID person = (UUID) a.get("person_id");
        String note = a.get("last_note") == null ? "" : ": " + a.get("last_note");
        switch (type) {
            case "REQUEST_SUBMITTED" -> waiting(eventId, requestId, number, a, "");
            case "ACCESS_RECOMMENDED" -> {
                boolean against = Boolean.TRUE.equals(a.get("recommend_reject"));
                notify(eventId, person, "ACCESS_PROGRESS", (against ? "أُوصي برفض طلب صلاحيتك " : "أُوصي بطلب صلاحيتك ") + number,
                        "راجعه " + a.get("reviewed_name") + "؛ الطلب الآن بانتظار الاعتماد النهائي.", requestId, MINE);
                waiting(eventId, requestId, number, a, (against ? " — أوصى برفضه " : " — أوصى به ") + a.get("reviewed_name"));
            }
            case "ACCESS_REVIEW_BYPASSED" -> waiting(eventId, requestId, number, a, " — " + payload.getOrDefault("why", ""));
            case "ACCESS_REROUTED" -> {
                notify(eventId, person, "ACCESS_PROGRESS", "أُعيد توجيه طلب صلاحيتك " + number,
                        "تغيرت وحدتك في الموارد البشرية؛ انتقل الطلب نفسه إلى وحدتك الحالية «" + a.get("unit") + "».", requestId, MINE);
                waiting(eventId, requestId, number, a, "");
            }
            case "REQUEST_APPROVED" -> notify(eventId, person, "REQUEST_APPROVED", "اعتُمد طلب صلاحيتك " + number,
                    "فُعِّل: " + jdbc.sql("select coalesce(string_agg(name, '، ' order by sort_order), '') from role_def where code = any(string_to_array(:c, ','))")
                            .param("c", String.valueOf(a.get("granted"))).query(String.class).single() + ".", requestId, MINE);
            case "REQUEST_REJECTED", "REQUEST_RETURNED" -> {
                boolean rejected = "REQUEST_REJECTED".equals(type);
                String by = jdbc.sql("""
                        select stage_name || ' (' || actor_name || ')' from decision where request_id = :r and decision in ('REJECT', 'RETURN')
                        order by decided_at desc limit 1""").param("r", requestId).query(String.class).optional().orElse("");
                notify(eventId, person, type, (rejected ? "رُفض طلب صلاحيتك " : "أُعيد طلب صلاحيتك للتعديل ") + number, by + note, requestId, MINE);
            }
            default -> {
                // nothing to say about the other events of a permission request
            }
        }
    }

    /** Whoever may decide the request's open steps now; never the applicant, nor whoever already decided another step of it. */
    private void waiting(long eventId, UUID requestId, String number, Map<String, Object> a, String why) {
        java.util.Set<UUID> requesters = separation.requester(requestId);
        for (Map<String, Object> t : jdbc.sql("""
                select stage_key, role_code, target_org_id, final, assigned_person_id from task_assignment
                where request_id = :r and status = 'OPEN' and target_org_id is not null""").param("r", requestId).query().listOfRows()) {
            java.util.Set<UUID> people = new java.util.LinkedHashSet<>(t.get("assigned_person_id") != null ? java.util.Set.of((UUID) t.get("assigned_person_id"))
                    : places.scope((String) t.get("role_code"), (UUID) t.get("target_org_id"), requesters).people());
            people.removeAll(requesters);
            people.removeAll(separation.earlierApprovers(requestId, (String) t.get("stage_key")));
            boolean last = Boolean.TRUE.equals(t.get("final"));
            for (UUID p : people) {
                notify(eventId, p, "ACCESS_WAITING", "طلب صلاحية " + number + " من " + a.get("person"),
                        last ? "بانتظار اعتمادك النهائي" + why + "." : "بانتظار مراجعتك — " + a.get("unit") + ".", requestId, DESK);
            }
        }
    }

    /**
     * Info ("للعلم") recipients: members of the listed organisations whose current grants include VIEW. The notice
     * carries only summary data; it grants no access to attachments or full request data.
     */
    private void notifyInfoRecipients(long eventId, UUID requestId, String number, String typeName, String resources) {
        List<Map<String, Object>> people = jdbc.sql("""
                select distinct p.id, p.username, p.display_name from request_participant rp
                join membership m on m.organization_id = rp.organization_id
                join person p on p.id = m.person_id and p.status = 'ACTIVE'
                where rp.request_id = :r and rp.relation = 'INFO'
                  and m.valid_from <= now() and (m.valid_to is null or m.valid_to > now())""")
                .param("r", requestId).query().listOfRows();
        // which unit it is, and its main unit: a unit may stand at this place while its main unit is elsewhere (ADR-042)
        String unit = people.isEmpty() ? "" : placeInfo.unitLine(jdbc.sql("select owner_org_id from request where id = :r").param("r", requestId).query(UUID.class).single());
        for (Map<String, Object> p : people) {
            Actor actor = new Actor((UUID) p.get("id"), (String) p.get("username"), (String) p.get("display_name"), null);
            var ctx = access.load(actor, clock.instant());
            if (!ctx.viewer() || ctx.viewLevel(access.requestScope(requestId)) == ae.mover.access.ViewLevel.NONE) {
                continue;
            }
            notify(eventId, actor.personId(), "INFO_COPY", "للعلم: اعتماد " + typeName + " — " + number,
                    "المرافق: " + (resources == null ? "-" : resources) + ". " + unit + ". نسخة للعلم دون مرفقات.", requestId);
        }
    }

    /** The holders told about this request (ADR-042): which unit it is and its main unit, summary only. */
    private void notifyFyi(long eventId, UUID requestId, String number, String typeName, String resources) {
        List<UUID> people = jdbc.sql("select person_id from request_fyi where request_id = :r").param("r", requestId).query(UUID.class).list();
        if (people.isEmpty()) {
            return;
        }
        String unit = placeInfo.unitLine(jdbc.sql("select owner_org_id from request where id = :r").param("r", requestId).query(UUID.class).single());
        for (UUID person : people) {
            notify(eventId, person, "INFO_COPY", "للعلم: اعتماد " + typeName + " — " + number,
                    "المرافق: " + (resources == null ? "-" : resources) + ". " + unit + ". نسخة للعلم دون مرفقات.", requestId);
        }
    }

    private void notify(long eventId, UUID person, String kind, String title, String body, UUID requestId) {
        notify(eventId, person, kind, title, body, requestId, null);
    }

    /** {@code link}: the page a click opens; null = the request's own list. */
    private void notify(long eventId, UUID person, String kind, String title, String body, UUID requestId, String link) {
        jdbc.sql("""
                insert into notification(id, person_id, outbox_event_id, kind, title, body, request_id, created_at, link)
                values (:id, :p, :e, :k, :t, :b, :r, :now, :l) on conflict (outbox_event_id, person_id, kind) do nothing""")
                .param("id", UUID.randomUUID()).param("p", person).param("e", eventId).param("k", kind).param("t", title)
                .param("b", body).param("r", requestId).param("now", Db.ts(Instant.now(clock))).param("l", link).update();
    }

    public long pending() {
        return jdbc.sql("select count(*) from outbox_event where delivery_state = 'PENDING'").query(Long.class).single();
    }
}
