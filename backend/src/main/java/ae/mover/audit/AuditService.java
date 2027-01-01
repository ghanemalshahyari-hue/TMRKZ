package ae.mover.audit;

import java.util.Map;
import java.util.UUID;

import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import ae.mover.common.Json;
import ae.mover.security.Actor;

/**
 * Writes the production audit trail. Rows are append-only (database triggers reject UPDATE/DELETE/TRUNCATE) and
 * are written inside the caller's transaction, so an audited action and its audit row commit or roll back together.
 */
@Service
public class AuditService {

    private final JdbcClient jdbc;
    private final Json json;

    public AuditService(JdbcClient jdbc, Json json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Capacity of the actor at the time of the action (role, organisation, delegation). */
    public record Capacity(String roleName, String orgName, UUID delegationId) {
        public static final Capacity NONE = new Capacity(null, null, null);
    }

    public void recordAs(Actor actor, String action, String entityType, String entityId, String entityLabel,
                         Map<String, ?> detail, String reason) {
        record(actor, Capacity.NONE, action, entityType, entityId, entityLabel, detail, reason, null);
    }

    public void record(Actor actor, Capacity capacity, String action, String entityType, String entityId,
                       String entityLabel, Map<String, ?> detail, String reason, Integer revision) {
        jdbc.sql("""
                insert into audit_event(actor_person_id, actor_name, actor_role, actor_org, via_delegation_id, action,
                                        entity_type, entity_id, entity_label, detail, reason, revision, trace_id)
                values (:pid, :pname, :role, :org, :del, :action, :etype, :eid, :elabel, cast(:detail as jsonb),
                        :reason, :rev, :trace)""")
                .param("pid", actor == null ? null : actor.personId())
                .param("pname", actor == null ? "النظام" : actor.displayName())
                .param("role", capacity.roleName())
                .param("org", capacity.orgName())
                .param("del", capacity.delegationId())
                .param("action", action)
                .param("etype", entityType)
                .param("eid", entityId)
                .param("elabel", entityLabel)
                .param("detail", json.write(detail == null ? Map.of() : detail))
                .param("reason", reason)
                .param("rev", revision)
                .param("trace", MDC.get("traceId"))
                .update();
    }

    public void system(String action, String entityType, String entityId, String entityLabel, Map<String, ?> detail) {
        record(null, Capacity.NONE, action, entityType, entityId, entityLabel, detail, null, null);
    }

    public static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("LOGIN", "تسجيل دخول"),
            Map.entry("LOGIN_FAILED", "محاولة دخول فاشلة"),
            Map.entry("LOGOUT", "تسجيل خروج"),
            Map.entry("DEMO_SWITCH", "تبديل مستخدم تجريبي"),
            Map.entry("REQUEST_CREATED", "إنشاء طلب"),
            Map.entry("DRAFT_SAVED", "حفظ مسودة"),
            Map.entry("REQUEST_SUBMITTED", "تقديم الطلب"),
            Map.entry("REQUEST_RESUBMITTED", "إعادة تقديم"),
            Map.entry("STAGE_CARRIED_FORWARD", "حمل موافقة سابقة"),
            Map.entry("TASK_APPROVED", "موافقة"),
            Map.entry("TASK_REFERRED", "إحالة للدراسة"),
            Map.entry("RELOCATION_PROPOSAL_SAVED", "حفظ مقترح نقل المقر"),
            Map.entry("PLACEMENT_RULE_SAVED", "حفظ قاعدة مسافة التمركز"),
            Map.entry("DECISION_COMMUNICATED", "تسجيل إبلاغ القرار"),
            Map.entry("REQUEST_RETURNED", "إرجاع للتعديل"),
            Map.entry("REQUEST_REJECTED", "رفض الطلب"),
            Map.entry("APPROVAL_SIGNED", "اعتماد وتوثيق"),
            Map.entry("REQUEST_APPROVED", "تثبيت القرار والحجز الإداري"),
            Map.entry("RESERVATION_CREATED", "إنشاء حجز"),
            Map.entry("RESERVATION_CHANGED", "تغيير حجز"),
            Map.entry("RESERVATION_RELEASED", "إخلاء حجز"),
            Map.entry("EXECUTION_COMPLETED", "إكمال مهمة تنفيذ"),
            Map.entry("EXECUTION_ACKNOWLEDGED", "إقرار بإنجاز العمل (ليس اعتماداً)"),
            Map.entry("REQUEST_CLOSED", "الإنجاز الإداري وإغلاق الطلب"),
            Map.entry("ATTACHMENT_UPLOADED", "رفع مرفق"),
            Map.entry("ATTACHMENT_REJECTED", "رفض مرفق"),
            Map.entry("ATTACHMENT_DOWNLOADED", "تنزيل مرفق"),
            Map.entry("FORM_DRAFT_SAVED", "حفظ مسودة نموذج"),
            Map.entry("FORM_PUBLISHED", "نشر إصدار نموذج"),
            Map.entry("WORKFLOW_DRAFT_SAVED", "حفظ مسودة تدفق"),
            Map.entry("WORKFLOW_PUBLISHED", "نشر إصدار تدفق"),
            Map.entry("POLICY_DRAFT_SAVED", "حفظ مسودة سياسة"),
            Map.entry("POLICY_PUBLISHED", "نشر إعدادات"),
            Map.entry("ROLE_UPDATED", "تعديل صلاحيات دور"),
            Map.entry("MEMBERSHIP_CREATED", "إضافة عضوية"),
            Map.entry("IDENTITY_LINKED", "ربط حساب دخول بسجل شخص"),
            Map.entry("IDENTITY_LINK_REFUSED", "رفض ربط حساب دخول"),
            Map.entry("HR_PERSON_IMPORTED", "استيراد شخص واحد من الموارد البشرية"),
            Map.entry("BOOTSTRAP_ADMIN_CREATED", "إنشاء مدير التهيئة الأولى المؤقت"),
            Map.entry("BOOTSTRAP_ADMIN_REPLACED", "انتقال مدير التهيئة الأولى إلى سجله"),
            Map.entry("PLATFORM_ACCOUNT_CREATED", "إنشاء حساب منصة دائم"),
            Map.entry("PLATFORM_GRANT_RENEWED", "تجديد صلاحية دائمة لحساب منصة"),
            Map.entry("MEMBERSHIP_ENDED", "إنهاء عضوية"),
            Map.entry("TASKS_REALIGNED", "إعادة مواءمة المهام"),
            Map.entry("TASK_ROUTED_SEPARATION_OF_DUTIES", "إحالة مهمة لا صاحب صفة مستقل لها"),
            Map.entry("DELEGATION_CREATED", "إنشاء تفويض"),
            Map.entry("DELEGATION_REVOKED", "إلغاء تفويض"),
            Map.entry("SITE_CREATED", "إنشاء موقع"),
            Map.entry("SITE_UPDATED", "تعديل موقع"),
            Map.entry("SITE_RETIRED", "إيقاف موقع"),
            Map.entry("RESOURCE_CREATED", "إنشاء مورد"),
            Map.entry("EXPORT_CREATED", "إنشاء تصدير"),
            Map.entry("EXPORT_DOWNLOADED", "تنزيل تصدير"),
            Map.entry("ORG_IMPORT_PREVIEWED", "معاينة استيراد الهيكل"),
            Map.entry("ORG_IMPORT_COMMITTED", "اعتماد استيراد الهيكل"),
            Map.entry("MAP_PACKAGE_INSTALLED", "تثبيت حزمة خرائط"),
            Map.entry("MAP_PACKAGE_UPLOADED", "رفع حزمة خرائط للمراجعة"),
            Map.entry("MAP_PACKAGE_ACTIVATED", "تفعيل حزمة خرائط"),
            Map.entry("MAP_PACKAGE_DISABLED", "تعطيل حزمة خرائط"),
            Map.entry("MAP_PACKAGE_REJECTED", "رفض حزمة خرائط"),
            Map.entry("SITE_BOUNDARY_PUBLISHED", "نشر إصدار حدود موقع"),
            Map.entry("MAP_IMPORT_PREVIEWED", "معاينة استيراد حدود"),
            Map.entry("MAP_IMPORT_REJECTED", "رفض ملف حدود"),
            Map.entry("MAP_IMPORT_PUBLISHED", "نشر حدود مستوردة"),
            Map.entry("MAP_IMPORT_CANCELLED", "إلغاء استيراد حدود"),
            Map.entry("MAP_BOUNDARIES_EXPORTED", "تصدير حدود المواقع"),
            Map.entry("DEMO_DATA_SEEDED", "تهيئة بيانات تجريبية"),
            Map.entry("STATIONING_POLICY_PUBLISHED", "نشر نسخة من سياسة التمركز"),
            Map.entry("STATIONING_CORRECTED", "تصحيح تمركز وحدة"),
            Map.entry("SITE_LINK_CREATED", "ربط موقع بوحدة"),
            Map.entry("SITE_LINK_ENDED", "إنهاء ربط موقع بوحدة"),
            Map.entry("RESTATIONING_CREATED", "إنشاء طلب إعادة تمركز"),
            Map.entry("RESTATIONING_EDITED", "تعديل طلب إعادة تمركز"),
            Map.entry("RESTATIONING_SUBMITTED", "إرسال طلب إعادة تمركز"),
            Map.entry("RESTATIONING_RESUBMITTED", "إعادة إرسال طلب إعادة تمركز بعد التعديل"),
            Map.entry("RESTATIONING_RECONFIRMED", "تأكيد طلب بعد تغيّر الهيكل وإعادة بناء المسار"),
            Map.entry("RESTATIONING_STAGE_APPROVED", "اعتماد مرحلة في طلب إعادة تمركز"),
            Map.entry("RESTATIONING_RETURNED", "إرجاع طلب إعادة تمركز للتعديل"),
            Map.entry("RESTATIONING_REJECTED", "رفض طلب إعادة تمركز"),
            Map.entry("RESTATIONING_FINAL_APPROVAL", "اعتماد نهائي لطلب إعادة تمركز بانتظار التفعيل"),
            Map.entry("RESTATIONING_DIRECTED", "توجيه طلب تمركز إلى جهة أخرى"),
            Map.entry("RESTATIONING_PAUSED", "إيقاف طلب إعادة تمركز لتغيّر الهيكل التنظيمي"),
            Map.entry("RESTATIONING_ACTIVATED", "تفعيل طلب إعادة تمركز"),
            Map.entry("RESTATIONING_TEMPORARY_STARTED", "بدء تمركز مؤقت"),
            Map.entry("RESTATIONING_TEMPORARY_RETURNED", "انتهاء تمركز مؤقت والعودة إلى التمركز الأصلي"),
            Map.entry("RESTATIONING_CANCELLED_BY_REQUESTER", "إلغاء مقدم الطلب لطلبه"),
            Map.entry("SELF_APPROVAL_UNIT_SET", "السماح لمقدم الطلب باعتماد طلبه في وحدة"),
            Map.entry("SELF_APPROVAL_UNIT_REMOVED", "إيقاف اعتماد مقدم الطلب لطلبه في وحدة"),
            Map.entry("RESTATIONING_CANCELLATION_REQUESTED", "طلب إلغاء طلب إعادة تمركز قبل التفعيل"),
            Map.entry("RESTATIONING_PRE_ACTIVATION_CANCELLATION_APPROVED", "قبول الإلغاء قبل التفعيل"),
            Map.entry("RESTATIONING_PRE_ACTIVATION_CANCELLATION_REJECTED", "رفض الإلغاء قبل التفعيل"),
            Map.entry("RESTATIONING_START_CANCELLATION_REQUESTED", "طلب إلغاء تمركز مؤقت قبل بدء نفاذه"),
            Map.entry("RESTATIONING_BEFORE_START_CANCELLATION_APPROVED", "قبول إلغاء التمركز المؤقت قبل بدء نفاذه"),
            Map.entry("RESTATIONING_BEFORE_START_CANCELLATION_REJECTED", "رفض إلغاء التمركز المؤقت قبل بدء نفاذه"),
            Map.entry("RESTATIONING_EARLY_RETURN_REQUESTED", "طلب عودة مبكرة من تمركز مؤقت"),
            Map.entry("RESTATIONING_EARLY_RETURN_APPROVED", "قبول العودة المبكرة"),
            Map.entry("RESTATIONING_EARLY_RETURN_REJECTED", "رفض العودة المبكرة"),
            Map.entry("RESTATIONING_RETURNED_EARLY", "عودة مبكرة من تمركز مؤقت"),
            Map.entry("RESTATIONING_EXTENSION_CREATED", "إعداد تمديد تمركز مؤقت"),
            Map.entry("RESTATIONING_EXTENSION_ACTIVATED", "تفعيل تمديد تمركز مؤقت"),
            Map.entry("RESTATIONING_EXTENSION_LAPSED", "سقوط تمديد لم يُفعَّل قبل انتهاء التمركز المؤقت"),
            Map.entry("STATIONING_START_HELD", "إيقاف بدء تمركز مؤقت بانتظار قرار الإلغاء"),
            Map.entry("STATIONING_TEMPORARY_STARTED", "بدء نفاذ تمركز مؤقت بعد رفض إلغائه"),
            Map.entry("STATIONING_TEMPORARY_WINDOW_EXPIRED_WITHOUT_START", "انقضاء نافذة تمركز مؤقت دون بدء"));

