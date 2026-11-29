package ae.mover.system;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import ae.mover.authz.AccessPolicyService;
import ae.mover.common.Json;
import ae.mover.facilities.MapPackageService;
import ae.mover.forms.FormService;
import ae.mover.policy.PolicyService;
import ae.mover.requests.AccessPathDefault;
import ae.mover.stationing.StationingPolicyDefault;
import ae.mover.workflow.WorkflowService;

/**
 * Startup tasks: baseline configuration (roles, request types, first published form/workflow/policy versions) and local
 * map package registration. Every step is idempotent. The production build seeds no people, organisations or sample
 * requests: organisations and people come from the HR source, and fictional test data exists only in the separate test
 * environment ({@code ops/test-env}).
 */
@Component
@Order(1)
public class Bootstrap implements ApplicationRunner {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Bootstrap.class);

    private final JdbcClient jdbc;
    private final Json json;
    private final TransactionTemplate tx;
    private final PolicyService policies;
    private final FormService forms;
    private final WorkflowService workflows;
    private final MapPackageService maps;
    private final AccessPolicyService accessPolicies;
    private final boolean legacyFacilityRoles;
    private final AccessPathDefault accessPath;
    private final StationingPolicyDefault policyDefault;

    public Bootstrap(JdbcClient jdbc, Json json, TransactionTemplate tx, PolicyService policies,
                     FormService forms, WorkflowService workflows, MapPackageService maps, AccessPolicyService accessPolicies,
                     AccessPathDefault accessPath, StationingPolicyDefault policyDefault, @Value("${tmrkz.access.legacy-facility-roles:false}") boolean legacyFacilityRoles) {
        this.legacyFacilityRoles = legacyFacilityRoles;
        this.accessPath = accessPath;
        this.policyDefault = policyDefault;
        this.jdbc = jdbc;
        this.json = json;
        this.tx = tx;
        this.policies = policies;
        this.forms = forms;
        this.workflows = workflows;
        this.maps = maps;
        this.accessPolicies = accessPolicies;
    }

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(s -> {
            // Defensive singleton seed (ADR-097 post-mortem, 21 Nov 2026): V9 inserted the single
            // authz_sync_state row; if an administrator TRUNCATEs the business DB without dropping it,
            // AuthzSync.ready() fails because the row is missing. Re-seed on every startup is idempotent
            // (id=1 primary key, on conflict do nothing) and lets a platform-account sign-in (V21) still
            // succeed on an otherwise emptied database.
            jdbc.sql("insert into authz_sync_state(id) values (1) on conflict (id) do nothing").update();
            policies.ensureInitial();
            seedRoles();
            seedRequestTypes();
        });
        accessPolicies.ensureInitialVersion();
        // «مسار طلب الصلاحيات» on by default unless the owner said «لا» (ADR-114)
        accessPath.ensure();
        // «سياسة التمركز» in force from the start unless the system administrator publishes his own (ADR-115)
        policyDefault.ensure();
        maps.installBuiltin();
    }

    // ---- baseline configuration -----------------------------------------------------------------------

    private void seedRoles() {
        Object[][] roles = {
                // Configuration rights never imply reading request content or deciding (owner decision 2026-10-29); the one
                // operational right is «طلب إعادة التمركز ومناطق الانتشار» for any unit, which goes through the approvals like
                // anyone's (owner decision 17 Nov 2026, ADR-073; V46 adds it to an existing installation); «تهيئة المواقع» with
                // the stationing it records — site links and stationing corrections over everything (owner, 17 Nov 2026,
                // ADR-076; V48); and re-sending failed stationing events (ADR-078; V49).
                {"SYSTEM_ADMIN", "مدير النظام", "CONFIGURE,MANAGE_ACCESS,MANAGE_FACILITIES,VIEW_SOURCE_IDENTIFIERS,CREATE_RESTATIONING,MANAGE_SITE_LINKS,CORRECT_STATIONING,REPLAY_STATIONING_EVENTS", "ALL", false, true, 1},
                {"AUDITOR", "مدقق السجلات", "VIEW,AUDIT", "ALL", false, false, 7}};
        for (Object[] r : roles) {
            insertRole(r);
        }
        // ADR-095 Q3 (owner, 21 Nov 2026): on production (legacy-facility-roles=false, the default) the legacy MOVER
        // facility roles are permanently deleted — V64 removes them from the database and Bootstrap does not seed them
        // back. The test environment and the fictional acceptance stack still use MOVER's facilities reservation engine
        // and therefore keep the flag true: the roles are seeded again here so the facility workflow can be published.
        if (legacyFacilityRoles) {
            for (Object[] r : LEGACY_FACILITY_ROLES) {
                insertRole(r);
            }
        }
    }

    /** MOVER's facilities roles as seeded only in the test environment (owner Q3, 21 Nov 2026; ADR-095). */
    private static final Object[][] LEGACY_FACILITY_ROLES = {
            {"REQUESTER", "مقدم الطلب", "VIEW,CREATE,EDIT,EXECUTE", "ORGANIZATION", false, false, 2},
            {"FACILITIES_REVIEWER", "مراجع المرافق", "VIEW,REVIEW,EXPORT,EXECUTE,CLOSE", "ALL", false, false, 3},
            {"ORG_MANAGER", "مدير الجهة", "VIEW,CREATE,EDIT,REVIEW,EXPORT", "ORGANIZATION", false, false, 4},
            {"APPROVER", "صاحب الاعتماد", "VIEW,REVIEW,APPROVE,EXPORT", "ALL", false, false, 5},
            {"LIMITED_VIEWER", "اطلاع محدود", "VIEW_SUMMARY", "SITE", true, false, 6}};

    private void insertRole(Object[] r) {
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, system, sort_order)
                values (:c, :n, case when :p = '' then '{}'::text[] else string_to_array(:p, ',') end, :s, :so, :sys, :o)
                on conflict (code) do nothing""")
                .param("c", r[0]).param("n", r[1]).param("p", r[2]).param("s", r[3]).param("so", r[4])
                .param("sys", r[5]).param("o", r[6]).update();
    }

    private void seedRequestTypes() {
        Object[][] types = {
                {"TEMP_OCCUPANCY", "إشغال مؤقت", "NEW_RESERVATION", true, 1},
                {"ADMIN_TRANSFER", "نقل إداري", "NEW_RESERVATION", true, 2},
                {"EXTENSION", "تمديد", "EXTENSION", false, 3},
                {"MODIFICATION", "تعديل", "MODIFICATION", false, 4},
                {"CANCELLATION", "إلغاء", "CANCELLATION", false, 5},
                {"EVACUATION", "إخلاء", "EVACUATION", false, 6},
                {"ORG_RELOCATION", "نقل مقر جهة", "RELOCATION", false, 7}};
        for (Object[] t : types) {
            int inserted = jdbc.sql("""
                    insert into request_type(code, name, kind, multi_sites, multi_orgs, sort_order)
                    values (:c, :n, :k, :ms, true, :o) on conflict (code) do nothing""")
                    .param("c", t[0]).param("n", t[1]).param("k", t[2]).param("ms", t[3]).param("o", t[4]).update();
            if (inserted == 0) {
                continue;
            }
            String code = (String) t[0];
            UUID formId = UUID.randomUUID();
            jdbc.sql("insert into form_definition(id, request_type_code) values (:id, :t)").param("id", formId).param("t", code).update();
            UUID formVersion = UUID.randomUUID();
            jdbc.sql("insert into form_version(id, form_id, version, status, schema) values (:id, :f, 1, 'DRAFT', cast(:s as jsonb))")
                    .param("id", formVersion).param("f", formId).param("s", json.write(defaultForm())).update();
            forms.publishInternal(null, formVersion, null);
            UUID wfId = UUID.randomUUID();
            jdbc.sql("insert into workflow_definition(id, request_type_code) values (:id, :t)").param("id", wfId).param("t", code).update();
            UUID wfVersion = UUID.randomUUID();
            jdbc.sql("insert into workflow_version(id, workflow_id, version, status, definition) values (:id, :w, 1, 'DRAFT', cast(:d as jsonb))")
                    .param("id", wfVersion).param("w", wfId).param("d", json.write(defaultWorkflow((String) t[2]))).update();
            // ADR-078: without MOVER's facilities roles the retired roles hold no permission, so the facilities workflow cannot be
            // published (its final stage names a role without APPROVE) — and a NEW installation must still start (ADR-094: the
            // truly empty installation, 20 Nov 2026). The definition stays a draft the studio shows; nothing else needs it.
            if (legacyFacilityRoles) {
                workflows.publishInternal(null, wfVersion);
            } else {
                log.info("request type {}: facilities workflow seeded as a draft (facilities roles retired, ADR-078)", code);
            }
        }
    }

    public static Map<String, Object> defaultForm() {
        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(field("reason", "مبرر الطلب", "textarea", true, Map.of("minLength", 10, "maxLength", 2000), "DESCRIPTIVE", null));
        fields.add(field("headcount", "عدد المستفيدين", "number", false, Map.of("min", 1, "max", 100000), "RESTART_STAGES",
                List.of("facilities_review")));
        fields.add(field("reference", "المرجع الإداري", "text", false, Map.of("maxLength", 100), "DESCRIPTIVE", null));
        fields.add(field("attachments", "المرفقات", "files", false, Map.of(), "FULL_REAPPROVAL", null));
        return Map.of("fields", fields);
    }

    private static Map<String, Object> field(String id, String label, String kind, boolean required, Map<String, Object> extra,
                                             String policy, List<String> stages) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("id", id);
        f.put("label", label);
        f.put("kind", kind);
        f.put("required", required);
        f.put("visible", true);
        f.putAll(extra);
        f.put("changePolicy", policy);
        if (stages != null) {
            f.put("affectsStages", stages);
        }
        return f;
    }

    public static Map<String, Object> defaultWorkflow(String kind) {
        // relocation: the requesting organisation's manager endorses, the facilities reviewers check completeness and
        // refer for study, the approver decides; the requester then records the move (ADR-023)
        List<Map<String, Object>> stages = "RELOCATION".equals(kind) ? List.of(
                stage("org_approval", "موافقة الجهة الطالبة", "ORG_MANAGER", "REQUEST_ORG", 2, false),
                stage("facilities_review", "دراسة الاكتمال", "FACILITIES_REVIEWER", "RESOURCE_ORG", 2, false),
                stage("final_approval", "الدراسة والقرار", "APPROVER", "ANY", 2, true)) : List.of(
                stage("facilities_review", "دراسة المرفق", "FACILITIES_REVIEWER", "RESOURCE_ORG", 2, false),
                stage("org_approval", "موافقة الجهة", "ORG_MANAGER", "REQUEST_ORG", 2, false),
                stage("final_approval", "الاعتماد النهائي", "APPROVER", "ANY", 1, true));
        List<Map<String, Object>> execution = switch (kind) {
            case "NEW_RESERVATION" -> List.of(
                    exec("handover", "تسليم المرفق", "FACILITIES_REVIEWER", "RESOURCE_ORG", 1, true),
                    exec("receipt", "استلام المرفق", "REQUESTER", "REQUEST_ORG", 1, false));
            case "EVACUATION" -> List.of(exec("handover", "تسليم المرفق وإثبات الإخلاء", "FACILITIES_REVIEWER", "RESOURCE_ORG", 1, true));
            case "RELOCATION" -> List.of(exec("relocated", "تنفيذ النقل وفق القرار", "REQUESTER", "REQUEST_ORG", 7, true));
            default -> List.of();
        };
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("name", "مراجعة إدارية قياسية");
        def.put("stages", stages);
        def.put("execution", execution);
        return def;
    }

    private static Map<String, Object> stage(String key, String name, String role, String orgFrom, int sla, boolean fin) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("key", key);
        s.put("name", name);
        s.put("mode", "ALL");
        s.put("slaDays", sla);
        s.put("assignees", List.of(Map.of("role", role, "orgFrom", orgFrom)));
        s.put("final", fin);
        s.put("requiresSignature", fin);
        return s;
    }

    private static Map<String, Object> exec(String key, String name, String role, String orgFrom, int due, boolean evidence) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("key", key);
        e.put("name", name);
        e.put("role", role);
        e.put("orgFrom", orgFrom);
        e.put("dueDays", due);
        e.put("evidenceRequired", evidence);
        return e;
    }
}
