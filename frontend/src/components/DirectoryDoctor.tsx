import { useEffect, useState } from 'react';
import { ApiError, api, type DirectoryProbe } from '../api/client';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import { StepUpNotice, takeResume } from './StepUpNotice';

const REASON: Record<string, [string, string]> = {
  OK: ['سليم', 'green'],
  UNREACHABLE: ['لا يرد', 'orange'],
  NO_TLS: ['بلا تأمين', 'red'],
  EXPIRED: ['شهادة منتهية', 'red'],
  UNTRUSTED: ['جهة غير موثوقة', 'red'],
  NAME_MISMATCH: ['اسم مختلف', 'red'],
  OTHER: ['مرفوض', 'red'],
};
const WHY = { DIRECTORY: 'الوثوق بالجهة المصدرة لشهادة الدليل بعد «فحص الاتصال المؤمَّن»', ASSISTANT: 'الوثوق بالجهة المصدرة لشهادة خادم النموذج بعد «اختبار الاتصال»' };

/**
 * «تعذر تأمين الاتصال» explained and repaired in one place (owner, 29 Dec 2026; ADR-144): every server behind the directory's
 * name is tried, the reason of each refusal is said, and an issuer nobody trusted yet is trusted after the person has read which
 * certificate it is. The trust goes through the ordinary check and application of «الشهادات»: tested live, audited, restorable.
 *
 * With `model` (ADR-174) the same for the model server of «المساعد الذكي»: it looks by itself when it appears, after a test of the
 * connection was refused for the certificate.
 */
export function DirectoryDoctor({ onRepaired, model }: { onRepaired: () => void; model?: string }) {
  const target = model === undefined ? 'DIRECTORY' : 'ASSISTANT';
  const resume = model === undefined ? 'directory-trust:' : 'assistant-trust:';
  const look = () => (model === undefined ? api.probeDirectory() : api.probeAssistant(model));
  const app = useApp();
  const [probe, setProbe] = useState<DirectoryProbe | null>(null);
  const [busy, setBusy] = useState('');
  const [sure, setSure] = useState(false);
  const [error, setError] = useState('');
  const [waiting, setWaiting] = useState<string | null>(null);

  const work = async (say: string, job: () => Promise<void>) => {
    setBusy(say);
    setError('');
    try {
      await job();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy('');
    }
  };
  const run = () => work('جارٍ الفحص…', async () => (setSure(false), setProbe(await look())));
  const apply = async (id: string) => {
    try {
      const s = await api.applyCertificates(id, WHY[target]);
      setWaiting(null);
      if (s.state !== 'APPLIED') throw new Error(s.message ?? 'لم يُطبَّق.');
      app.toast('أُضيفت الشهادة إلى قائمة الثقة وسرت فوراً ✓');
      setSure(false);
      setProbe(await look());
      onRepaired();
    } catch (e) {
      if (e instanceof ApiError && e.code === 'REAUTHENTICATION_REQUIRED') setWaiting(id);
      else throw e;
    }
  };
  const trust = () =>
    work('جارٍ التحقق والتطبيق…', async () => {
      const s = await api.checkCertificates({ target, mode: 'ADD', files: [{ name: 'server.pem', contentBase64: btoa(probe!.offer!.pem) }], fromInventory: [] });
      const bad = s.checks.find((c) => c.status === 'FAIL');
      if (bad) throw new Error(bad.message);
      await apply(s.id);
    });
  // the identity provider sent the person back: the same trust is applied now
  useEffect(() => {
    const id = takeResume(resume);
    if (id) void work('جارٍ التطبيق…', () => apply(id));
    else if (model !== undefined) void run();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return (
    <div className="int-test" data-testid={model === undefined ? 'directory-doctor' : 'assistant-doctor'}>
      {model === undefined ? <div className="flex spread" style={{ flexWrap: 'wrap', gap: 8 }}>
        <span>
          <b>فحص الاتصال المؤمَّن بالدليل</b>
          <small className="muted" style={{ display: 'block' }}>استخدمه إذا ظهرت عند الدخول رسالة «تعذر تأمين الاتصال». يفحص الإعدادات السارية الآن، ولا يرسل أي كلمة مرور.</small>
        </span>
        <button type="button" className="button primary" disabled={!!busy} onClick={run} data-testid="directory-probe">{busy || 'فحص الاتصال المؤمَّن'}</button>
      </div> : <b>{busy || 'شهادة خادم النموذج'}</b>}
      {error && <div className="note red" role="alert" data-testid="directory-probe-error">{error}</div>}
      {probe && (
        <div data-testid="directory-probe-result" data-ok={probe.ok}>
          <div className={'note ' + (probe.ok ? '' : 'red')} style={{ margin: '8px 0' }}>{probe.message}</div>
          {probe.addresses.length > 0 && (
            <ul className="micro" style={{ listStyle: 'none', padding: 0, margin: 0, display: 'grid', gap: 6 }}>
              {probe.addresses.map((a) => (
                <li key={a.address} data-reason={a.reason}>
                  <span className={'pill ' + REASON[a.reason][1]}>{REASON[a.reason][0]}</span> <bdi dir="ltr">{a.address}</bdi>: {a.message}
                </li>
              ))}
            </ul>
          )}
          {probe.offer && (
            <div className="note orange" style={{ marginTop: 8 }} data-testid="directory-offer">
              <b>الإصلاح: الوثوق بهذه الشهادة</b>
              {probe.offer.certificates.map((c) => (
                <div key={c.sha256} style={{ margin: '6px 0' }}>
                  <bdi dir="ltr">{c.subjectCn}</bdi> · أصدرتها <bdi dir="ltr">{c.issuerCn}</bdi> · سارية حتى {fullDate(c.notAfter)}
                  <div className="micro" dir="ltr" style={{ overflowWrap: 'anywhere' }}>{c.sha256}</div>
                </div>
              ))}
              {!probe.offer.issuer && <p className="micro">لا يعرض الخادم شهادة الجهة المصدرة، فيكون الوثوق بشهادة الخادم نفسها ويلزم تكراره عند تجديدها. الأفضل إضافة شهادة الجهة المصدرة من «الشهادات» إن توفر ملفها.</p>}
              <label className="flex" style={{ gap: 8, margin: '8px 0' }}>
                <input type="checkbox" checked={sure} onChange={(e) => setSure(e.target.checked)} data-testid="directory-sure" />
                <span>طابقت البصمة أعلاه مع {model === undefined ? 'مسؤول الدليل' : 'مسؤول خادم النموذج'}، وهذه شهادة جهتنا.</span>
              </label>
              <button type="button" className="button primary" disabled={!sure || !!busy} onClick={trust} data-testid="directory-trust">الوثوق بها وإعادة الفحص</button>
            </div>
          )}
        </div>
      )}
      {waiting && <StepUpNotice resume={resume + waiting} onCancel={() => setWaiting(null)} onConfirmed={() => apply(waiting)} />}
    </div>
  );
}
