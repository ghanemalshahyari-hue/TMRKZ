import type {
  ChangePolicy,
  FieldKind,
  OrgFrom,
  Permission,
  ReasonCode,
  RequestKind,
  RequestStatus,
  Scope,
  TaskState,
} from '../api/types';

export const STATUS: Record<RequestStatus, [string, string]> = {
  DRAFT: ['مسودة', ''],
  SUBMITTED: ['قيد المراجعة', 'orange'],
  RETURNED: ['معاد للتصحيح', 'orange'],
  APPROVED: ['معتمد — بانتظار الإنجاز الإداري', 'green'],
  REJECTED: ['مرفوض نهائياً', 'red'],
  CLOSED: ['مغلق', 'blue'],
};

export const PERMISSIONS: Permission[] = [
  'VIEW',
  'VIEW_SUMMARY',
  'CREATE',
  'EDIT',
  'REVIEW',
  'APPROVE',
  'EXPORT',
  'EXECUTE',
  'MANAGE_FACILITIES',
  'MANAGE_ACCESS',
  'CONFIGURE',
  'AUDIT',
  'VIEW_SOURCE_IDENTIFIERS',
  'CLOSE',
  'CORRECT_STATIONING',
  'MANAGE_SITE_LINKS',
  'REPLAY_STATIONING_EVENTS',
  'CREATE_RESTATIONING',
  'REQUEST_SITE_REGISTRATION',
  'DECIDE_UNIT_OPERATIONS',
  'FINAL_APPROVE_STATIONING',
  'VIEW_OPERATIONAL_POSTURE',
  'APPROVE_HIERARCHY',
];
export const PERMISSION_NAMES: Record<Permission, string> = {
  VIEW: 'عرض',
  VIEW_SUMMARY: 'عرض مختصر',
  CREATE: 'إنشاء',
  EDIT: 'تعديل',
  REVIEW: 'مراجعة',
  APPROVE: 'اعتماد نهائي',
  EXPORT: 'تصدير',
  EXECUTE: 'تنفيذ واستلام',
  MANAGE_FACILITIES: 'إدارة المرافق',
  MANAGE_ACCESS: 'إدارة الصلاحيات',
  CONFIGURE: 'تهيئة',
  AUDIT: 'تدقيق',
  VIEW_SOURCE_IDENTIFIERS: 'معرفات المصدر',
  CLOSE: 'الإنجاز الإداري والإغلاق',
  CORRECT_STATIONING: 'تصحيح التمركز',
  MANAGE_SITE_LINKS: 'إدارة روابط المواقع',
  REPLAY_STATIONING_EVENTS: 'إعادة إرسال أحداث التمركز',
  CREATE_RESTATIONING: 'طلب إعادة التمركز ومناطق الانتشار',
  REQUEST_SITE_REGISTRATION: 'طلب اعتماد موقع',
  DECIDE_UNIT_OPERATIONS: 'اعتماد عمليات الوحدة',
  FINAL_APPROVE_STATIONING: 'اعتماد نهائي',
  APPROVE_HIERARCHY: 'اعتماد مستوى في السلسلة الهرمية',
  VIEW_OPERATIONAL_POSTURE: 'متابعة الموقف العملياتي',
};

/** The Arabic name of an action, or its code when it is not one of today's (an action removed by ADR-078, in a version's history). */
export const permissionName = (p: string): string => (PERMISSION_NAMES as Record<string, string>)[p] ?? p;

export const SCOPES: [Scope, string][] = [
  ['ALL', 'جميع البيانات'],
  ['ORGANIZATION', 'حسب الجهة'],
  ['SITE', 'حسب الموقع'],
  ['ORGANIZATION_AND_SITE', 'الجهة والموقع'],
];

export const TASK_STATE: Record<TaskState, string> = {
  PENDING: '',
  OPEN: 'مفتوحة',
  APPROVED: 'موافقة',
  RETURNED: 'إرجاع',
  REJECTED: 'رفض',
  CLOSED_BY_POLICY: 'أغلقت وفق السياسة',
  CANCELLED: 'ملغاة',
};

export const KIND_ICON: Record<RequestKind, string> = {
  ACCESS: 'shield',
  NEW_RESERVATION: 'building',
  EXTENSION: 'clock',
  MODIFICATION: 'building',
  CANCELLATION: 'close',
  EVACUATION: 'building',
  RELOCATION: 'map',
};

export const REASON_CODES: [ReasonCode, string][] = [
  ['INCOMPLETE_DATA', 'بيانات غير مكتملة'],
  ['PERIOD_CONFLICT', 'تعارض في الفترة'],
  ['WRONG_FACILITY', 'المرفق غير مناسب'],
  ['MISSING_ATTACHMENT', 'مرفق ناقص'],
  ['OTHER', 'سبب آخر'],
];

