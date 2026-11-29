package ae.mover.stationing;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import ae.mover.common.Json;

/**
 * «سياسة التمركز» is in force from the start (owner, 29 Nov 2026; ADR-115): an installation with no policy version publishes
 * the default of {@code stationing-policy-default.json} — the owner's distances, terrain allowances and area limit of 4 Nov
 * 2026, deployment areas as a square of 90,000 m², the route through «معتمد عمليات الوحدة» and «الاعتماد النهائي» with no
 * hierarchy level named yet — so «لا سياسة تمركز نافذة» never shows. The system administrator changes it in «سياسة التمركز»;
 * once any version exists nothing is published again. A failure never stops start-up.
 */
@Component
public class StationingPolicyDefault {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(StationingPolicyDefault.class);
    /** The label of the default's hierarchy levels as published before it named each level; shown as «اعتماد المستوى n». */
    public static final String GENERIC_LABEL = "اعتماد الوحدة الأعلى";
    static final String REASON = "سياسة افتراضية نُشرت تلقائياً عند التثبيت — يغيّرها مدير النظام من «سياسة التمركز»";

    private final StationingPolicyStore store;
    private final Json json;
    private final Clock clock;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;

    public StationingPolicyDefault(StationingPolicyStore store, Json json, Clock clock, org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.store = store;
        this.json = json;
        this.clock = clock;
    }

    public void ensure() {
        if (jdbc.sql("select count(*) from stationing_policy_version").query(Long.class).single() > 0) {
            return;
        }
        try (InputStream in = new ClassPathResource("stationing-policy-default.json").getInputStream()) {
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> raw = json.read(new String(in.readAllBytes(), StandardCharsets.UTF_8), java.util.Map.class);
            // terrain: the dataset installed here, or no terrain rule until one is loaded (distances and area are still measured)
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> sc = (java.util.Map<String, Object>) raw.get("terrainSlopeClassification");
            java.util.Map<String, Object> dataset = jdbc.sql("select code, version from terrain_dataset order by loaded_at desc limit 1")
                    .query().listOfRows().stream().findFirst().orElse(null);
            if (dataset != null) {
                sc.put("datasetCode", dataset.get("code"));
                sc.put("datasetVersion", dataset.get("version"));
            } else {
                sc.put("datasetCode", null);
                sc.put("datasetVersion", null);
                for (String leg : java.util.List.of("primary", "alternative")) {
                    @SuppressWarnings("unchecked")
                    java.util.Map<String, Object> l = (java.util.Map<String, Object>) raw.get(leg);
                    l.put("terrainApplies", false);
                }
            }
            // the route: the requesting unit's direct parent approves as the final level, whatever its level (the administrator
            // names the approving levels in «سياسة التمركز»); then «معتمد عمليات الوحدة» and «الاعتماد النهائي»
            java.util.List<java.util.Map<String, Object>> levels = new java.util.ArrayList<>();
            for (int level = 1; level <= 30; level++) {
                levels.add(java.util.Map.of("level", level, "approves", true, "label", "اعتماد المستوى " + level, "finalStage", true,
                        "dependsOn", java.util.List.of()));
            }
            raw.put("routing", java.util.Map.of("startAt", "PARENT", "levels", levels));
            StationingPolicy values = json.convert(raw, StationingPolicy.class);
            java.util.List<String> problems = store.validate(values);
            if (!problems.isEmpty()) {
                log.warn("the default stationing policy is not valid: {}", problems);
                return;
            }
            // recorded under the platform administrator (the version table names who published); none yet: wait for him
            java.util.UUID by = jdbc.sql("""
                    select id from person where username in ('admin', 'developer') order by case username when 'admin' then 0 else 1 end limit 1""")
                    .query(java.util.UUID.class).optional().orElse(null);
            if (by == null) {
                return;
            }
            StationingPolicyStore.PolicyVersion v = store.publishDefault(values, REASON, clock.instant(), by);
            if (v != null) {
                log.info("default stationing policy published as version {}", v.version());
            }
        } catch (Exception e) {
            log.warn("the default stationing policy could not be published: {}", e.getMessage());
        }
    }
}
