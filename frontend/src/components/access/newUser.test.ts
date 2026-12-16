import { describe, expect, it } from 'vitest';
import type { NewUserLogin, NewUserPerson, NewUserRole } from '../../api/client';
import { addedText, loginNote, missing, needsSure, sentence, shownName, type Who } from './newUser';

const role = (x: Partial<NewUserRole> = {}): NewUserRole => ({ code: 'STATIONING_REQUESTER', name: 'مقدم الطلب', does: null, first: true, needsUnit: true, needsReason: false, lock: null, ...x });
const admin = role({ code: 'SYSTEM_ADMIN', name: 'مدير النظام', needsUnit: false, needsReason: true });
const login = (directory: NewUserLogin['directory'] = 'UNKNOWN'): Who => ({ kind: 'LOGIN', login: { userId: 'u.new', directory }, name: '' });
const person: Who = { kind: 'PERSON', person: { personId: '1', displayName: 'سالم', employeeNo: '1', userId: 'salem', unitName: null, userOf: null, roles: null, signedIn: true, lock: null } as NewUserPerson };
const form = { who: login() as Who | null, role: role() as NewUserRole | null, chosen: true, unit: { name: 'وحدة' } as unknown, reason: '', sure: false };

describe('«إضافة مستخدم» says what is still missing (ADR-133)', () => {
  it('asks who, then what, then where', () => {
    expect(missing({ ...form, who: null })).toContain('ابحث');
    expect(missing({ ...form, chosen: false })).toContain('اختر ما سيعمله');
    expect(missing({ ...form, unit: null })).toBe('اختر الوحدة.');
    expect(missing(form)).toBeNull();
  });
  it('an administrator needs no unit but a reason, and a confirmed User ID where nobody could be asked', () => {
    const f = { ...form, role: admin, unit: null };
    expect(missing(f)).toBe('اكتب سبب المنح.');
    expect(missing({ ...f, reason: 'مدير ثانٍ' })).toBe('أكّد رقم المستخدم.');
    expect(missing({ ...f, reason: 'مدير ثانٍ', sure: true })).toBeNull();
    expect(missing({ ...f, reason: 'مدير ثانٍ', who: person })).toBeNull();
    expect(needsSure(login('FOUND'), admin)).toBe(false);
    expect(needsSure(login(), role())).toBe(false);
  });
  it('a role this manager may not give says why', () => {
    expect(missing({ ...form, role: role({ lock: 'يمنحها مدير نظام فقط' }) })).toBe('يمنحها مدير نظام فقط');
  });
});

describe('what saving does, in words', () => {
  it('names the person, the role and the place', () => {
    expect(sentence(person, role(), { name: 'أ' }, true)).toBe('يُضاف «سالم» بصلاحية «مقدم الطلب» في «أ» وجميع الوحدات التابعة لها.');
    expect(sentence(person, role(), { name: 'أ' }, false)).toContain('وحدها');
    expect(sentence(login(), admin, null, true)).toBe('يُضاف «u.new» بصلاحية «مدير النظام» في النظام كله.');
    expect(sentence(person, null, { name: 'أ' }, true)).toContain('بلا صلاحية');
  });
  it('says when the directory has no such account', () => {
    expect(loginNote({ userId: 'x', directory: 'NOT_FOUND' }).warn).toBe(true);
    expect(loginNote({ userId: 'x', directory: 'UNKNOWN' }).warn).toBe(false);
  });
  it('tells an addition without a role from one with it', () => {
    expect(addedText({ displayName: 'س', roleCode: null } as never)).toContain('حدد صلاحياته');
    expect(addedText({ displayName: 'س', roleCode: 'X', roleName: 'ص' } as never)).toBe('تمت إضافة «س» بصلاحية «ص» ✓');
  });
  it('a login used as a name stays empty until the first sign-in', () => {
    expect(shownName({ withoutHr: true, displayName: 'u.new', username: 'U.New' })).toBe('');
    expect(shownName({ withoutHr: true, displayName: 'سالم', username: 'u.new' })).toBe('سالم');
    expect(shownName({ withoutHr: false, displayName: 'u.new', username: 'u.new' })).toBe('u.new');
  });
});