    /** The rest of the actions, so the audit page never shows a code (owner, 30 Nov 2026: no English on the screens). */
    private static final Map<String, String> MORE = Map.ofEntries(
            Map.entry("LAND_DATA_UPLOADED", "رفع بيانات المباني والطرق"),
            Map.entry("LAND_DATA_DELETED", "حذف بيانات المباني والطرق"),
            Map.entry("MAP_LIBRARY_UPLOADED", "رفع خريطة"),
            Map.entry("MAP_LIBRARY_PUBLISHED", "نشر خريطة"),
            Map.entry("MAP_LIBRARY_HIDDEN", "إخفاء خريطة"),
            Map.entry("MAP_LIBRARY_ARCHIVED", "أرشفة خريطة"),
            Map.entry("MAP_LIBRARY_DEFAULT", "تغيير الخريطة الافتراضية"),
            Map.entry("MAP_LIBRARY_SETTINGS", "تعديل إعدادات خريطة"),
            Map.entry("MAP_LIBRARY_CONVERTED_AGAIN", "إعادة تحويل خريطة"),
            Map.entry("MAP_LIBRARY_DELETED", "حذف خريطة نهائياً"),
            Map.entry("ACCESS_BATCH_SAVED", "حفظ دفعة صلاحيات"),
            Map.entry("ACCESS_OFFER_CHANGED", "تعديل الأدوار القابلة للطلب"),
            Map.entry("ACCESS_REQUEST_FINAL_APPROVED", "اعتماد نهائي لطلب صلاحية"),
            Map.entry("ACCESS_REQUEST_RECOMMENDED", "توصية على طلب صلاحية"),
            Map.entry("ACCESS_REQUEST_SUBMITTED", "تقديم طلب صلاحية"),
            Map.entry("ACCESS_REQUEST_UNIT_CHANGED", "تغيرت وحدة مقدم طلب الصلاحية"),
            Map.entry("ACCESS_REVIEW_SKIPPED", "تجاوز مراجعة طلب صلاحية"),
            Map.entry("ACCESS_REVIEW_BYPASSED", "تجاوز مراجعة الوحدة بقرار المعتمد النهائي"),
            Map.entry("ACCESS_REQUEST_WITHDRAWN", "إلغاء طلب صلاحية من مقدمه"),
            Map.entry("HR_ADMIN_DEPARTED", "مدير نظام لم يعد نشطاً في الموارد البشرية"),
            Map.entry("ACCESS_ROLES_DELETED_PERMANENTLY", "حذف أدوار نهائياً"),
            Map.entry("ACCESS_ROLES_SIMPLIFIED", "تبسيط الأدوار"),
            Map.entry("ACCESS_V64_APPLIED", "تطبيق ترحيل الصلاحيات"),
            Map.entry("ADMIN_REVOKED", "سحب صلاحية مدير النظام"),
            Map.entry("ASSISTANT_ASKED", "سؤال للمساعد الذكي"),
            Map.entry("BOOTSTRAP_ADMIN_REFUSED", "رفض تسجيل أول مدير"),
            Map.entry("CERT_APPLIED", "تطبيق شهادة"),
            Map.entry("CERT_APPLY_FAILED", "فشل تطبيق شهادة"),
            Map.entry("CERT_APPROVED", "اعتماد شهادة"),
            Map.entry("CERT_CHECKED", "فحص شهادة"),
            Map.entry("CERT_DISCARDED", "إلغاء شهادة مرفوعة"),
            Map.entry("CERT_RESTORE_REQUESTED", "طلب استعادة الشهادة السابقة"),
            Map.entry("DB_MIGRATION_ABANDONED", "ترك عملية ترحيل قاعدة البيانات"),
            Map.entry("DB_MIGRATION_DUMP_UPLOADED", "رفع نسخة قاعدة بيانات للترحيل"),
            Map.entry("DB_MIGRATION_PREVIEWED", "معاينة ترحيل قاعدة البيانات"),
            Map.entry("DB_MIGRATION_RUN", "تنفيذ ترحيل قاعدة البيانات"),
            Map.entry("DB_MIGRATION_VALIDATED", "التحقق من نسخة الترحيل"),
            Map.entry("DIRECTORY_USER_CONNECTED", "ربط مستخدم من الدليل"),
            Map.entry("DIRECTORY_PEOPLE_REFRESHED", "تحديث بيانات المستخدمين من الدليل"),
            Map.entry("DUTY_PERMIT_ACTIVATED", "تفعيل تصريح مناوبة"),
            Map.entry("DUTY_PERMIT_ENDED", "إنهاء تصريح مناوبة"),
            Map.entry("DUTY_PERMIT_ISSUED", "إصدار تصريح مناوبة"),
            Map.entry("EMBEDDING_ORIGINS_CHANGED", "تعديل الأصول المسموح لها بتضمين النظام"),
            Map.entry("EMPLOYEE_NO_SET", "تعديل الرقم الوظيفي"),
            Map.entry("HIERARCHY_LEVEL_SKIPPED", "تجاوز مستوى في الهيكل"),
            Map.entry("HR_AFFILIATION_CHANGED", "تغير ارتباط وظيفي من الموارد البشرية"),
            Map.entry("HR_CONNECTION_TESTED", "اختبار الاتصال بالموارد البشرية"),
            Map.entry("HR_FIELDS_DISCOVERED", "قراءة أعمدة الموارد البشرية"),
            Map.entry("HR_LOCAL_UNITS_RETIRED", "إيقاف وحدات محلية بملف الوحدات"),
            Map.entry("HR_MAPPING_CHANGED", "تعديل تعيين أعمدة الموارد البشرية"),
            Map.entry("HR_MAPPING_PUBLISHED", "نشر تعيين أعمدة الموارد البشرية"),
            Map.entry("HR_PERSON_REFRESH_NOT_ACTIVE", "تحديث شخص: غير نشط في الموارد البشرية"),
            Map.entry("HR_PERSON_REFRESH_REFUSED", "رفض تحديث شخص من الموارد البشرية"),
            Map.entry("HR_SOURCE_CHANGED", "تعديل مصدر الموارد البشرية"),
            Map.entry("HR_SYNC_COMPLETED", "اكتمال مزامنة الموارد البشرية"),
            Map.entry("HR_SYNC_FAILED", "فشل مزامنة الموارد البشرية"),
            Map.entry("HR_SYNC_OVERRIDE_USED", "مزامنة بتجاوز معتمد"),
            Map.entry("HR_SYNC_REJECTED", "رفض نتيجة مزامنة الموارد البشرية"),
            Map.entry("HR_SYNC_REQUESTED", "طلب مزامنة الموارد البشرية"),
            Map.entry("HR_UNITS_ADOPTED", "ربط وحدات محلية بالموارد البشرية"),
            Map.entry("HR_UNITS_PREVIEWED", "معاينة وحدات الموارد البشرية"),
            Map.entry("IDENTITY_HR_MATCHED", "مطابقة الهوية مع الموارد البشرية"),
            Map.entry("IDENTITY_HR_MATCH_PENDING", "هوية بانتظار مطابقة الموارد البشرية"),
            Map.entry("IDENTITY_ORG_SOURCE_MISMATCH", "اختلاف الوحدة بين الدليل والموارد البشرية"),
            Map.entry("IDENTITY_PROVISIONED_FROM_DIRECTORY", "إنشاء حساب من الدليل"),
            Map.entry("IDENTITY_SOURCE_TRANSITION_DEFERRED", "تأجيل تحويل مصدر الهوية"),
            Map.entry("IDENTITY_UNIT_CHANGED", "تغير وحدة الشخص"),
            Map.entry("INITIAL_STATIONING_ACTIVATED", "تفعيل التمركز المبدئي"),
            Map.entry("INTEGRATION_ASSISTANT_CLEARED", "مسح إعدادات المساعد"),
            Map.entry("INTEGRATION_ASSISTANT_SAVED", "حفظ إعدادات المساعد"),
            Map.entry("INTEGRATION_DIRECTORY_CLEARED", "مسح إعدادات الدليل المؤسسي"),
            Map.entry("INTEGRATION_DIRECTORY_SAVED", "حفظ إعدادات الدليل المؤسسي"),
            Map.entry("INTEGRATION_ENV_IMPORTED", "استيراد ملف إعدادات"),
            Map.entry("INTEGRATION_ENV_PREVIEWED", "معاينة ملف إعدادات"),
            Map.entry("INTEGRATION_ENV_TESTED", "اختبار ملف إعدادات"),
            Map.entry("INTEGRATION_OIDC_CLEARED", "مسح إعدادات الدخول الآلي"),
            Map.entry("INTEGRATION_OIDC_SAVED", "حفظ إعدادات الدخول الآلي"),
            Map.entry("LEVEL_DELETED", "حذف مستوى"),
            Map.entry("LEVEL_SET", "تعديل مستوى"),
            Map.entry("LOCAL_METADATA_CHANGED", "تعديل بيانات محلية"),
            Map.entry("LOCAL_USER_CREATED", "إضافة مستخدم محلي"),
            Map.entry("ORACLE_UNIT_IMPORT_FILE_VALIDATED", "التحقق من ملف الوحدات"),
            Map.entry("ORACLE_UNIT_IMPORT_PREVIEWED", "معاينة استيراد الوحدات"),
            Map.entry("ORACLE_UNIT_IMPORT_PUBLISHED", "نشر استيراد الوحدات"),
            Map.entry("PERSON_PROFILE_CHANGED", "تعديل بيانات شخص"),
            Map.entry("PERSON_REINSTATED", "إعادة حساب"),
            Map.entry("PERSON_RETIRED", "إيقاف حساب"),
            Map.entry("POLICY_DRAFT_CREATED", "إنشاء مسودة سياسة"),
            Map.entry("POLICY_DRAFT_DISCARDED", "إلغاء مسودة سياسة"),
            Map.entry("POSITION_SEAT_CREATED", "إنشاء مقعد وظيفي"),
            Map.entry("POSITION_SEAT_DEACTIVATED", "إيقاف مقعد وظيفي"),
            Map.entry("PROVIDER_DEPARTMENT_ADDED", "إضافة جهة مزودة"),
            Map.entry("REQUESTS_DELETED", "حذف جميع الطلبات"),
            Map.entry("REQUEST_DELETED", "حذف طلب نهائياً"),
            Map.entry("REQUEST_INFO_ROUTED", "توجيه طلب للعلم"),
            Map.entry("REQUEST_TYPE_CREATED", "إنشاء نوع طلب"),
            Map.entry("REQUEST_TYPE_REMOVED", "حذف نوع طلب"),
            Map.entry("RESOURCE_UPDATED", "تعديل مورد"),
            Map.entry("RESPONSIBILITY_CREATED", "إنشاء مسؤولية"),
            Map.entry("RESPONSIBILITY_RULE_REMOVED", "حذف قاعدة مسؤولية"),
            Map.entry("RESPONSIBILITY_RULE_SET", "تعديل قاعدة مسؤولية"),
            Map.entry("RESTATIONING_DRAFT_DELETED", "حذف مسودة طلب تمركز"),
            Map.entry("RESTATIONING_FYI_DISTRIBUTED", "توزيع نسخ للعلم"),
            Map.entry("RESTATIONING_REQUEST_DELETED", "حذف طلب تمركز نهائياً"),
            Map.entry("SIGN_IN_NOTES_SAVED", "حفظ ملاحظات شاشة الدخول"),
            Map.entry("SITE_DELETION_REFUSED", "رفض حذف موقع"),
            Map.entry("SITE_DELETION_REQUESTED", "طلب حذف موقع"),
            Map.entry("SITE_REGISTERED", "تسجيل موقع"),
            Map.entry("SITE_SETUP_ACCESS_SAVED", "حفظ صلاحيات تحديد المواقع"),
            Map.entry("SITE_SETUP_BOOTSTRAPPED", "تهيئة موقع مع تمركزه"),
            Map.entry("SITE_SYMBOL_SET", "تعيين رمز موقع"),
            Map.entry("STATIONING_DATA_ERASED", "مسح بيانات التمركز"),
            Map.entry("STATIONING_ROUTE_DRAFT_SAVED", "حفظ مسودة مسار الاعتماد"),
            Map.entry("STATIONING_ROUTE_PUBLISHED", "نشر مسار الاعتماد"),
            Map.entry("SUPPORT_CASE_OPENED", "فتح حالة دعم"),
            Map.entry("SUPPORT_SEAT_ENDED", "إنهاء مقعد دعم"),
            Map.entry("SUPPORT_SEAT_GRANTED", "منح مقعد دعم"),
            Map.entry("SYSTEM_REQUEST_HEALTH_READ", "عرض طلب في إدارة الطلبات"),
            Map.entry("SYSTEM_REQUEST_HEALTH_SEARCHED", "بحث في إدارة الطلبات"),
            Map.entry("TASK_ASSIGNED_BY_ACCESS_MANAGER", "إسناد مهمة من مدير الصلاحيات"),
            Map.entry("TASK_DIRECTED", "توجيه خطوة طلب إلى جهة أخرى"),
            Map.entry("TASK_RELEASED_ON_APPOINTMENT", "وصول مهمة منتظرة إلى من عُيّن في صفتها"),
            Map.entry("UNITS_DELETED", "حذف وحدات نهائياً"),
            Map.entry("UNIT_CREATED", "إضافة وحدة"),
            Map.entry("MAIN_UNIT_DECLARED", "تحديد وحدة رئيسية"),
            Map.entry("PERSON_ACCESS_ENABLED", "تفعيل الحساب"),
            Map.entry("PERSON_ACCESS_DISABLED", "إيقاف الحساب"),
            Map.entry("PROVIDER_UNIT_ADDED", "إضافة إدارة مزودة للوحدة"),
            Map.entry("PROVIDER_UNIT_REMOVED", "إزالة إدارة مزودة من الوحدة"),
            Map.entry("POLICY_RESTORED", "استعادة إصدار سابق من سياسة الصلاحيات"),
            Map.entry("DEVELOPER_GRANTED", "تعيين مطور النظام"),
            Map.entry("ADMIN_GRANTED", "تعيين مدير نظام"),
            Map.entry("SITE_MARKER_SET", "تحديد مكان علامة الموقع"),
            Map.entry("SITE_MARKER_MOVED", "نقل علامة الموقع"),
            Map.entry("SITE_SYMBOL_CLEARED", "إزالة رمز الموقع"),
            Map.entry("UNIT_SYMBOL_CATALOG_ENABLED", "تفعيل رمز من رموز الوحدات"),
            Map.entry("UNIT_SYMBOL_CATALOG_DISABLED", "إيقاف رمز من رموز الوحدات"),
            Map.entry("ACCESS_REQUEST_RESUBMITTED", "إعادة إرسال طلب الصلاحية"),
            Map.entry("APPROVAL_DOCUMENT_SIGNED", "توقيع وثيقة الاعتماد"),
            Map.entry("APPROVAL_SIGNING_REFUSED", "رفض توقيع وثيقة الاعتماد"),
            Map.entry("TASK_REJECTED_ROUTED", "رفض مرحلة ومتابعة المسار"),
            Map.entry("IDENTITY_ISSUE_DISMISSED", "إغلاق حساب بانتظار الربط دون ربطه"),
            Map.entry("IDENTITY_LINKED_BY_ADMINISTRATOR", "ربط حساب بالشخص من مدير النظام"),
            Map.entry("RESTATIONING_APPROVER_EDITED", "تعديل المعتمد على طلب التمركز"),
            Map.entry("HR_PERSON_DEPARTED", "مغادرة شخص حسب الموارد البشرية"),
            Map.entry("MAIN_UNIT_FROM_DIRECTORY", "معرفة وحدة رئيسية من بيانات الدخول"),
            Map.entry("MAIN_UNIT_WITHDRAWN", "إلغاء تحديد وحدة رئيسية"),
            Map.entry("UNIT_GRANT_ADDED", "إضافة صلاحية للوحدة"),
            Map.entry("UNIT_GRANT_ENDED", "إنهاء صلاحية للوحدة"),
            Map.entry("UNIT_MEMBER_ADDED", "إضافة عضو إلى وحدة"),
            Map.entry("UNIT_MEMBER_ENDED", "إنهاء عضوية في وحدة"),
            Map.entry("UNIT_OPS_ROUTES_SAVED", "حفظ مسارات عمليات الوحدات"),
            Map.entry("UNIT_RETIRED", "إيقاف وحدة"),
            Map.entry("FILE_READING_FILE_ADDED", "إضافة ملف للقراءة"),
            Map.entry("FILE_READING_STARTED", "قراءة ملفات بالذكاء الاصطناعي"),
            Map.entry("FILE_READING_SAVED", "تسجيل موقع من ملف"),
            Map.entry("FILE_READING_DELETED", "حذف قراءة ملفات"),
            Map.entry("FILE_READING_FILE_DOWNLOADED", "تنزيل ملف مرجعي"),
            Map.entry("UNIT_ATTACHED", "إلحاق وحدة بجهة"),
            Map.entry("UNIT_ATTACHMENT_CHANGED", "تعديل إلحاق وحدة"),
            Map.entry("UNIT_ATTACHMENT_ENDED", "إنهاء إلحاق وحدة"),
            Map.entry("LAND_PART_GIVEN", "تخصيص جزء من منطقة"),
            Map.entry("LAND_PART_ENDED", "إنهاء تخصيص جزء"),
            Map.entry("LAND_PART_GAP_CHANGED", "تغيير المسافة بين الأجزاء"),
            Map.entry("UNIT_SEAT_RELEASED", "تحرير مقعد في وحدة"),
            Map.entry("UNIT_SYMBOL_ASSIGNED", "تعيين رمز وحدة"),
            Map.entry("UNIT_SYMBOL_CATALOG_ADDED", "إضافة رمز إلى الكتالوج"),
            Map.entry("UNIT_SYMBOL_REMOVED", "إزالة رمز وحدة"),
            Map.entry("UNIT_UPDATED", "تعديل وحدة"),
            Map.entry("UPDATE_APPROVED", "اعتماد تحديث"),
            Map.entry("UPDATE_RECEIVED", "استلام تحديث"),
            Map.entry("UPDATE_ROLLBACK_REQUESTED", "طلب الرجوع عن تحديث"));

