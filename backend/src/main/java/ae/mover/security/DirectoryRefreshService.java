package ae.mover.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.common.ApiException;
import ae.mover.common.Db;

/**
 * «تحديث بيانات المستخدمين» (ADR-159, owner 30 Dec 2026): number, name, rank and position of everyone already registered are read from
 * the directory again with the variables in force, instead of each person's next sign-in. With the read-only service account when
 * there is one; otherwise with the directory account typed for this one press, whose password is used for that bind and dropped.
 * It gives and takes no permission, and moves nobody between units (a move is still taken at the person's own sign-in).
 */
@Service
public class DirectoryRefreshService {

    /** Under the page's own time limit; whoever is left is read by the next press (those without data come first). */
    private static final Duration BUDGET = Duration.ofSeconds(60);
    private static final int NAMED = 20;

    private final JdbcClient jdbc;
    private final DirectoryAuthenticator directory;
    private final IdentityService identities;
    private final IntegrationSettingsService settings;

    public DirectoryRefreshService(JdbcClient jdbc, DirectoryAuthenticator directory, IdentityService identities,
                                   IntegrationSettingsService settings) {
        this.jdbc = jdbc;
        this.directory = directory;
        this.identities = identities;
        this.settings = settings;
    }

    public Map<String, Object> refresh(AccessContext ctx, String login, String password) {
        ctx.require(Permission.CONFIGURE);
        if (!ctx.canEverywhere(Permission.MANAGE_ACCESS)) {
            throw ApiException.forbidden("يحدّث بيانات المستخدمين مدير صلاحيات عام فقط.");
        }
        Map<UUID, String> names = new LinkedHashMap<>();
        // «platform» accounts live in Keycloak, not in the directory
        List<DirectoryAuthenticator.Target> targets = jdbc.sql("""
                select p.id, p.display_name, coalesce(d.username, p.username, case when p.bootstrap then substr(p.employee_no, 11) end) as login,
                       (select l.subject from identity_link l where l.person_id = p.id and l.issuer = :i limit 1) as uuid
                from person p left join person_directory_profile d on d.person_id = p.id
                where p.status = 'ACTIVE' and p.employee_no not like 'PLATFORM-%'
                  and not exists (select 1 from identity_link l where l.person_id = p.id and l.method = 'PLATFORM')
                  and coalesce(d.username, p.username, case when p.bootstrap then p.employee_no end) is not null
                order by (d.rank is not null and d.position is not null), d.observed_at nulls first, p.id""")
                .param("i", directory.issuer()).query((rs, n) -> {
                    names.put(Db.uuid(rs, "id"), rs.getString("display_name"));
                    return new DirectoryAuthenticator.Target(Db.uuid(rs, "id"), rs.getString("login"), rs.getString("uuid"));
                }).list();
        int[] n = new int[4]; // updated, without rank, without position, read
        List<Map<String, Object>> skipped = new ArrayList<>();
        int[] skips = new int[1];
        try {
            directory.readEach(login, password, targets, BUDGET, (t, user, why) -> {
                n[3]++;
                if (user != null) {
                    identities.refreshed(t.person(), user, directory.issuer());
                    n[0]++;
                    n[1] += user.profile().rank() == null ? 1 : 0;
                    n[2] += user.profile().position() == null ? 1 : 0;
                    return;
                }
                skips[0]++;
                if (skipped.size() < NAMED) {
                    skipped.add(Map.of("name", names.get(t.person()), "login", t.login(), "reason", why));
                }
            });
        } catch (DirectoryAuthenticator.DirectoryException e) {
            throw ApiException.validation(switch (e.failure()) {
                case INVALID_CREDENTIALS -> "رفض الدليل اسم المستخدم أو كلمة المرور؛ لم يُحدَّث شيء.";
                case TLS -> "رُفض الاتصال المؤمَّن بالدليل: الشهادة غير موثوقة أو اسم الخادم لا يطابقها.";
                case NOT_CONFIGURED -> "لا حساب خدمة للدليل: اكتب اسم مستخدم وكلمة مروره في خانتي الاختبار، ثم أعد التحديث.";
                default -> "انقطع الاتصال بالدليل بعد تحديث " + n[0] + ". أعد المحاولة.";
            });
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", targets.size());
        out.put("updated", n[0]);
        out.put("withoutRank", n[1]);
        out.put("withoutPosition", n[2]);
        out.put("skippedCount", skips[0]);
        out.put("skipped", skipped);
        out.put("left", targets.size() - n[3]);
        settings.audited(ctx, "DIRECTORY_PEOPLE_REFRESHED", Map.of("total", targets.size(), "updated", n[0], "skipped", skips[0]));
        return out;
    }
}
