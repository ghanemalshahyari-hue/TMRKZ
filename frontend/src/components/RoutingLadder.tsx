import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { HierarchyLevel, MainUnitSearch, StationingFact, StationingPolicyValues } from '../api/types';
import { ladder, makeFinal, patchLevel, previewRoute, switchApproves, withoutAbsent, withoutDuplicates, type RoutingValue } from '../lib/stationingRoute';
import './routingLadder.css';

const FACTS: [StationingFact, string][] = [
  ['SCOPE', 'الوحدات المنتقلة'],
  ['CLASSIFICATION', 'النوع (دائم / مؤقت)'],
  ['DURATION', 'المدة'],
  ['SITE', 'الموقع المقترح'],
  ['DEPLOYMENT', 'الانتشار'],
  ['AVAILABILITY', 'الإتاحة'],
];

const n = (v: number) => v.toLocaleString('ar-AE');

/**
 * «مسار الاعتماد» on «سياسة التمركز» (owner redesign, 16 Nov 2026): the hierarchy's levels as a ladder in the order a request
 * climbs, one row per level (never typed, never repeated), each with «يعتمد», its stage name, «المرحلة النهائية» and what
 * re-opens its approval; under it, the route the server builds for a unit at a chosen level (RouteDerivation.derive).
 */
