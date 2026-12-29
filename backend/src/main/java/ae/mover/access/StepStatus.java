package ae.mover.access;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An open step of a request of any kind, as «إدارة الطلبات» shows it (ADR-143): the unit it waits at — never a person — whether it
 * was directed there and where it was before, since when, and who can decide it there now. {@code unit} null: no unit of its
 * own, any holder of the role in scope.
 */
public record StepStatus(UUID id, String name, String capacity, UUID unit, boolean directed, UUID home, Instant since,
                         List<UUID> people, String problem) {

    public static final String NO_HOLDER = "NO_HOLDER";
    public static final String ALL_AWAY = "ALL_AWAY";
    public static final String ONLY_BARRED = "ONLY_BARRED";
    public static final String NO_AUTHORITY = "NO_AUTHORITY";
    public static final String OLD_ROUTE = "OLD_ROUTE";

    public static final String OWN_REQUEST = "لا يوجّه أحد طلباً قدّمه بنفسه؛ يوجّهه مدير نظام آخر.";
    public static final String ALREADY_THERE = "الطلب عند هذه الجهة الآن.";

    /** Why nobody can decide it, in plain words; null when someone can. */
    public String problemText() {
        return problem == null ? null : switch (problem) {
            case NO_HOLDER -> "لا يوجد معتمد يحمل «" + capacity + "» لهذه الجهة.";
            case ALL_AWAY -> "معتمدو هذه الجهة كلهم غير متاحين الآن (إجازة أو غياب في الموارد البشرية).";
            case ONLY_BARRED -> "لا يوجد لهذه الجهة إلا من لا يجوز له القرار: مقدم الطلب، أو من قرر خطوة أخرى فيه، أو من وجّهه.";
            case NO_AUTHORITY -> "الاعتماد النهائي لطلب الصلاحية لا يعطيه إلا من يشمل نطاقه وحدة مقدم الطلب.";
            default -> "هذه الخطوة من مسار قديم لم تعد تُقرر؛ أعد إرسال الطلب.";
        };
    }
}
