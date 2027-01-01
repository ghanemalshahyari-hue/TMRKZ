import { afterEach, describe, expect, it, vi } from 'vitest';
import { api, ApiError, parseApiError } from './client';
import { parseOrgCsv } from '../lib/csv';
import { accountAction } from '../components/access/adminText';

describe('API error parsing', () => {
  it('keeps the stable machine code and the Arabic message from the server', () => {
    const e = parseApiError(409, JSON.stringify({ code: 'RESERVATION_CONFLICT', message: 'المرفق محجوز خلال الفترة', traceId: 't-1', details: { resourceId: 'r1' } }));
    expect(e).toBeInstanceOf(ApiError);
    expect(e.code).toBe('RESERVATION_CONFLICT');
    expect(e.status).toBe(409);
    expect(e.message).toBe('المرفق محجوز خلال الفترة');
    expect(e.traceId).toBe('t-1');
    expect(e.details).toEqual({ resourceId: 'r1' });
  });

  it('falls back to a status-derived code for non-JSON proxy errors', () => {
    const e = parseApiError(502, '<html>Bad gateway</html>');
    expect(e.code).toBe('HTTP_502');
    expect(e.message.length).toBeGreaterThan(0);
  });

  it('maps a bare 401 to UNAUTHENTICATED with an Arabic message', () => {
    const e = parseApiError(401, '');
    expect(e.code).toBe('UNAUTHENTICATED');
    expect(e.message).toContain('الدخول');
  });

  it('uses a fallback message when the server omits one', () => {
    const e = parseApiError(403, JSON.stringify({ code: 'FORBIDDEN' }));
    expect(e.code).toBe('FORBIDDEN');
    expect(e.message).toContain('صلاحيات');
  });
});

describe('org structure CSV parsing', () => {
  it('skips the header and maps empty parents to null', () => {
    expect(parseOrgCsv('code,name,parentCode\nORG,المؤسسة,\nGA,الإدارة العامة,ORG\n')).toEqual([
      { code: 'ORG', name: 'المؤسسة', parentCode: null },
      { code: 'GA', name: 'الإدارة العامة', parentCode: 'ORG' },
    ]);
  });
});

describe('while permissions are being applied (ADR-175)', () => {
  const answer = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
  const pending = () => answer(503, { code: 'AUTHZ_SYNC_PENDING', message: 'أعد المحاولة بعد لحظات' });
  /** Answers the operation itself; a 503 also makes the application look whether the server is there, which is not counted. */
  const server = (reply: (n: number) => Response) => {
    let n = 0;
    vi.stubGlobal('fetch', async (url: string) => (String(url).includes('self-approval') ? reply(++n) : answer(200, {})));
    return () => n;
  };
  afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers(); });

  it('asks a read again by itself', async () => {
    vi.useFakeTimers();
    const asked = server((n) => (n === 1 ? pending() : answer(200, [])));
    const r = api.selfApprovals();
    await vi.runAllTimersAsync();
    expect(await r).toEqual([]);
    expect(asked()).toBe(2);
  });

  it('never repeats a write', async () => {
    const asked = server(pending);
    await expect(api.removeSelfApproval('u')).rejects.toBeInstanceOf(ApiError);
    expect(asked()).toBe(1);
  });
});

it('the account record never shows a code', () => {
  expect(accountAction('SOMETHING_NEW', 'تعديل الحساب')).toBe('تعديل الحساب');
  expect(accountAction('SOMETHING_NEW')).not.toMatch(/[A-Z]/);
});
