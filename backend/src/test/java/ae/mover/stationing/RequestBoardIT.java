package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/** The number of a request and finding it among a hundred thousand (owner, 31 Dec 2026; ADR-173). */
class RequestBoardIT extends RestationingTestBase {

    private String sent(String who) {
        String id = create(who, permanent(List.of(team)));
        Res r = login(who).post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return id;
    }

    private String number(String id) {
        return jdbc.sql("select number from restationing_request where id = :id").param("id", UUID.fromString(id)).query(String.class).single();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private JsonNode board(String who, String query) {
        Res r = login(who).get("/request-board?" + query);
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private static List<String> ids(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.path("items").forEach(i -> out.add(i.path("request").path("id").asText()));
        return out;
    }

    private void unitNumber(UUID unit, String no) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("select set_config('tmrkz.hr_projection', 'on', true)").query().singleRow();
            jdbc.sql("update organization set source_external_id = :n where id = :u").param("n", no).param("u", unit).update();
        });
    }

    @Test
    @DisplayName("RB-1: the number carries the year, the unit's number in seven digits and that unit's own serial; a unit without a number gets one once")
    void numbers() {
        String no = String.valueOf(300000 + Math.abs(sfx.hashCode() % 90000));
        String first = sent("req");
        UUID asked = jdbc.sql("select requesting_unit_id from restationing_request where id = :id").param("id", UUID.fromString(first)).query(UUID.class).single();
        assertThat(number(first)).as("no number in the source: one from 9000001 on").matches("TMRKZ-20\\d\\d-9\\d{6}-001");
        cancel(first);
        String second = sent("req");
        assertThat(number(second)).isEqualTo(number(first).replaceFirst("001$", "002"));
        cancel(second);
        unitNumber(asked, no);
        String third = sent("req");
        assertThat(number(third)).as("the unit's own number, seven digits").matches("TMRKZ-20\\d\\d-0" + no + "-001");

        String year = number(third).substring(6, 10);
        // any part, in the boxes or typed in one line; zeros in front and the kind of digits do not matter
        for (String q : List.of("unitNo=" + no, "unitNo=0" + no + "&seq=1", "unitNo=" + no + "&seq=001&year=" + year, "unitNo=" + no + "&year=" + year.substring(2),
                "q=" + enc(number(third)), "q=" + enc(number(third).replace("-", "")), "q=" + no + "-1", "q=" + enc(year + " " + no + " 1"),
                "q=" + enc(no.replace('3', '٣') + "-١"))) {
            assertThat(ids(board("req", q))).as(q).containsExactly(third);
        }
        assertThat(ids(board("req", "unitNo=" + no + "&seq=2"))).isEmpty();
        assertThat(ids(board("req", "unitNo=" + no + "&year=2019"))).isEmpty();
    }

    private void cancel(String id) {
        Res r = login("req").post("/restationing-requests/" + id + "/cancellation", Map.of("reason", "لم تعد الحاجة قائمة"));
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
    }

    @Test
    @DisplayName("RB-2: each person's table holds exactly what the request itself lets them open, with what waits for them first")
    void sameRights() {
        String gone = sent("req");
        cancel(gone);
        String open = sent("req");
        create("req", permanent(List.of(team))); // a draft
        person("away", role("RBSTR", "ORGANIZATION", "VIEW", "CREATE_RESTATIONING"), org("RBOTHER", null));
        for (String who : List.of("req", "apSec", "apDept", "apTop", "away", "sysadmin")) {
            TreeSet<String> table = new TreeSet<>();
            for (String chip : List.of("all", "cancelled", "drafts")) {
                JsonNode p;
                int n = 0;
                do {
                    p = board(who, "size=100&chip=" + chip + "&page=" + n++);
                    table.addAll(ids(p));
                } while (n * 100 < p.path("total").asInt());
                assertThat(table.size()).isGreaterThanOrEqualTo(p.path("items").size());
            }
            TreeSet<String> visible = new TreeSet<>();
            login(who).get("/restationing-requests").body().forEach(r -> visible.add(r.path("id").asText()));
            assertThat(table).as(who).containsAll(visible);
            // what waits first is what each opened request says this person may decide, one by one
            TreeSet<String> turns = new TreeSet<>();
            for (String id : visible) {
                JsonNode r = login(who).get("/restationing-requests/" + id).body();
                if (r.path("can").path("decide").asBoolean() || "RETURNED_FOR_CHANGES".equals(r.path("state").asText()) && who.equals("req")) {
                    turns.add(id);
                }
            }
            assertThat(new TreeSet<>(ids(board(who, "chip=needs&size=100")))).as(who + " needs").isEqualTo(turns);
            for (String id : List.of(gone, open)) {
                assertThat(table.contains(id)).as(who + " " + id).isEqualTo(login(who).get("/restationing-requests/" + id).status() == 200);
            }
        }
        JsonNode turn = board("apSec", "chip=needs");
        assertThat(ids(turn)).contains(open);
        assertThat(turn.path("counts").path("needs").asInt()).isEqualTo(turn.path("total").asInt());
        assertThat(ids(board("req", "chip=needs"))).doesNotContain(open);
        assertThat(ids(board("req", "chip=cancelled"))).contains(gone);
        assertThat(ids(board("req", "chip=all"))).contains(open).doesNotContain(gone);
        assertThat(ids(board("req", "states=s:UNDER_REVIEW"))).contains(open);
        assertThat(ids(board("req", "states=s:REJECTED"))).doesNotContain(open);
        assertThat(ids(board("req", "units=" + team + "&sub=false&mine=true&type=RESTATIONING"))).isNotNull();
        assertThat(login("away").get("/request-board/" + open).body()).isEmpty();
        assertThat(login("req").get("/request-board/" + open).body()).hasSize(1);
        assertThat(login("req").get("/request-board/choices").body().path("states")).isNotEmpty();
        assertThat(login("req").get("/request-board?chip=x").status()).isEqualTo(400);
    }

    @Test
    @DisplayName("RB-3: a hundred thousand requests: any one is found by its number, by its unit and by its page within the time of a page")
    void hundredThousand() {
        String id = sent("req");
        unitNumber(sec, "7" + String.format("%05d", Math.abs(sfx.hashCode() % 99999)));
        String mark = "RBX" + sfx;
        try {
            jdbc.sql("""
                    insert into restationing_request(id, number, requester_id, requesting_unit_id, state, kind, start_at, reason, content, policy_version, route_no,
                                                     route_path, hierarchy_snapshot, created_at, updated_at, purpose)
                    select gen_random_uuid(), 'TMRKZ-' || (2020 + i % 6) || '-' || lpad((400000 + i / 600)::text, 7, '0') || '-' || lpad((i / 6 % 100 + 1)::text, 3, '0'),
                           q.requester_id, :unit, case when i % 10 = 0 then 'REJECTED' else 'CANCELLED_BEFORE_ACTIVATION' end, q.kind, q.start_at, :mark, q.content, q.policy_version,
                           q.route_no, q.route_path, q.hierarchy_snapshot, q.created_at - make_interval(mins => i + 10), q.updated_at - make_interval(mins => i + 10), q.purpose
                      from restationing_request q, generate_series(0, 99999) i where q.id = :id""")
                    .param("unit", sec).param("mark", mark).param("id", UUID.fromString(id)).update();
            // and two thousand of them waiting for one approver
            jdbc.sql("update restationing_request set state = 'UNDER_REVIEW' where reason = :mark and number_year = 2025 and number_seq <= 12").param("mark", mark).update();
            String columns = jdbc.sql("""
                    select string_agg(column_name, ', ') from information_schema.columns
                     where table_schema = current_schema() and table_name = 'restationing_stage' and column_name not in ('id', 'request_id') and is_generated = 'NEVER'""")
                    .query(String.class).single();
            jdbc.sql("insert into restationing_stage(id, request_id, " + columns + ") select gen_random_uuid(), r.id, " + columns.replaceAll("(\\w+)", "s.$1")
                    + " from restationing_request r, restationing_stage s where r.reason = :mark and r.state = 'UNDER_REVIEW' and s.request_id = :id")
                    .param("mark", mark).param("id", UUID.fromString(id)).update();
            // and a directory of twenty thousand units whose names all hold the letter and the digit looked for
            jdbc.sql("insert into organization(id, code, name, parent_id, status) select gen_random_uuid(), :mark || '-' || i, 'وحدة 7 ' || :mark || i, :unit, 'ACTIVE' from generate_series(1, 20000) i")
                    .param("mark", mark).param("unit", sec).update();
            jdbc.sql("analyze organization").update();
            jdbc.sql("analyze restationing_request").update();
            long began = System.nanoTime();
            JsonNode waiting = board("apSec", "chip=needs");
            System.out.println("RB-3 apSec | waiting for one approver | " + (System.nanoTime() - began) / 1_000_000 + " ms | " + waiting.path("total").asInt());
            assertThat(waiting.path("total").asInt()).isGreaterThan(1900);
            for (String path : List.of("/restationing-requests", "/request-hub/home-cards")) {
                Api api = login("apSec");
                began = System.nanoTime();
                assertThat(api.get(path).status()).isEqualTo(200);
                System.out.println("RB-3 apSec | " + path + " | " + (System.nanoTime() - began) / 1_000_000 + " ms");
            }
            Map<String, String> asks = Map.of("first page", "chip=all", "deep page", "chip=cancelled&page=3000", "by unit and serial", "unitNo=400120&seq=7",
                    "whole number", "q=TMRKZ-2023-0400120-007", "a serial alone", "q=7", "a name", "q=" + enc("قسم"), "a rare word", "q=" + enc("لايوجدهذا"), "a letter", "q=" + enc("و"));
            for (String who : List.of("req", "apTop", "sysadmin")) {
                Api api = login(who);
                api.get("/request-board?chip=all");
                asks.forEach((what, q) -> {
                    long t = System.nanoTime();
                    Res r = api.get("/request-board?" + q);
                    long ms = (System.nanoTime() - t) / 1_000_000;
                    System.out.println("RB-3 " + who + " | " + what + " | " + ms + " ms | " + r.body().path("total").asInt());
                    assertThat(r.status()).as(r.toString()).isEqualTo(200);
                    assertThat(ms).as(who + ": " + what).isLessThan(3000);
                });
                long t = System.nanoTime();
                api.get("/request-board/choices");
                System.out.println("RB-3 " + who + " | choices | " + (System.nanoTime() - t) / 1_000_000 + " ms");
            }
            assertThat(board("req", "unitNo=400120&seq=7&year=2023&chip=cancelled").path("total").asInt() + board("req", "unitNo=400120&seq=7&year=2023").path("total").asInt())
                    .as("one request has this number").isEqualTo(1);
            assertThat(board("req", "chip=cancelled").path("total").asInt()).isGreaterThanOrEqualTo(85000);
        } finally {
            jdbc.sql("delete from restationing_stage where request_id in (select id from restationing_request where reason = :mark)").param("mark", mark).update();
            jdbc.sql("delete from restationing_request where reason = :mark").param("mark", mark).update();
            tx.executeWithoutResult(s -> {
                jdbc.sql("select set_config('tmrkz.purge', 'on', true)").query().singleRow();
                // nothing refers to these units: the references are not looked for one unit at a time
                jdbc.sql("set local session_replication_role = replica").update();
                jdbc.sql("delete from organization where code like :mark").param("mark", mark + "-%").update();
            });
        }
    }
}