export const CHANGE_POLICIES: [ChangePolicy, string][] = [
  ['DESCRIPTIVE', 'وصفي'],
  ['RESTART_STAGES', 'يعيد المراحل المتأثرة'],
  ['FULL_REAPPROVAL', 'يعيد الاعتماد كاملاً'],
];

export const ORG_FROM: [OrgFrom, string][] = [
  ['RESOURCE_ORG', 'جهة المرفق'],
  ['REQUEST_ORG', 'الجهة الطالبة'],
  ['ANY', 'أي جهة ضمن النطاق'],
];

export const FIELD_KINDS: [FieldKind, string][] = [
  ['text', 'نص'],
  ['textarea', 'نص طويل'],
  ['number', 'رقم'],
  ['date', 'تاريخ'],
  ['select', 'قائمة'],
  ['files', 'مرفقات'],
];

export const RESERVATION_STATUS: Record<string, [string, string]> = {
  ACTIVE: ['معتمد', 'green'],
  CANCELLED: ['ملغى', 'red'],
  RELEASED: ['مُخلى', 'blue'],
};

export const INTEGRATION_STATUS: Record<string, [string, string]> = {
  NOT_CONNECTED: ['غير مربوط', 'orange'],
  FILE_IMPORT: ['استيراد ملف', 'blue'],
  BUILT_IN: ['مدمج', 'green'],
  CONFIGURED: ['مهيأ — لم يُختبر بنجاح', 'orange'],
  CONNECTED: ['مربوط ومُزامَن', 'green'],
};

export const SIGNATURE_DISCLAIMER = 'توثيق داخلي — ليس توقيعاً رقمياً بشهادة';

/** What an audit line is about, in Arabic (owner, 30 Nov 2026: no English on the screens); an unknown kind reads «سجل». */
export const ENTITY_NAMES: Record<string, string> = {
  ACCESS_OFFER: 'عرض الصلاحيات', ACCESS_REQUEST: 'طلب صلاحية', ASSISTANT: 'المساعد الذكي', CERTIFICATE: 'شهادة', DB_MIGRATION: 'ترحيل قاعدة البيانات',
  DELEGATION: 'تفويض', EXPORT: 'تصدير', FORM: 'استمارة', HR_MAPPING: 'تعيين أعمدة الموارد البشرية', HR_SNAPSHOT: 'لقطة الموارد البشرية',
  HR_SOURCE: 'مصدر الموارد البشرية', HR_SYNC_RUN: 'مزامنة الموارد البشرية', IDENTITY: 'الهوية', INTEGRATION: 'تكامل', MAP: 'الخريطة',
  MAP_IMPORT: 'استيراد خريطة', MAP_PACKAGE: 'حزمة خرائط', MEMBERSHIP: 'صلاحية', ORACLE_UNIT_IMPORT: 'استيراد الوحدات', ORGANIZATION: 'وحدة',
  ORG_STATIONING: 'تمركز وحدة', PERSON: 'شخص', PLACEMENT_RULE: 'قاعدة توزيع', POLICY: 'سياسة', POSITION_SEAT: 'مقعد وظيفي', REQUEST: 'طلب',
  REQUEST_TYPE: 'نوع طلب', RESOURCE: 'مورد', RESPONSIBILITY: 'مسؤولية', RESTATIONING_REQUEST: 'طلب تمركز', ROLE: 'دور', SETTINGS: 'الإعدادات',
  SITE: 'موقع', SITE_LINK: 'ربط موقع', STATIONING_POLICY: 'سياسة التمركز', STATIONING_ROUTE: 'مسار الاعتماد', SUPPORT_CASE: 'حالة دعم',
  SYSTEM: 'النظام', UNIT_SYMBOL_CATALOG: 'رموز الوحدات', UPDATE: 'تحديث', WORKFLOW: 'مسار عمل',
};
export const entityName = (code: string | null | undefined): string => (code ? ENTITY_NAMES[code] ?? 'سجل' : '');

/** File types the attachments accept, by the name people know them by. */
const FILE_TYPES: Record<string, string> = {
  'application/pdf': 'PDF', 'image/png': 'صورة PNG', 'image/jpeg': 'صورة JPEG', 'text/plain': 'نص',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document': 'مستند Word',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet': 'جدول Excel',
};
export const fileTypeName = (mime: string): string => FILE_TYPES[mime] ?? mime;

/** A time zone by its Arabic name where one is known. */
export const timeZoneName = (tz: string): string => ({ 'Asia/Dubai': 'توقيت الإمارات (غرينتش +4)', 'Asia/Muscat': 'توقيت عُمان (غرينتش +4)', UTC: 'التوقيت العالمي' } as Record<string, string>)[tz] ?? tz;
