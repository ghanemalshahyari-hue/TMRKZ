package ae.mover.requests;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import ae.mover.common.Json;
import ae.mover.forms.FormService;
import ae.mover.system.Bootstrap;
import ae.mover.workflow.WorkflowService;

/**
 * «مسار طلب الصلاحيات» is on by default (owner, 29 Nov 2026; ADR-114): an installation with no access request type at all gets
 * «طلب صلاحيات» with the standard route — «مدير صلاحيات الوحدة» of the person's unit reviews, «معتمد طلبات الصلاحية» decides —
 * published by itself, as soon as both roles exist. Only the owner's «لا» keeps it off: an access type removed in «استوديو
 * المسارات» stays as an inactive row and is never created again; an access type the administrator made himself is left as it is.
 */
@Component
public class AccessPathDefault {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AccessPathDefault.class);
    static final List<String> ROLES = List.of("UNIT_ACCESS_MANAGER", "ACCESS_FINAL_APPROVER");

    private final JdbcClient jdbc;
    private final Json json;
    private final FormService forms;
    private final WorkflowService workflows;
    private final TransactionTemplate apart;

    public AccessPathDefault(JdbcClient jdbc, Json json, FormService forms, WorkflowService workflows, PlatformTransactionManager tm) {
        this.jdbc = jdbc;
        this.json = json;
        this.forms = forms;
        this.workflows = workflows;
        this.apart = new TransactionTemplate(tm);
        this.apart.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** True when the default path was created now. Never throws: a failure leaves the installation as it was, and says why. */
    public boolean ensure() {
        if (decided() || !rolesReady()) {
            return false;
        }
        try {
            Boolean made = apart.execute(s -> create());
            if (Boolean.TRUE.equals(made)) {
                log.info("«مسار طلب الصلاحيات» published by default: unit access manager reviews, access final approver decides");
            }
            return Boolean.TRUE.equals(made);
        } catch (RuntimeException e) {
            log.warn("the default access request path could not be published: {}", e.getMessage());
            return false;
        }
    }

    /** An access type exists, active or removed: the administrator's choice (or an earlier default) stands. */
    private boolean decided() {
        return jdbc.sql("select count(*) from request_type where kind = 'ACCESS'").query(Long.class).single() > 0;
    }

    private boolean rolesReady() {
        return jdbc.sql("select count(*) from role_def where code = any(string_to_array(:r, ','))")
                .param("r", String.join(",", ROLES)).query(Long.class).single() == ROLES.size();
    }

    private boolean create() {
        String code = "T_ACCESS_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        int inserted = jdbc.sql("""
                insert into request_type(code, name, kind, multi_sites, multi_orgs, sort_order)
                select :c, 'طلب صلاحيات', 'ACCESS', false, true, coalesce(max(sort_order), 0) + 1 from request_type
                 where not exists (select 1 from request_type where kind = 'ACCESS')
                on conflict (code) do nothing""").param("c", code).update();
        if (inserted == 0) {
            return false;
        }
        UUID formId = UUID.randomUUID();
        jdbc.sql("insert into form_definition(id, request_type_code) values (:id, :t)").param("id", formId).param("t", code).update();
        UUID formVersion = UUID.randomUUID();
        jdbc.sql("insert into form_version(id, form_id, version, status, schema) values (:id, :f, 1, 'DRAFT', cast(:s as jsonb))")
                .param("id", formVersion).param("f", formId).param("s", json.write(Bootstrap.defaultForm())).update();
        forms.publishInternal(null, formVersion, null);
        UUID wfId = UUID.randomUUID();
        jdbc.sql("insert into workflow_definition(id, request_type_code) values (:id, :t)").param("id", wfId).param("t", code).update();
        UUID wfVersion = UUID.randomUUID();
        jdbc.sql("insert into workflow_version(id, workflow_id, version, status, definition) values (:id, :w, 1, 'DRAFT', cast(:d as jsonb))")
                .param("id", wfVersion).param("w", wfId).param("d", json.write(standardRoute())).update();
        workflows.publishInternal(null, wfVersion);
        return true;
    }

    /** The standard route, as the studio draws it: start → unit access manager (by scope) → access final approver → approved. */
    static Map<String, Object> standardRoute() {
        return Map.of("name", "طلب صلاحيات", "stages", List.of(), "execution", List.of(), "graph", Map.of(
                "nodes", List.of(
                        Map.of("id", "st", "type", "start", "name", "بداية الطلب", "x", 300, "y", 0),
                        step("rev", "مراجعة مدير صلاحيات الوحدة", "UNIT_ACCESS_MANAGER", 150, false),
                        step("fin", "اعتماد طلبات الصلاحية", "ACCESS_FINAL_APPROVER", 320, true),
                        Map.of("id", "ok", "type", "end_approved", "name", "معتمد", "x", 300, "y", 480)),
                "edges", List.of(
                        Map.of("from", "st", "to", "rev"),
                        Map.of("from", "rev", "to", "fin", "when", "approved"),
                        Map.of("from", "fin", "to", "ok", "when", "approved"))));
    }

    private static Map<String, Object> step(String id, String name, String role, int y, boolean fin) {
        return Map.of("id", id, "type", "approval", "name", name, "x", 300, "y", y, "mode", "ANY", "slaDays", 3,
                "assignees", List.of(Map.of("role", role, "orgFrom", "BY_SCOPE")), "final", fin, "requiresSignature", false);
    }
}