    /** Words of the actions built at run time (a state or an action appended to a prefix). */
    private static final Map<String, String> WORDS = Map.ofEntries(
            Map.entry("APPLIED", "طُبّق"), Map.entry("APPLIED_INACTIVE", "طُبّق دون تفعيل"), Map.entry("FAILED", "فشل"),
            Map.entry("DONE", "اكتمل"), Map.entry("DONE_RESTART_REQUIRED", "اكتمل ويحتاج إعادة تشغيل"), Map.entry("ROLLED_BACK", "أُرجع"),
            Map.entry("VERIFIED", "تُحقّق منه"), Map.entry("REJECTED", "رُفض"), Map.entry("ASSIGN", "إسناد"), Map.entry("CLAIM", "استلام"),
            Map.entry("CLOSE", "إغلاق"), Map.entry("REOPEN", "إعادة فتح"), Map.entry("REPLY", "رد"), Map.entry("RESOLVE", "حل"),
            Map.entry("PRIORITY", "تغيير الأولوية"), Map.entry("NOTE", "ملاحظة داخلية"), Map.entry("RETRI", "أُعيدت محاولته"),
            Map.entry("DISCARD", "أُهمل"), Map.entry("PRE_ACTIVATION_CANCELLATION", "إلغاء قبل التفعيل"),
            Map.entry("BEFORE_START_CANCELLATION", "إلغاء قبل البدء"), Map.entry("EARLY_RETURN", "عودة مبكرة"));