export function RoutingLadder({ routing, levels, stages, suggested, onChange }: {
  routing: RoutingValue;
  levels: HierarchyLevel[];
  stages?: StationingPolicyValues['approvalStages'];
  /** «حتى الوحدة الرئيسية» was put here by the page, not by the policy in force. */
  suggested?: boolean;
  onChange: (next: RoutingValue) => void;
}) {
  const toMain = !!routing.toMain;
  const [mains, setMains] = useState<MainUnitSearch | null>(null);
  useEffect(() => {
    if (toMain) api.mainUnits('').then(setMains).catch(() => setMains(null));
  }, [toMain]);
  const rows = ladder(routing, levels);
  const absent = levels.length ? routing.levels.filter((l) => l.approves && !levels.some((x) => x.level === l.level)).length : 0;
  const final = rows.find((r) => r.cfg?.finalStage)?.level ?? null;
  const repeated = rows.filter((r) => r.duplicates > 0).map((r) => r.level);
  const deepest = levels.length ? Math.max(...levels.map((l) => l.level)) : null;
  const [from, setFrom] = useState<number | null>(null);
  const fromLevel = from ?? deepest;
  const preview = fromLevel == null ? null : previewRoute(routing, levels.map((l) => l.level), fromLevel);
  const after = [stages?.unitOperations && 'اعتماد عمليات الوحدة', stages?.finalByPermission && 'الاعتماد النهائي'].filter(Boolean) as string[];

  return (
    <div className="rt" data-testid="policy-routing">
      <div className="rt-step">
        <span className="rt-num">1</span>
        <div className="rt-step-body">
          <b>من يعتمد أولاً؟</b>
          <div className="rt-seg" role="radiogroup" aria-label="بداية المسار">
            {([['SELF', 'معتمد الوحدة الطالبة', 'يبدأ المسار من الوحدة التي قدّمت الطلب'], ['PARENT', 'الجهة الأعلى للوحدة الطالبة', 'لا تعتمد الوحدة طلبها؛ يبدأ من الجهة فوقها']] as const).map(([v, label, hint]) => (
              <button key={v} type="button" role="radio" aria-checked={routing.startAt === v} data-start={v} className={routing.startAt === v ? 'on' : ''} onClick={() => onChange({ ...routing, startAt: v })}>
                <span>{label}</span>
                <small>{hint}</small>
              </button>
            ))}
          </div>
        </div>
      </div>

      <div className="rt-step">
        <span className="rt-num">2</span>
        <div className="rt-step-body">
          <b>إلى أين يصعد الطلب؟</b>
          <div className="rt-seg" role="radiogroup" aria-label="آخر المسار">
            <button type="button" role="radio" aria-checked={toMain} data-to="MAIN" className={toMain ? 'on' : ''} onClick={() => onChange({ ...routing, toMain: true })}>
              <span>حتى الوحدة الرئيسية — تلقائي</span>
              <small>لا تختار شيئاً: الوحدة الرئيسية معروفة من الموارد البشرية أو من بيانات الدخول</small>
            </button>
            <button type="button" role="radio" aria-checked={!toMain} data-to="LEVELS" className={toMain ? '' : 'on'} onClick={() => onChange({ ...routing, toMain: false })}>
              <span>مستويات أختارها</span>
              <small>تحدد من يعتمد وأين يقف المسار</small>
            </button>
          </div>
          {toMain ? (
            <div className="rt-main" data-testid="routing-to-main">
              {suggested && <div className="rt-alert" data-testid="routing-suggested">لا وحدة على أي من المستويات المختارة في السياسة المنشورة، فاختير لك الصعود حتى الوحدة الرئيسية. يسري بعد «النشر».</div>}
              <p>يعتمد معتمد كل وحدة في طريق الطلب، حتى آخر وحدة تحت الوحدة الرئيسية. الرئيسية نفسها لا توقّع، والوحدة التي لا معتمد لها تُتجاوز ويُسجَّل ذلك.</p>
              {mains && (
                <p className="muted" data-testid="routing-mains">
                  {mains.mains === 0
                    ? 'لا توجد وحدة رئيسية معروفة بعد. تُعرف عند ربط الموارد البشرية أو عند أول دخول لأحد منسوبيها، وحتى ذلك الحين يصعد الطلب إلى أعلى الهيكل.'
                    : 'الوحدات الرئيسية المعروفة الآن (' + n(mains.mains) + '): ' + mains.found.filter((u) => u.main).slice(0, 6).map((u) => u.name).join('، ') + (mains.mains > 6 ? '…' : '') + '.'}
                </p>
              )}
            </div>
          ) : (<>
          <small className="muted">المستويات الموجودة في هيكلكم الآن، من الموارد البشرية أو من الوحدات المسجلة، بالترتيب الذي يصعد به الطلب. شغّل «يعتمد» للمستوى الذي يوقّع، واجعل مستوى واحداً «المرحلة النهائية»: عنده يقف المسار{stages?.finalByPermission ? '، أو تحت الوحدة الرئيسية إن جاءت قبله: لا توقّع، أياً كان مستواها' : ''}.</small>
          {final == null && levels.length > 0 && <div className="rt-alert" role="alert">لم تُحدَّد المرحلة النهائية بعد — لا تُنشر السياسة بدونها.</div>}
          {repeated.length > 0 && (
            <div className="rt-alert">
              مستوى مكرر في القيم الحالية: {repeated.map((l) => 'L' + l).join('، ')}. يؤخذ الصف الأول كما يفعل الخادم.
              <button type="button" className="chip" onClick={() => onChange(withoutDuplicates(routing))}>إزالة التكرار</button>
            </div>
          )}
          {absent > 0 && (
            <div className="rt-alert" data-testid="routing-absent">
              في السياسة المحفوظة مستويات تعتمد ولا توجد عليها وحدة الآن ({n(absent)})، ولا أثر لها.
              <button type="button" className="chip" onClick={() => onChange(withoutAbsent(routing, levels, true))}>حذفها</button>
            </div>
          )}
          {levels.length === 0 && <p className="muted" data-testid="routing-empty">لا توجد وحدات بعد. أضف وحداتكم من «إدارة الصلاحيات»، فتظهر مستوياتها هنا لتختار منها.</p>}
          {levels.length > 0 && <ol className="rt-ladder">
            <li className="rt-edge">الوحدات الأدنى — من هنا يبدأ الطلب ↑</li>
            {rows.map(({ level, cfg, info }) => {
              const approves = !!cfg?.approves;
              const isFinal = !!cfg?.finalStage;
              const above = final != null && level < final;
              const state = isFinal ? 'final' : above ? 'above' : approves ? 'on' : 'off';
              return (
                <li key={level} className={'rt-level ' + state} data-level={level}>
                  <span className="rt-dot" aria-hidden="true" />
                  <div className="rt-head">
                    <span className="rt-badge">L{level}</span>
                    <span className="rt-meta">
                      {info && (
                        <>
                          <b>{n(info.units)} {info.units === 1 ? 'وحدة' : 'وحدات'}</b>
                          <span className="muted" title={info.examples.join('، ')}> · {info.examples.join('، ')}{info.units > info.examples.length ? '…' : ''}</span>
                        </>
                      )}
                    </span>
                    {above && !approves ? (
                      <span className="rt-note">فوق المرحلة النهائية — لا يصل إليه الطلب</span>
                    ) : (
                      <button type="button" role="switch" aria-checked={approves} aria-label={'المستوى L' + level + ' يعتمد'} data-approves={level} className={'rt-switch' + (approves ? ' on' : '')} onClick={() => onChange(switchApproves(routing, level, !approves))}>
                        <i aria-hidden="true" />
                        {approves ? 'يعتمد' : 'لا يعتمد'}
                      </button>
                    )}
                    {!isFinal && (
                      <button type="button" className="rt-make-final" data-final={level} onClick={() => onChange(makeFinal(routing, level))} title="يقف المسار عند هذا المستوى">
                        اجعلها المرحلة النهائية
                      </button>
                    )}
                  </div>
                  {approves && (
                    <div className="rt-body">
                      <label className="rt-name">
                        <span>اسم المرحلة</span>
                        <input data-label={level} value={cfg?.label ?? ''} placeholder={'اعتماد المستوى L' + level} className={cfg?.label?.trim() ? '' : 'rt-missing'} onChange={(e) => onChange(patchLevel(routing, level, { label: e.target.value }))} />
                      </label>
                      {isFinal ? (
                        <div className="rt-final-tag" data-final-tag={level}>★ المرحلة النهائية · تُعاد موافقتها عند أي تغيير</div>
                      ) : (
                        <div className="rt-facts" role="group" aria-label={'ما يعيد موافقة L' + level}>
                          <span className="muted">تُعاد موافقتها إذا تغيّر بعدها:</span>
                          {FACTS.map(([f, label]) => {
                            const on = !!cfg?.dependsOn.includes(f);
                            return (
                              <button key={f} type="button" aria-pressed={on} data-fact={f} className={'rt-fact' + (on ? ' on' : '')} onClick={() => onChange(patchLevel(routing, level, { dependsOn: on ? cfg!.dependsOn.filter((x) => x !== f) : [...(cfg?.dependsOn ?? []), f] }))}>
                                {on ? '✓ ' : ''}{label}
                              </button>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  )}
                </li>
              );
            })}
            <li className="rt-edge">أعلى الهيكل</li>
          </ol>}
          </>)}
        </div>
      </div>

      <div className="rt-step">
        <span className="rt-num">3</span>
        <div className="rt-step-body" data-testid="routing-preview">
          <b>معاينة المسار</b>
          {toMain ? (
            <>
              <ol className="rt-chain">
                <li className="start">{routing.startAt === 'SELF' ? 'الوحدة الطالبة' : 'الجهة فوق الوحدة الطالبة'}</li>
                <li>كل وحدة فوقها</li>
                <li className="final">آخر وحدة تحت الرئيسية ★</li>
                {after.map((a) => <li key={a} className="after">{a}</li>)}
                <li className="end">التفعيل</li>
              </ol>
              <small className="muted">من يحمل كل مرحلة تحدده الصلاحيات، لا هذه الصفحة.</small>
            </>
          ) : fromLevel == null || !preview ? (
            <small className="muted">تظهر بعد إضافة الوحدات.</small>
          ) : (
            <>
              <label className="rt-from">
                طلب من وحدة في المستوى
                <select aria-label="مستوى الوحدة الطالبة في المعاينة" value={fromLevel} onChange={(e) => setFrom(Number(e.target.value))}>
                  {[...levels].sort((a, b) => b.level - a.level).map((l) => (
                    <option key={l.level} value={l.level}>L{l.level} ({n(l.units)})</option>
                  ))}
                </select>
              </label>
              <ol className="rt-chain">
                <li className="start">الوحدة الطالبة · L{fromLevel}</li>
                {preview.stages.map((s) => (
                  <li key={s.level} className={s.finalStage ? 'final' : ''}>
                    <small>L{s.level}</small> {s.label?.trim() || 'بلا اسم'}{s.finalStage ? ' ★' : ''}
                  </li>
                ))}
                {preview.stages.length === 0 && <li className="none">لا اعتماد من الهيكل</li>}
                {after.map((a) => <li key={a} className="after">{a}</li>)}
                <li className="end">التفعيل</li>
              </ol>
              {final != null && fromLevel < final && <small className="muted">هذه الوحدة فوق المرحلة النهائية، فلا يمر طلبها بها.</small>}
              <small className="muted">من يحمل كل مرحلة تحدده الصلاحيات، لا هذه الصفحة.</small>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
