import type { HelpHit } from '../api/client';

/** The guides by what a person is doing (owner, 28 Dec 2026; ADR-141), from the screen each one explains; the order is of a first reading. */
export const TOPICS: { title: string; screens: string[]; names: string[] }[] = [
  { title: 'البداية', screens: ['home'], names: ['overview', 'sign-in', 'home', 'notifications', 'desktop-notifications'] },
  { title: 'طلبات التمركز', screens: ['restationing', 'newRequest', 'requests', 'review'], names: [] },
  { title: 'المواقع والخريطة', screens: ['siteSetup', 'stationing', 'posture'], names: ['occupied-ground'] },
  { title: 'الوحدات والتقارير', screens: ['org', 'calendar', 'audit'], names: [] },
  { title: 'الصلاحيات', screens: ['permissions', 'requestAccess', 'accessInbox'], names: ['roles'] },
  { title: 'إعدادات النظام', screens: ['settings', 'forms', 'workflow', 'requestHealth', 'stationingPolicy'], names: [] },
  { title: 'الدعم والمساعد', screens: ['support', 'supportConsole'], names: ['assistant'] },
];
const TROUBLE = 'عند ظهور مشكلة';
const OTHER = 'شروح أخرى';
const nameOf = (h: HelpHit) => h.resource.split('/').pop() ?? '';

export function byTopic(docs: HelpHit[], screen?: string | null): { title: string; docs: HelpHit[] }[] {
  const out = new Map<string, HelpHit[]>(['هذه الشاشة', ...TOPICS.map((t) => t.title), TROUBLE, OTHER].map((t) => [t, []]));
  for (const d of docs) {
    const at = screen && d.screen === screen ? 'هذه الشاشة'
      : d.type === 'troubleshooting' ? TROUBLE
        : (TOPICS.find((t) => t.names.includes(nameOf(d))) ?? TOPICS.find((t) => d.screen && t.screens.includes(d.screen)))?.title ?? OTHER;
    out.get(at)!.push(d);
  }
  for (const t of TOPICS) out.get(t.title)!.sort((a, b) => rank(t.names, a) - rank(t.names, b));
  return [...out].filter(([, l]) => l.length).map(([title, l]) => ({ title, docs: l }));
}
const rank = (names: string[], d: HelpHit) => (names.includes(nameOf(d)) ? names.indexOf(nameOf(d)) : names.length);
