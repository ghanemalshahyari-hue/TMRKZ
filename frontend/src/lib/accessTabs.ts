import type { Permission } from '../api/types';
import { restriction } from './navigation';

/** The parts of «طلبات الصلاحيات» (ADR-141), each for whoever has it; nothing here grants anything. */
export type AccessTab = 'waiting' | 'following' | 'mine' | 'all';

export function accessTabs(can: (p: Permission) => boolean): AccessTab[] {
  const out: AccessTab[] = [];
  if (can('REVIEW')) out.push('waiting', 'following');
  if (!restriction('requestAccess', can, false)) out.push('mine');
  if (can('REVIEW') && can('MANAGE_ACCESS')) out.push('all');
  return out.length ? out : ['mine'];
}

/** The tab an address asks for: the older addresses keep opening what they always opened. */
export function tabOfHash(hash: string): AccessTab | null {
  const [view, search] = hash.replace(/^#/, '').split('?');
  const asked = new URLSearchParams(search ?? '').get('tab');
  if (asked === 'waiting' || asked === 'following' || asked === 'mine' || asked === 'all') return asked;
  if (view.startsWith('requestAccess')) return 'mine';
  if (view.startsWith('allRequests')) return 'all';
  return view.startsWith('accessInbox') ? 'waiting' : null;
}
