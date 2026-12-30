package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * «قراءة الملفات» (owner, 29 Dec 2026; ADR-147) on real PostgreSQL + PostGIS, against a stand-in model server: what is sent to
 * it, what is believed of its answer, the conversation, who may do it, and the save. Invented places only.
 */
class FileReadingIT extends RestationingTestBase {

    HttpServer server;
    final ConcurrentLinkedQueue<String> asked = new ConcurrentLinkedQueue<>();
    /** The content of the model's message, from the request's own JSON. */
    volatile Function<JsonNode, String> answer = r -> "{\"places\":[]}";
    volatile int code = 200;
    /** Decides the code of each answer when set. */
    volatile java.util.function.IntSupplier busy;
    UUID alpha, beta;
    double la, ln;

    @BeforeEach
    void model() throws Exception {
        code = 200;
        busy = null;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ObjectMapper m = new ObjectMapper();
        server.createContext("/v1/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            asked.add(body);
            java.util.function.IntSupplier each = busy;
            int now = each == null ? code : each.getAsInt();
            byte[] b = m.writeValueAsBytes(Map.of("choices", List.of(Map.of("message", Map.of("content", now == 200 ? answer.apply(m.readTree(body)) : "")))));
            ex.sendResponseHeaders(now, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        // answers side by side, as a real one does
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        settings("{\"enabled\":true,\"baseUrl\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/v1\",\"model\":\"m\",\"readFiles\":true}");
        alpha = org("ALFA", null);
        beta = org("BETA", null);
        // every other test's unit of this code has the same name; these two are the only ones of theirs
        for (UUID u : List.of(alpha, beta)) {
            jdbc.sql("update organization set name = code || ' ' || :s where id = :u").param("s", sfx).param("u", u).update();
        }
        // inside the country, in this test's own cell
        la = Math.round((lat0 + 3) * 1e4) / 1e4;
        ln = Math.round(lng0 * 1e4) / 1e4;
        person("setup", role("FRADM", "ALL", "VIEW", "MANAGE_FACILITIES", "MANAGE_SITE_LINKS", "CORRECT_STATIONING"), top);
        person("setup2", role("FRADM2", "ALL", "VIEW", "MANAGE_FACILITIES", "MANAGE_SITE_LINKS", "CORRECT_STATIONING"), top);
        person("looker", role("FRVIEW", "ORGANIZATION", "VIEW"), top);
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, sort_order)
                values ('UNIT_OPERATIONS_APPROVER', 'معتمد عمليات الوحدة', '{VIEW,REVIEW}', 'ORGANIZATION', false, 9) on conflict (code) do nothing""").update();
        person("unitops", "UNIT_OPERATIONS_APPROVER", alpha);
    }

    @AfterEach
    void stop() {
        server.stop(0);
        jdbc.sql("delete from integration_setting where kind = 'ASSISTANT'").update();
    }

    private void settings(String json) {
        jdbc.sql("insert into integration_setting(kind, settings) values ('ASSISTANT', cast(:s as jsonb)) on conflict (kind) do update set settings = excluded.settings").param("s", json).update();
    }

    private String at(double dla, double dln) {
        return String.format(Locale.ROOT, "%.4f | %.4f", la + dla, ln + dln);
    }

    private String nm(String s) {
        return s + " " + sfx;
    }

    private String unitName(UUID id) {
        return jdbc.sql("select name from organization where id = :id").param("id", id).query(String.class).single();
    }

    private static String user(JsonNode req) {
        JsonNode c = req.path("messages").path(req.path("messages").size() - 1).path("content");
        return c.isTextual() ? c.asText() : c.path(0).path("text").asText();
    }

    private JsonNode upload(String who, String name, String text) {
        Res r = login(who).uploadTo("/file-readings/files", name, text.getBytes(StandardCharsets.UTF_8), Map.of());
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private JsonNode read(String who, String id) throws Exception {
        Res r = login(who).post("/file-readings/" + id + "/read", null);
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        for (int i = 0; i < 150; i++) {
            JsonNode v = login(who).get("/file-readings/" + id).body();
            if (!"READING".equals(v.path("state").asText())) {
                return v;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("still reading");
    }

    private static JsonNode row(JsonNode v, String name) {
        for (JsonNode r : v.path("rows")) {
            if (r.path("name").asText().equals(name)) {
                return r;
            }
        }
        throw new AssertionError(name + " not in " + v.path("rows"));
    }

    private JsonNode ok(Res r) {
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private long count(String sql, Object p) {
        return jdbc.sql(sql).param("p", p).query(Long.class).single();
    }

    @Test
    @DisplayName("FR-1: a table becomes rows: the model names marks, the numbers are the file's, units are matched, the unclaimed point is not lost")
    void reads() throws Exception {
        answer = r -> "```json\n{\"places\":[{\"name\":\"" + nm("معسكر النورس") + "\",\"type\":\"MAIN\",\"kind\":\"معسكر\",\"units\":[\"" + unitName(alpha) + "\"],\"points\":[\"C1\"]},"
                + "{\"name\":\"" + nm("بوابة النورس") + "\",\"type\":\"SUB\",\"parent\":\"" + nm("معسكر النورس") + "\",\"units\":[\"وحدة لا وجود لها البتة\"],\"points\":[\"⟦C2⟧\",\"C99\"]},"
                + "{\"name\":\"اسم اخترعه النموذج\",\"points\":[]}],\"questions\":[\"هل البوابة داخل المعسكر؟\"]}\n```";
        String text = "الاسم | خط العرض | خط الطول\n" + nm("معسكر النورس") + " | " + at(0, 0) + "\n" + nm("بوابة النورس") + " | " + at(0.004, 0) + "\n" + nm("مستودع") + " | " + at(0.05, 0.05) + "\n";
        String id = upload("setup", "مواقع.csv", text.replace(" | ", ",")).path("id").asText();
        JsonNode v = read("setup", id);
        assertThat(v.path("state").asText()).isEqualTo("READY");
        assertThat(asked).hasSize(1);
        assertThat(user(new ObjectMapper().readTree(asked.peek()))).contains("⟦C1⟧", "⟦C3⟧");
        JsonNode camp = row(v, nm("معسكر النورس")), gate = row(v, nm("بوابة النورس")), store = row(v, nm("مستودع"));
        assertThat(camp.path("points").path(0).path("lat").asDouble()).isEqualTo(la);
        assertThat(camp.path("units").path(0).path("id").asText()).isEqualTo(alpha.toString());
        assertThat(camp.path("problems")).isEmpty();
        assertThat(gate.path("parentRef").asText()).isEqualTo(camp.path("ref").asText());
        assertThat(gate.path("points")).as("a mark that does not exist is not a place").hasSize(1);
        assertThat(gate.path("problems").toString()).contains("لم تُعرف بهذا الاسم");
        assertThat(store.path("doubts").toString()).contains("سطر الإحداثي");
        assertThat(row(v, "").path("doubts").toString()).as("a name that is not in the file is not put in").contains("اسم اخترعه النموذج", "ولم يرد في الملف");
        assertThat(v.path("messages").path(0).path("body").asText()).contains("هل البوابة داخل المعسكر؟");
        assertThat(count("select count(*) from site where name = :p", nm("معسكر النورس"))).as("reading registers nothing").isZero();
        // the same file again is said, not refused
        assertThat(upload("setup", "مواقع.csv", text.replace(" | ", ",")).path("files").path(0).path("notes").toString()).contains("من قبل");
    }

    @Test
    @DisplayName("FR-2: the conversation changes what the person says; a number the model writes itself is ignored; «تراجع» puts it back")
    void talk() throws Exception {
        answer = r -> "{\"places\":[{\"name\":\"أ\",\"points\":[\"C1\"]},{\"name\":\"ب\",\"points\":[\"C2\"]},{\"name\":\"ج\",\"points\":[\"C3\"]}]}";
        String id = upload("setup", "a.txt", "أ " + at(0, 0) + "\nب " + at(0.03, 0) + "\nج " + at(0.06, 0)).path("id").asText();
        JsonNode v = read("setup", id);
        assertThat(v.path("rows")).hasSize(3);
        answer = r -> "{\"reply\":\"جعلت أ رئيسياً والباقي توابع\",\"changes\":[{\"rows\":[\"*\"],\"set\":{\"type\":\"SUB\",\"parent\":\"R1\"}},{\"rows\":[\"R1\"],\"set\":{\"type\":\"MAIN\"}}]}";
        v = ok(login("setup").post("/file-readings/" + id + "/messages", Map.of("text", "الأول هو الموقع الرئيسي والباقي توابع له")));
        assertThat(row(v, "أ").path("type").asText()).isEqualTo("MAIN");
        assertThat(row(v, "ب").path("parentRef").asText()).isEqualTo("R1");
        assertThat(row(v, "ج").path("parentRef").asText()).isEqualTo("R1");
        JsonNode said = v.path("messages").path(2);
        assertThat(said.path("changes")).hasSize(2);
        assertThat(said.path("canUndo").asBoolean()).isTrue();
        // the model may point at what the person typed, never write a position itself
        answer = r -> "{\"reply\":\"غيرت\",\"changes\":[{\"rows\":[\"R2\"],\"set\":{\"points\":[\"25.1111, 55.2222\"]}},{\"rows\":[\"R3\"],\"set\":{\"points\":[\"C1\"]}}]}";
        v = ok(login("setup").post("/file-readings/" + id + "/messages", Map.of("text", "موقع ج الصحيح هو " + at(0.07, 0).replace(" |", ","))));
        assertThat(row(v, "ب").path("points").path(0).path("lat").asDouble()).isEqualTo(Math.round((la + 0.03) * 1e4) / 1e4);
        assertThat(row(v, "ج").path("points").path(0).path("lat").asDouble()).isEqualTo(Math.round((la + 0.07) * 1e4) / 1e4);
        assertThat(row(v, "ج").path("points").path(0).path("by").asText()).isEqualTo("PERSON");
        long last = v.path("messages").path(4).path("id").asLong();
        v = ok(login("setup").post("/file-readings/" + id + "/messages/" + last + "/undo", null));
        assertThat(row(v, "ج").path("points").path(0).path("lat").asDouble()).isEqualTo(Math.round((la + 0.06) * 1e4) / 1e4);
        // the server refusing changes nothing, and says so
        code = 500;
        Res r = login("setup").post("/file-readings/" + id + "/messages", Map.of("text", "احذف ب"));
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.toString()).contains("لم يتغير شيء");
    }

    @Test
    @DisplayName("FR-3: save registers the camp, then the site under it, with the unit stationed; the refused row says why and the rest stay saved")
    void saves() throws Exception {
        String camp = nm("معسكر الحفظ"), gate = nm("بوابة الحفظ"), alone = nm("موقع بلا مكان");
        answer = r -> "{\"places\":[{\"name\":\"" + gate + "\",\"type\":\"SUB\",\"parent\":\"" + camp + "\",\"points\":[\"C1\"]},{\"name\":\"" + camp + "\",\"units\":[\"" + unitName(alpha)
                + "\"],\"points\":[\"C2\",\"C3\",\"C4\",\"C5\"]},{\"name\":\"" + alone + "\",\"points\":[]}]}";
        String id = upload("setup", "a.txt", gate + " " + at(0.001, 0.001) + "\n" + camp + ": " + at(0, 0) + " ; " + at(0.002, 0) + " ; " + at(0.002, 0.002) + " ; " + at(0, 0.002) + "\n" + alone).path("id").asText();
        JsonNode v = read("setup", id);
        assertThat(row(v, camp).path("shape").asText()).isEqualTo("POLYGON");
        assertThat(row(v, camp).path("outline").path("type").asText()).isEqualTo("Polygon");
        List<String> all = new ArrayList<>();
        v.path("rows").forEach(r -> all.add(r.path("ref").asText()));
        assertThat(login("setup").post("/file-readings/" + id + "/save", Map.of("rows", all)).status()).as("a reason is asked").isEqualTo(400);
        JsonNode s = ok(login("setup").post("/file-readings/" + id + "/save", Map.of("rows", all, "reason", "تسجيل من ملف الاختبار")));
        assertThat(s.path("saved").asInt()).as(s.path("refused").toString()).isEqualTo(2);
        assertThat(s.path("refused").path(row(s, alone).path("ref").asText()).asText()).contains("لا إحداثي");
        UUID site = UUID.fromString(row(s, camp).path("siteId").asText()), under = UUID.fromString(row(s, gate).path("siteId").asText());
        assertThat(jdbc.sql("select parent_id from site where id = :p").param("p", under).query(UUID.class).single()).isEqualTo(site);
        assertThat(jdbc.sql("select site_id from org_stationing where organization_id = :p").param("p", alpha).query(UUID.class).single()).isEqualTo(site);
        assertThat(count("select count(*) from site_geometry_version where site_id = :p", site)).isEqualTo(1);
        assertThat(count("select count(*) from audit_event where action = 'FILE_READING_SAVED' and entity_id = :p", site.toString())).isEqualTo(1);
        // the file is the site's reference: for the setup administrator and its author, nobody else
        JsonNode src = ok(login("setup2").get("/sites/" + site + "/source-files"));
        assertThat(src).hasSize(1);
        assertThat(login("setup2").get("/file-readings/originals/" + src.path(0).path("id").asText()).status()).isEqualTo(200);
        assertThat(login("looker").get("/file-readings/originals/" + src.path(0).path("id").asText()).status()).isIn(403, 404);
        // saved rows do not change, and are not saved twice
        assertThat(login("setup").put("/file-readings/" + id + "/rows/" + row(s, camp).path("ref").asText(), Map.of("name", "غيره")).status()).isEqualTo(400);
        assertThat(login("setup").post("/file-readings/" + id + "/save", Map.of("rows", List.of(row(s, camp).path("ref").asText()), "reason", "مرة أخرى")).status()).isEqualTo(400);
        assertThat(login("setup").delete("/file-readings/" + id).status()).as("a reading something came from stays").isEqualTo(400);
        assertThat(count("select count(*) from site where name = :p", camp)).isEqualTo(1);
    }

    @Test
    @DisplayName("FR-4: only who may set up sites, only their own reading, and only their own unit's site")
    void rights() throws Exception {
        assertThat(login("looker").uploadTo("/file-readings/files", "a.txt", "x".getBytes(StandardCharsets.UTF_8), Map.of()).status()).isEqualTo(403);
        assertThat(login("looker").get("/file-readings/status").status()).isEqualTo(403);
        String mine = nm("موقع وحدتي"), theirs = nm("موقع غيري"), none = nm("بلا وحدة");
        answer = r -> "{\"places\":[{\"name\":\"" + mine + "\",\"units\":[\"" + unitName(alpha) + "\"],\"points\":[\"C1\"]},{\"name\":\"" + theirs + "\",\"units\":[\"" + unitName(beta)
                + "\"],\"points\":[\"C2\"]},{\"name\":\"" + none + "\",\"points\":[\"C3\"]}]}";
        String id = upload("unitops", "a.txt", mine + " " + at(0, 0.03) + "\n" + theirs + " " + at(0.03, 0.03) + "\n" + none + " " + at(0.06, 0.03)).path("id").asText();
        assertThat(login("setup").get("/file-readings/" + id).status()).as("another person's reading is not shown").isEqualTo(404);
        JsonNode v = read("unitops", id);
        assertThat(row(v, none).path("problems").toString()).contains("اختر الوحدة");
        JsonNode s = ok(login("unitops").post("/file-readings/" + id + "/save", Map.of("rows", List.of("R1", "R2", "R3"), "reason", "تسجيل موقع الوحدة")));
        assertThat(s.path("saved").asInt()).as(s.path("refused").toString()).isEqualTo(1);
        assertThat(s.path("refused").path("R2").asText()).contains("خارج");
        assertThat(count("select count(*) from site where name = :p", theirs)).isZero();
    }

    @Test
    @DisplayName("FR-5: without the model the coordinates are still found; switched off, nothing is sent; an exchanged pair waits for the person")
    void withoutModel() throws Exception {
        code = 401;
        String id = upload("setup", "a.txt", nm("موقع الشمال") + ": " + at(0, 0.06)).path("id").asText();
        JsonNode v = read("setup", id);
        assertThat(v.path("problem").asText()).contains("المفتاح");
        assertThat(row(v, nm("موقع الشمال")).path("points")).hasSize(1);
        // two units of one name are offered, never chosen between
        code = 200;
        jdbc.sql("update organization set name = :n where id = any(string_to_array(:u, ',')::uuid[])").param("n", nm("سرية مكررة")).param("u", alpha + "," + beta).update();
        answer = r -> "{\"places\":[{\"name\":\"" + nm("للسرية") + "\",\"units\":[\"" + nm("سرية مكررة") + "\"],\"points\":[\"C1\"]}]}";
        id = upload("setup", "c.txt", nm("للسرية") + " " + nm("سرية مكررة") + " " + at(0.09, 0.06)).path("id").asText();
        JsonNode twice = row(read("setup", id), nm("للسرية"));
        assertThat(twice.path("units").path(0).path("options")).hasSize(2);
        assertThat(twice.path("problems").toString()).contains("أكثر من وحدة");
        settings("{\"enabled\":true,\"baseUrl\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/v1\",\"model\":\"m\",\"readFiles\":false}");
        asked.clear();
        id = upload("setup", "b.txt", nm("معكوس") + String.format(Locale.ROOT, ": %.4f, %.4f", ln, la)).path("id").asText();
        v = read("setup", id);
        assertThat(asked).as("switched off means nothing leaves").isEmpty();
        JsonNode x = row(v, nm("معكوس"));
        assertThat(x.path("points").path(0).path("problem").asText()).isEqualTo("SWAPPED");
        assertThat(ok(login("setup").post("/file-readings/" + id + "/save", Map.of("rows", List.of("R1"), "reason", "تجربة الحفظ"))).path("saved").asInt()).isZero();
        Map<String, Object> fix = new LinkedHashMap<>();
        fix.put("points", List.of(String.format(Locale.ROOT, "%.4f, %.4f", la, ln)));
        assertThat(row(ok(login("setup").put("/file-readings/" + id + "/rows/R1", fix)), nm("معكوس")).path("problems")).isEmpty();
        assertThat(login("setup").delete("/file-readings/" + id).status()).isEqualTo(200);
        assertThat(login("setup").get("/file-readings/" + id).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("FR-6: a picture is read on this server, never sent, with the assistant on or off; its rows wait for the person's eye")
    void pictures() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(new java.io.File("/usr/bin/tesseract").exists(), "tesseract is not in this image");
        byte[] docx;
        java.io.ByteArrayOutputStream z = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream o = new java.util.zip.ZipOutputStream(z)) {
            for (Map.Entry<String, byte[]> e : Map.of("word/document.xml", "<w:d xmlns:w=\"w\" xmlns:a=\"a\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><a:blip r:embed=\"r1\"/></w:d>".getBytes(StandardCharsets.UTF_8),
                    "word/_rels/document.xml.rels", "<Relationships><Relationship Id=\"r1\" Target=\"media/a.png\"/></Relationships>".getBytes(StandardCharsets.UTF_8),
                    "word/media/a.png", getClass().getResourceAsStream("/pictures/east.png").readAllBytes()).entrySet()) {
                o.putNextEntry(new java.util.zip.ZipEntry(e.getKey()));
                o.write(e.getValue());
            }
        }
        docx = z.toByteArray();
        answer = r -> "{\"places\":[]}";
        String id = ok(login("setup").uploadTo("/file-readings/files", "a.docx", docx, Map.of())).path("id").asText();
        JsonNode v = read("setup", id);
        assertThat(asked).hasSize(1).allMatch(q -> !q.contains("image_url") && !q.contains("base64") && q.contains("مخيم الريم") && q.contains("⟦C"));
        JsonNode r = row(v, "مخيم الريم");
        assertThat(r.path("points").path(0).path("lat").asDouble()).isEqualTo(23.175);
        assertThat(r.path("points").path(0).path("lng").asDouble()).isEqualTo(54.27);
        assertThat(r.path("problems").toString()).contains("قُرئ من صورة");
        v = ok(login("setup").put("/file-readings/" + id + "/rows/" + r.path("ref").asText(), Map.of("checked", true)));
        assertThat(row(v, "مخيم الريم").path("problems").toString()).doesNotContain("قُرئ من صورة");
        assertThat(login("setup").get("/file-readings/" + id + "/files/" + v.path("files").path(0).path("id").asText() + "/pages/0/pictures/0").status()).isEqualTo(200);
    }

    @org.springframework.beans.factory.annotation.Autowired
    ae.mover.files.FileReadings readings;
    @org.springframework.beans.factory.annotation.Autowired
    ae.mover.files.ModelClient client;

    private JsonNode add(String who, String reading, String name, String text) {
        return ok(login(who).uploadTo("/file-readings/files", name, text.getBytes(StandardCharsets.UTF_8), Map.of("reading", reading)));
    }

    private static JsonNode file(JsonNode v, String name) {
        for (JsonNode f : v.path("files")) {
            if (f.path("name").asText().equals(name)) {
                return f;
            }
        }
        throw new AssertionError(name + " not in " + v.path("files"));
    }

    /** One place for each file: its first line's first words. */
    private String place(JsonNode r) {
        String t = user(r);
        String line = t.substring(t.lastIndexOf("\n\n") + 2).strip();
        return "{\"places\":[{\"name\":\"" + line.substring(0, line.indexOf(':')) + "\",\"points\":[\"" + line.replaceAll("(?s).*?⟦(C\\d+)⟧.*", "$1") + "\"]}]}";
    }

    @Test
    @DisplayName("FR-7: many files, each with its own result: the one that fails says why and is read again alone; the others are open to work on meanwhile")
    void many() throws Exception {
        java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
        answer = r -> {
            if (user(r).contains("bad.txt")) {
                return "لا أعرف";
            }
            if (user(r).contains("slow.txt")) {
                try {
                    hold.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return place(r);
        };
        String id = upload("setup", "one.txt", nm("موقع أول") + ": " + at(0, 0.1)).path("id").asText();
        add("setup", id, "bad.txt", nm("موقع معطوب") + ": " + at(0.03, 0.1));
        add("setup", id, "same.txt", nm("موقع أول") + ": " + at(0, 0.1));
        add("setup", id, "slow.txt", nm("موقع بطيء") + ": " + at(0.06, 0.1));
        ok(login("setup").post("/file-readings/" + id + "/read", null));
        JsonNode p = null;
        for (int i = 0; i < 100; i++) {
            p = ok(login("setup").get("/file-readings/" + id + "/progress"));
            if ("READING".equals(p.path("files").path(3).path("state").asText())) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(p.path("state").asText()).isEqualTo("READING");
        assertThat(p.path("total").asInt()).isEqualTo(4);
        assertThat(p.path("done").asInt()).isEqualTo(3);
        assertThat(p.path("files").path(1).path("state").asText()).isEqualTo("FAILED");
        assertThat(p.path("files").path(1).path("error").asText()).contains("مفهوماً");
        // while the slow one is read, the first is already being corrected, and the correction is not lost
        ok(login("setup").put("/file-readings/" + id + "/rows/R1", Map.of("siteKind", "بوابة")));
        assertThat(login("setup").post("/file-readings/" + id + "/messages", Map.of("text", "احذف الأول")).status()).as("the conversation waits").isEqualTo(400);
        hold.countDown();
        JsonNode v = done("setup", id);
        assertThat(row(v, nm("موقع أول")).path("siteKind").asText()).isEqualTo("بوابة");
        assertThat(v.path("rows")).as("the same place in two files is one row").hasSize(3);
        assertThat(row(v, nm("موقع أول")).path("also")).hasSize(1);
        assertThat(row(v, nm("موقع معطوب")).path("doubts").toString()).as("found by rule although the model failed").contains("سطر الإحداثي");
        assertThat(count("select count(*) from notification where kind = 'FILE_READING' and link = :p", "#siteSetup/files/" + id)).isEqualTo(1);
        // again, that file alone; its first row is replaced, not doubled
        answer = this::place;
        asked.clear();
        ok(login("setup").post("/file-readings/" + id + "/read", Map.of("files", List.of(file(v, "bad.txt").path("id").asText()))));
        v = done("setup", id);
        assertThat(asked).hasSize(1);
        assertThat(v.path("rows")).hasSize(3);
        assertThat(file(v, "bad.txt").path("state").asText()).isEqualTo("READ");
        assertThat(row(v, nm("موقع معطوب")).path("doubts")).isEmpty();
    }

    private JsonNode done(String who, String id) throws Exception {
        for (int i = 0; i < 200; i++) {
            JsonNode v = login(who).get("/file-readings/" + id).body();
            if (!"READING".equals(v.path("state").asText())) {
                return v;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("still reading");
    }

    @Test
    @DisplayName("FR-8: the points take a circle of a chosen size, or none; a row's own choice stays; many rows change at once; the site says what its circle is")
    void circles() throws Exception {
        settings("{\"enabled\":false}");
        String a = nm("نقطة أولى"), c = nm("نقطة ثانية");
        String id = upload("setup", "a.txt", a + ": " + at(0, 0.15) + "\n" + c + ": " + at(0.05, 0.15)).path("id").asText();
        JsonNode v = read("setup", id);
        assertThat(row(v, a).path("outline").isNull()).as("a point stays a point until somebody asks").isTrue();
        assertThat(login("setup").put("/file-readings/" + id + "/point-shape", Map.of("radius", 5)).status()).isEqualTo(400);
        int most = v.path("largestCircle").asInt();
        assertThat(most).as("what the policy's largest site is as a circle").isBetween(200, 25_000);
        assertThat(login("setup").put("/file-readings/" + id + "/point-shape", Map.of("radius", most + 1)).toString()).contains("أكبر دائرة");
        ok(login("setup").put("/file-readings/" + id + "/rows/R2", Map.of("shape", "CIRCLE", "radius", 150)));
        v = ok(login("setup").put("/file-readings/" + id + "/point-shape", Map.of("radius", 200)));
        assertThat(row(v, a).path("radius").asDouble()).isEqualTo(200);
        assertThat(row(v, c).path("radius").asDouble()).isEqualTo(150);
        double top = 0;
        for (JsonNode q : row(v, a).path("outline").path("coordinates").path(0)) {
            top = Math.max(top, q.path(1).asDouble());
        }
        assertThat((top - la) * 111_132).isCloseTo(200, org.assertj.core.api.Assertions.within(1.0));
        // the files read later take the same choice
        add("setup", id, "b.txt", nm("نقطة ثالثة") + ": " + at(0.1, 0.15));
        v = read("setup", id);
        assertThat(row(v, nm("نقطة ثالثة")).path("shape").asText()).isEqualTo("CIRCLE");
        v = ok(login("setup").put("/file-readings/" + id + "/rows", Map.of("rows", List.of("R1", "R3"), "edit", Map.of("siteKind", "مخيم"))));
        assertThat(row(v, a).path("siteKind").asText()).isEqualTo("مخيم");
        assertThat(row(v, c).path("siteKind").asText()).isEmpty();
        JsonNode s = ok(login("setup").post("/file-readings/" + id + "/save", Map.of("rows", List.of("R1"), "reason", "تسجيل نقطة بدائرة")));
        assertThat(s.path("saved").asInt()).as(s.path("refused").toString()).isEqualTo(1);
        UUID site = UUID.fromString(row(s, a).path("siteId").asText());
        assertThat(count("select count(*) from site_geometry_version where site_id = :p", site)).isEqualTo(1);
        assertThat(jdbc.sql("select notes from site where id = :p").param("p", site).query(String.class).single()).contains("نصف قطرها 200 متر");
        java.util.HashMap<String, Object> none = new java.util.HashMap<>();
        none.put("radius", null);
        v = ok(login("setup").put("/file-readings/" + id + "/point-shape", none));
        assertThat(row(v, nm("نقطة ثالثة")).path("shape").asText()).isEqualTo("POINT");
    }

    @Test
    @DisplayName("FR-9: a refused key stops the reading once, tells who can mend it, and the rest goes on after; a restart takes the reading up by itself; a busy server is asked again")
    void goesOn() throws Exception {
        person("fixer", role("FRCONF", "ALL", "VIEW", "CONFIGURE"), top);
        code = 401;
        String id = upload("setup", "a.txt", nm("ألف") + ": " + at(0, 0.2)).path("id").asText();
        add("setup", id, "b.txt", nm("باء") + ": " + at(0.05, 0.2));
        JsonNode v = read("setup", id);
        assertThat(asked).as("the second file is not sent to a server that refuses").hasSize(1);
        assertThat(v.path("problem").asText()).contains("المفتاح", "بقي 1");
        assertThat(file(v, "b.txt").path("state").asText()).isEqualTo("WAITING");
        assertThat(ok(login("fixer").get("/notifications")).toString()).contains("توقفت قراءة الملفات");
        // the server is mended, and the program restarts in the middle
        code = 200;
        answer = this::place;
        jdbc.sql("update file_reading set state = 'READING' where id = :p").param("p", UUID.fromString(id)).update();
        readings.resume();
        v = done("setup", id);
        assertThat(file(v, "b.txt").path("state").asText()).isEqualTo("READ");
        assertThat(row(v, nm("باء")).path("points")).hasSize(1);
        // busy twice, then answers
        client.waits(0, 0, 0);
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        code = 429;
        answer = this::place;
        busy = () -> n.incrementAndGet() >= 3 ? 200 : 429;
        add("setup", id, "c.txt", nm("جيم") + ": " + at(0.1, 0.2));
        v = read("setup", id);
        assertThat(file(v, "c.txt").path("state").asText()).as(v.path("problem").asText()).isEqualTo("READ");
        assertThat(n.get()).isEqualTo(3);
        // stopped by the person: what waits says so
        assertThat(ok(login("setup").post("/file-readings/" + id + "/stop", null)).path("state").asText()).isEqualTo("READY");
    }
}
