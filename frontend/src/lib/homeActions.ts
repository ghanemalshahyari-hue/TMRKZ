import type { Permission } from '../api/types';
import { newRequestHref, restriction } from './navigation';

/** What a person may start from «الرئيسية»: only pages that open for them (the same rule as the bar), the most needed first. */
export type HomeAction = { id: string; label: string; hint: string; icon: string; href: string };

export function homeActions(can: (p: Permission) => boolean, summaryOnly: boolean): HomeAction[] {
  const open = (v: Parameters<typeof restriction>[0]) => !restriction(v, can, summaryOnly);
  const out: HomeAction[] = [];
  const add = (when: boolean, id: string, label: string, hint: string, icon: string, href: string) => {
    if (when) out.push({ id, label, hint, icon, href });
  };
  add(open('review'), 'approvals', 'الاعتمادات', 'الطلبات التي تنتظر قرارك', 'shield', '#review');
  add(open('permissions'), 'people', 'المستخدمون والصلاحيات', 'إضافة مستخدم ومنح الصلاحيات', 'user-plus', '#permissions');
  add(open('newRequest') || can('CREATE_RESTATIONING'), 'new', 'طلب جديد', 'تقديم طلب لوحدتك', 'plus', newRequestHref());
  add(open('posture'), 'posture', 'الموقف العملياتي', 'الوحدات ومواقعها على الخريطة', 'map', '#posture');
  add(open('restationing'), 'requests', 'متابعة الطلبات', 'كل الطلبات ضمن نطاقك ومراحلها', 'file', '#restationing?filter=all');
  add(open('stationing') && (can('VIEW') || can('MANAGE_FACILITIES')), 'sites', 'المواقع', 'المواقع المسجلة وحدودها', 'pin', '#stationing');
  add(open('settings'), 'settings', 'إعدادات النظام', 'الربط والدخول والصيانة', 'filter', '#settings');
  add(open('audit'), 'audit', 'سجل الإجراءات', 'من فعل ماذا ومتى', 'clock', '#audit');
  // requests sent «للعلم» are listed there, below the person's own permissions
  add(can('VIEW_SUMMARY') && !can('VIEW'), 'fyi', 'طلبات وصلتك للعلم', 'للاطلاع فقط', 'file', '#requestAccess');
  add(open('requestAccess') && !can('CONFIGURE'), 'access', 'طلب صلاحية', 'إن احتاج عملك أكثر مما لديك', 'shield', '#requestAccess');
  return out;
}