    /** An action in Arabic: its label, a prefix and its word for one built at run time, or a plain «إجراء في النظام». */
    public static String label(String action) {
        if (action == null) {
            return "";
        }
        String known = LABELS.getOrDefault(action, MORE.get(action));
        if (known != null) {
            return known;
        }
        for (String[] p : new String[][] { { "CERT_", "الشهادة: " }, { "UPDATE_", "التحديث: " }, { "SUPPORT_CASE_", "حالة دعم: " },
                { "STATIONING_EVENT_", "حدث تمركز: " }, { "HR_SYNC_", "مزامنة الموارد البشرية: " } }) {
            if (action.startsWith(p[0])) {
                String rest = action.substring(p[0].length());
                String word = WORDS.get(rest.endsWith("ED") && p[0].equals("STATIONING_EVENT_") ? rest.substring(0, rest.length() - 2) : rest);
                return p[1] + (word == null ? "إجراء" : word);
            }
        }
        if (action.startsWith("RESTATIONING_") && (action.endsWith("_APPROVED") || action.endsWith("_REJECTED"))) {
            String kind = action.substring("RESTATIONING_".length(), action.lastIndexOf('_'));
            String word = WORDS.get(kind);
            if (word != null) {
                return (action.endsWith("_APPROVED") ? "اعتماد " : "رفض ") + word;
            }
        }
        return "إجراء في النظام";
    }
}
