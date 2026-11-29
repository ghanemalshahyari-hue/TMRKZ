package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import ae.mover.requests.AccessPathDefault;
import ae.mover.workflow.WorkflowService;

/**
 * «مسار طلب الصلاحيات» on by default (owner, 29 Nov 2026; ADR-114): with no access request type at all, the standard route is
 * created and published by itself; a type the administrator removed is the owner's «لا» and is never created again.
 */
class AccessPathDefaultIT extends IntegrationTest {

    @Autowired
    AccessPathDefault accessPath;
    @Autowired
    WorkflowService workflows;

    private List<String> accessTypes() {
        return jdbc.sql("select code from request_type where kind = 'ACCESS'").query(String.class).list();
    }

    private void roles() {
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, system, sort_order) values
                  ('UNIT_ACCESS_MANAGER', 'مدير صلاحيات الوحدة', '{MANAGE_ACCESS,REVIEW}', 'ORGANIZATION', false, false, 40),
                  ('ACCESS_FINAL_APPROVER', 'معتمد طلبات الصلاحية', '{REVIEW,APPROVE}', 'ALL', false, false, 41)
                on conflict (code) do nothing""").update();
    }

    @Test
    @DisplayName("No access type at all: «طلب صلاحيات» is created with the standard route and published; asked again, nothing more")
    void createdWhenNone() {
        roles();
        List<String> before = accessTypes();
        List<String> active = jdbc.sql("select code from request_type where kind = 'ACCESS' and active").query(String.class).list();
        // the shared test database: earlier tests' access types are moved aside for this test and put back after it
        jdbc.sql("update request_type set kind = 'EXTENSION' where kind = 'ACCESS'").update();
        String made = null;
        try {
            assertThat(accessPath.ensure()).as("nothing decided yet: the default is created").isTrue();
            List<String> now = accessTypes();
            assertThat(now).hasSize(1);
            made = now.get(0);
            assertThat(jdbc.sql("select active from request_type where code = :c").param("c", made).query(Boolean.class).single()).isTrue();
            assertThat(workflows.latestPublished(made)).as("the route is published").isNotNull();
            String def = jdbc.sql("""
                    select v.definition::text from workflow_version v join workflow_definition w on w.id = v.workflow_id
                     where w.request_type_code = :c and v.status = 'PUBLISHED'""").param("c", made).query(String.class).single();
            assertThat(def).contains("UNIT_ACCESS_MANAGER").contains("ACCESS_FINAL_APPROVER").contains("BY_SCOPE");
            assertThat(accessPath.ensure()).as("already there: not created twice").isFalse();
            assertThat(accessTypes()).hasSize(1);
        } finally {
            if (made != null) {
                jdbc.sql("update request_type set active = false where code = :c").param("c", made).update();
            }
            if (!before.isEmpty()) {
                jdbc.sql("update request_type set kind = 'ACCESS' where code = any(string_to_array(:c, ','))")
                        .param("c", String.join(",", before)).update();
                jdbc.sql("update request_type set active = (code = any(string_to_array(:a, ','))) where code = any(string_to_array(:c, ','))")
                        .param("a", String.join(",", active)).param("c", String.join(",", before)).update();
            }
        }
    }

    @Test
    @DisplayName("The owner's «لا»: an access type removed in the studio stays removed — the default is not created again")
    void removedStaysRemoved() {
        roles();
        List<String> active = jdbc.sql("select code from request_type where kind = 'ACCESS' and active").query(String.class).list();
        if (accessTypes().isEmpty()) {
            assertThat(accessPath.ensure()).isTrue();
            active = jdbc.sql("select code from request_type where kind = 'ACCESS' and active").query(String.class).list();
        }
        jdbc.sql("update request_type set active = false where kind = 'ACCESS'").update();
        try {
            assertThat(accessPath.ensure()).isFalse();
            assertThat(jdbc.sql("select count(*) from request_type where kind = 'ACCESS' and active").query(Long.class).single()).isZero();
        } finally {
            if (!active.isEmpty()) {
                jdbc.sql("update request_type set active = true where code = any(string_to_array(:c, ','))")
                        .param("c", String.join(",", active)).update();
            }
        }
    }
}
