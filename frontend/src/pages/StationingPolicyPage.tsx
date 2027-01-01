import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { Separation,
  HierarchyLevel,
  PolicyChange,
  StationingPolicyValues,
  StationingPolicyVersion,
  TerrainDatasetView,
} from '../api/types';
import { NumberField } from '../components/NumberField';
import { RoutingLadder } from '../components/RoutingLadder';
import { PolicyTrial } from '../components/PolicyTrial';
import { SelfApprovalCard } from '../components/SelfApprovalCard';
import { namesNoLevel, withoutAbsent } from '../lib/stationingRoute';
import { TerrainExtraField, type ExtraUnit } from '../components/TerrainExtraField';
import { Heading } from '../components/ui';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import { INITIAL_SLOPE_LIMITS } from '../lib/terrainRgb';
import './restationing.css';
import { Splits } from '../components/Resize';

/** The slope classes by their Arabic names (the code stays in the policy; owner, 30 Nov 2026: no English on the screens). */
const TERRAIN_CLASS: Record<string, string> = { FLAT: 'منبسطة', UNDULATING: 'متموجة', ROLLING: 'متدحرجة', HILLY: 'تلالية', MOUNTAINOUS: 'جبلية' };

/** What a published version changed, in the page's own words. */
const POLICY_KEY: Record<string, string> = {
  maxFootprintAreaM2: 'أقصى مساحة للموقع', deploymentRequirement: 'إلزام مناطق الانتشار', primary: 'منطقة الانتشار الرئيسية',
  alternative: 'منطقة الانتشار الفرعية', terrainSlopeClassification: 'تصنيف الانحدار', terrainAllowancesM: 'إضافات التضاريس',
  terrainClassPriority: 'أولوية فئات التضاريس', terrainAppliesTo: 'ما تنطبق عليه التضاريس', exception: 'تجاوز المسافة',
  crossBranch: 'إضافة وحدة من فرع آخر', routing: 'مراحل الاعتماد', footprintTerrainExtra: 'إضافة التضاريس لمساحة الموقع',
  deploymentAreaDefault: 'منطقة الانتشار الافتراضية', slopeDisplay: 'عرض الانحدار', approvalStages: 'مراحل الاعتماد', areaOverMax: 'تجاوز الحد الأقصى للمنطقة', separation: 'مسافة الأمان',
};

const AUTHORITIES: [StationingPolicyValues['crossBranch']['authorities'][number], string][] = [
  ['OTHER_UNIT', 'موافقة الوحدة المضافة'],
  ['OTHER_UNIT_PARENT', 'موافقة الجهة الأعلى للوحدة المضافة'],
  ['SITE_RESPONSIBLE', 'موافقة المسؤول عن موقع الوحدة المضافة'],
];

const DISTANCE_UNITS: ExtraUnit[] = [{ id: 'km', word: 'كم', factor: 1000 }, { id: 'm', word: 'م', factor: 1 }];
const AREA_UNITS: ExtraUnit[] = [{ id: 'km2', word: 'كم²', factor: 1_000_000 }, { id: 'm2', word: 'م²', factor: 1 }];

/** A blank starting point: the owner-approved initial slope classes (decision 2) and nothing else assumed. */
function blank(classes: StationingPolicyValues['terrainSlopeClassification']['classes'], dataset: TerrainDatasetView | undefined, levels: HierarchyLevel[]): StationingPolicyValues {
  return {
    maxFootprintAreaM2: 0,
    deploymentRequirement: null,
    primary: { minM: 0, maxM: 0, terrainApplies: false },
    alternative: { minM: 0, maxM: 0, terrainApplies: false },
    terrainSlopeClassification: { datasetCode: dataset?.code ?? '', datasetVersion: dataset?.version ?? '', classes },
    terrainAllowancesM: {},
    terrainClassPriority: [],
    terrainAppliesTo: 'MAX_ONLY',
    exception: { allowed: false, maxExtraM: 0 },
    crossBranch: { allowed: false, authorities: [], independent: false },
    routing: { startAt: 'SELF', levels: levels.map((l) => ({ level: l.level, approves: false, label: '', finalStage: false, dependsOn: [] })), toMain: true },
    approvalStages: { unitOperations: false, finalByPermission: true, fyiBeforeActivation: false },
    deploymentAreaDefault: null,
  };
}

/**
 * «سياسة التمركز»: the System Administrator's versioned Stationing policy (Model V3 §8). Every value is the
 * administrator's; the page assumes none. It starts from the version in force (or the approved initial slope classes),
 * can import values from a JSON file, checks them on the server before publishing, and shows every version with its
 * changes. Publishing is append-only, effective-dated, reasoned and audited on the server.
 */
export function StationingPolicyPage() {
  const app = useApp();
  const [values, setValues] = useState<StationingPolicyValues | null>(null);
  const [inForce, setInForce] = useState<StationingPolicyVersion | null>(null);
  const [history, setHistory] = useState<{ version: StationingPolicyVersion; changes: PolicyChange[] }[]>([]);
  const [levels, setLevels] = useState<HierarchyLevel[]>([]);
  const [datasets, setDatasets] = useState<TerrainDatasetView[]>([]);
  const [reason, setReason] = useState('');
  const [reference, setReference] = useState('');
  const [effective, setEffective] = useState('');
  const [check, setCheck] = useState<{ ok: boolean; problems: string[] } | null>(null);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState<string | null>(null);
  const [distUnit, setDistUnit] = useState<'km' | 'm'>('km');
  const [areaUnit, setAreaUnit] = useState<'km2' | 'm2'>('km2');

  const [suggested, setSuggested] = useState(false);

  const load = async () => {
    const [ov, hist, lv, ds] = await Promise.all([api.stationingPolicy(), api.stationingPolicyVersions(), api.hierarchyLevels(), api.terrainDatasets()]);
    setInForce(ov.inForce);
    setHistory(hist);
    setLevels(lv);
    setDatasets(ds);
    // a version published before the single-click footprint existed may lack the key: keep it on the page as «not
    // configured» so a JSON import can still set it (the import only takes keys the page already has)
    const v = ov.inForce?.values;
    // levels nobody stands on choose nothing: the form then offers the climb to the main unit, in force only once published (ADR-163)
    const auto = !!v && namesNoLevel(v.routing, lv);
    setSuggested(auto);
    setValues(v ? {
      ...structuredClone(v),
      routing: auto ? { ...v.routing, levels: [], toMain: true } : withoutAbsent(v.routing, lv),
      ...(auto ? { approvalStages: { unitOperations: false, fyiBeforeActivation: false, ...v.approvalStages, finalByPermission: true } } : {}),
      deploymentAreaDefault: v.deploymentAreaDefault ?? null,
    } : blank(ov.initialSlopeClasses, ds[0], lv));
  };
  useEffect(() => {
    load().catch((e: Error) => app.toast(e.message));
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  if (!values) return <div className="card empty">جارٍ التحميل…</div>;
  const set = (patch: Partial<StationingPolicyValues>) => {
    setValues({ ...values, ...patch });
    setCheck(null);
  };
  const setRouting = (routing: StationingPolicyValues['routing']) =>
    set(routing.toMain ? { routing, approvalStages: { unitOperations: false, fyiBeforeActivation: false, ...values.approvalStages, finalByPermission: true } } : { routing });
  const setSeparation = (patch: Separation) => {
    const next = { blockM: values.separation?.blockM ?? null, warnM: values.separation?.warnM ?? null, ...patch };
    set({ separation: next.blockM == null && next.warnM == null ? null : next });
  };
  const classes = values.terrainSlopeClassification.classes;
  const slopeLimits = values.slopeDisplay ?? INITIAL_SLOPE_LIMITS;

  const importFile = async (f: File) => {
    try {
      const raw = JSON.parse(await f.text()) as Partial<StationingPolicyValues> & { reason?: string; reference?: string; _note?: string };
      const keep = values.routing.levels;
      const next = { ...values } as Record<string, unknown>;
      for (const k of Object.keys(values) as (keyof StationingPolicyValues)[]) if (raw[k] !== undefined) next[k] = raw[k];
      const merged = next as StationingPolicyValues;
      // a file with no routing levels keeps the rows already on the page (the administrator sets them here)
      if (!raw.routing?.levels?.length) merged.routing = { startAt: raw.routing?.startAt ?? values.routing.startAt, levels: keep, toMain: raw.routing?.toMain ?? values.routing.toMain };
      setValues(merged);
      if (raw.reason) setReason(raw.reason);
      if (raw.reference) setReference(raw.reference);
      setNote(raw._note ?? null);
      setCheck(null);
      app.toast('استُوردت القيم من الملف — راجعها قبل الفحص والنشر');
    } catch (e) {
      app.toast('ملف غير مقروء: ' + (e as Error).message);
    }
  };

  const validate = async () => {
    setBusy(true);
    try {
      const local: string[] = [];
      if (!values.deploymentRequirement) local.push('اختر هل منطقتا الانتشار مطلوبتان أم اختياريتان');
      const r = await api.validateStationingPolicy(values);
      setCheck({ ok: r.ok && local.length === 0, problems: [...local, ...r.problems] });
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  const publish = async () => {
    setBusy(true);
    try {
      const r = await api.publishStationingPolicy(values, effective ? new Date(effective).toISOString() : null, reason, reference);
      app.toast('نُشرت نسخة السياسة ' + r.version.version);
      setCheck(null);
      await load();
    } catch (e) {
      const err = e as Error & { details?: { problems?: string[] } };
      setCheck({ ok: false, problems: err.details?.problems ?? [err.message] });
    } finally {
      setBusy(false);
    }
  };

  // typed in the chosen unit; always stored in metres and square metres, as the rules read them
  const distFactor = distUnit === 'km' ? 1000 : 1;
  const distWord = distUnit === 'km' ? 'كم' : 'م';
  const toDist = (m: number) => m / distFactor;
  const fromDist = (v: number | null) => (v == null ? null : Math.round(v * distFactor));
  const areaFactor = areaUnit === 'km2' ? 1_000_000 : 1;
  const areaWord = areaUnit === 'km2' ? 'كم²' : 'م²';
  const toArea = (m: number) => m / areaFactor;
  const fromArea = (v: number | null) => Math.round((v ?? 0) * areaFactor);
  const areaDefault = values.deploymentAreaDefault ?? null;
  const metres2 = (m: number) => m.toLocaleString('ar-AE', { maximumFractionDigits: 0 }) + ' م²';
  const metres = (m: number) => m.toLocaleString('ar-AE', { maximumFractionDigits: 0 }) + ' م';

  return (
    <>
      <Heading
        title="سياسة التمركز"
        description="كل قيمة هنا يحددها مسؤول النظام، ولا يفترض النظام أي قيمة. النشر نسخة جديدة بتاريخ سريان وسبب ومرجع وتدقيق، والطلب يبقى مقفلاً على نسخة إرساله."
        actions={
          <label className="button">
            استيراد قيم من ملف JSON
            <input type="file" accept="application/json,.json" hidden onChange={(e) => e.target.files?.[0] && importFile(e.target.files[0])} />
          </label>
        }
      />
      <div className="rs-policy">
      <Splits id="policy" main={0} />
        <div className="card rs-policy-state">
          {inForce ? (
            <span>
              النسخة السارية: <b>{inForce.version}</b> منذ {fullDate(inForce.effectiveFrom)} · {inForce.createdByName} · {inForce.reference}
            </span>
          ) : (
            <span className="rs-bad">لا توجد سياسة تمركز نافذة — الطلبات لا تُرسل حتى تُنشر نسخة.</span>
          )}
          {note && <div className="rs-banner orange">{note}</div>}
        </div>

        <section className="card rs-form">
          <h3>منطقتا الانتشار والمسافات (من المركز إلى المركز)</h3>
          <fieldset className="rs-inline" data-testid="policy-units">
            <legend>وحدة الإدخال</legend>
            <label>
              المسافات
              <select aria-label="وحدة المسافات" value={distUnit} onChange={(e) => setDistUnit(e.target.value as 'km' | 'm')}>
                <option value="km">كيلومتر</option>
                <option value="m">متر</option>
              </select>
            </label>
            <label>
              المساحات
              <select aria-label="وحدة المساحات" value={areaUnit} onChange={(e) => setAreaUnit(e.target.value as 'km2' | 'm2')}>
                <option value="km2">كيلومتر مربع</option>
                <option value="m2">متر مربع</option>
              </select>
            </label>
          </fieldset>
          <fieldset className="rs-inline">
            <legend>هل منطقتا الانتشار مطلوبتان؟</legend>
            <label><input type="radio" checked={values.deploymentRequirement === 'REQUIRED'} onChange={() => set({ deploymentRequirement: 'REQUIRED' })} /> مطلوبتان (الموقع والرئيسية والفرعية)</label>
            <label><input type="radio" checked={values.deploymentRequirement === 'OPTIONAL'} onChange={() => set({ deploymentRequirement: 'OPTIONAL' })} /> اختياريتان (لا شيء أو المنطقتان معاً)</label>
          </fieldset>
          <fieldset className="rs-inline" data-testid="policy-stages">
            <legend>مراحل ما بعد التسلسل الهرمي (من يحملها يُحدَّد بالصلاحيات، لا هنا)</legend>
            {([['unitOperations', 'اعتماد عمليات الوحدة'], ['finalByPermission', 'الاعتماد النهائي مرحلة مستقلة'], ['fyiBeforeActivation', 'تحديد وحدات العلم قبل التفعيل']] as const).map(([k, label]) => (
              <label key={k}><input type="checkbox" data-stage={k} disabled={k === 'finalByPermission' && !!values.routing.toMain} checked={!!values.approvalStages?.[k]} onChange={(e) => set({ approvalStages: { unitOperations: false, finalByPermission: false, fyiBeforeActivation: false, ...values.approvalStages, [k]: e.target.checked } })} /> {label}</label>
            ))}
          </fieldset>
          {(['primary', 'alternative'] as const).map((leg) => (
            <fieldset key={leg} className="rs-inline">
              <legend>{leg === 'primary' ? 'الموقع ← منطقة الانتشار الرئيسية' : 'الرئيسية ← منطقة الانتشار الفرعية'}</legend>
              <label>من ({distWord}) <NumberField value={toDist(values[leg].minM)} onChange={(v) => set({ [leg]: { ...values[leg], minM: fromDist(v) ?? 0 } })} /></label>
              <label>إلى ({distWord}) <NumberField value={toDist(values[leg].maxM)} onChange={(v) => set({ [leg]: { ...values[leg], maxM: fromDist(v) ?? 0 } })} /></label>
              {/* the area's own size (owner brief §9; ADR-088): free within these limits, checked by the server; empty: no limit */}
              <label>أدنى مساحة ({areaWord}) <NumberField value={values[leg].minAreaM2 != null ? toArea(values[leg].minAreaM2) : null} onChange={(v) => set({ [leg]: { ...values[leg], minAreaM2: v == null ? null : fromArea(v) } })} /></label>
              <label>أقصى مساحة ({areaWord}) <NumberField value={values[leg].maxAreaM2 != null ? toArea(values[leg].maxAreaM2) : null} onChange={(v) => set({ [leg]: { ...values[leg], maxAreaM2: v == null ? null : fromArea(v) } })} /></label>
              <TerrainExtraField
                on={values[leg].terrainApplies}
                extra={values[leg].terrainExtra ?? null}
                units={DISTANCE_UNITS}
                label={leg === 'primary' ? 'الرئيسية' : 'الفرعية'}
                onChange={(on, terrainExtra) => set({ [leg]: { ...values[leg], terrainApplies: on, terrainExtra } })}
              />
            </fieldset>
          ))}
          {/* ADR-116 (owner, 29 Nov 2026): an area drawn larger than its leg's maximum */}
          <fieldset className="rs-inline" data-testid="policy-area-over">
            <legend>تجاوز أقصى مساحة لمنطقة الانتشار</legend>
            {([
              ['NONE', 'لا يُسمح: يُرفض ما يتجاوز أقصى مساحة'],
              ['WARN', 'يُسمح مع تنبيه — يقرره المعتمد النهائي: اعتماد أو إرجاع للتعديل'],
              ['LIMIT', 'يُسمح مع تنبيه حتى نسبة محددة فوق أقصى مساحة، ويُرفض ما بعدها'],
            ] as const).map(([m, label]) => (
              <label key={m} style={{ display: 'block' }}>
                <input type="radio" name="area-over" data-area-over={m} checked={(values.areaOverMax?.mode ?? 'NONE') === m}
                  onChange={() => set({ areaOverMax: m === 'NONE' ? null : { mode: m, tolerancePct: m === 'LIMIT' ? values.areaOverMax?.tolerancePct ?? 20 : null } })} /> {label}
              </label>
            ))}
            {values.areaOverMax?.mode === 'LIMIT' && (
              <label>النسبة المسموحة فوق أقصى مساحة (٪) <NumberField value={values.areaOverMax.tolerancePct ?? 0} onChange={(v) => set({ areaOverMax: { mode: 'LIMIT', tolerancePct: v ?? 0 } })} /></label>
            )}
            <small className="muted">يُطبَّق على طلبات مناطق الانتشار وإعادة التمركز؛ تحديد مواقع التمركز المبدئية بلا مسار اعتماد فيُرفض فيه ما يتجاوز أقصى مساحة.</small>
          </fieldset>
          {/* ADR-149: two limits, each optional; the distance itself is always shown */}
          <fieldset className="rs-inline" data-testid="policy-separation">
            <legend>مسافة الأمان بين المناطق (من الحافة إلى الحافة)</legend>
            <label>مسافة المنع (م): الأقرب منها لا يُرسل <NumberField value={values.separation?.blockM ?? null} onChange={(v) => setSeparation({ blockM: v ?? null })} /></label>
            <label>مسافة التنبيه (م): الأقرب منها يقرره المعتمد النهائي <NumberField value={values.separation?.warnM ?? null} onChange={(v) => setSeparation({ warnM: v ?? null })} /></label>
            <small className="muted">اتركهما فارغين لعرض المسافة فقط دون منع أو تنبيه. لا تُطبَّق داخل الموقع الواحد، ولا على أرض الوحدة الملحق بها، ولا عند تسجيل المواقع القائمة في «تهيئة المواقع».</small>
          </fieldset>
          <label>
            الحد الأقصى لمساحة الموقع المقترح ({areaWord})
            <NumberField label="الحد الأقصى لمساحة الموقع المقترح" value={toArea(values.maxFootprintAreaM2)} onChange={(v) => set({ maxFootprintAreaM2: fromArea(v) })} />
            {values.maxFootprintAreaM2 > 0 && (
              <span className="muted" data-testid="max-footprint-m2">
                = {metres2(values.maxFootprintAreaM2)}: الموقع المقترح الأكبر منها يُعرض على المعتمد النهائي، فيقبله أو يعيد الطلب لتعديل المساحة
              </span>
            )}
          </label>
          <fieldset className="rs-inline" data-testid="footprint-terrain">
            <TerrainExtraField
              on={!!values.footprintTerrainExtra}
              extra={values.footprintTerrainExtra ?? null}
              units={AREA_UNITS}
              label="المساحة"
              onChange={(on, footprintTerrainExtra) => set({ footprintTerrainExtra: on ? footprintTerrainExtra : null })}
            />
          </fieldset>
          {/* no size is assumed: «غير محددة» until the administrator enters one; the server checks it (0 < area ≤ 25 كم²) */}
          <fieldset className="rs-inline">
            <legend>المنطقة الابتدائية لمنطقة الانتشار (عند وضعها بنقرة)</legend>
            <label><input type="checkbox" checked={!areaDefault} onChange={(e) => set({ deploymentAreaDefault: e.target.checked ? null : { shape: 'SQUARE', areaM2: 0 } })} /> غير محددة</label>
            <label>
              الشكل
              <select disabled={!areaDefault} value={areaDefault?.shape ?? 'SQUARE'} onChange={(e) => areaDefault && set({ deploymentAreaDefault: { ...areaDefault, shape: e.target.value as 'SQUARE' | 'CIRCLE' } })}>
                <option value="SQUARE">مربع</option>
                <option value="CIRCLE">دائرة</option>
              </select>
            </label>
            <label>المساحة ({areaWord}) <NumberField disabled={!areaDefault} value={areaDefault ? toArea(areaDefault.areaM2) : null} placeholder="—" onChange={(v) => areaDefault && set({ deploymentAreaDefault: { ...areaDefault, areaM2: fromArea(v) } })} /></label>
            {areaDefault && areaDefault.areaM2 > 0 && (
              <span className="muted">
                {/* the circle is drawn as a regular 16-vertex polygon of this area: its centre-to-vertex distance */}
                {areaDefault.shape === 'SQUARE' ? 'الضلع ≈ ' + metres(Math.sqrt(areaDefault.areaM2)) : 'مضلع منتظم بـ16 رأساً، نصف قطره ≈ ' + metres(Math.sqrt((2 * areaDefault.areaM2) / (16 * Math.sin(Math.PI / 8))))}
              </span>
            )}
          </fieldset>
        </section>

        <section className="card rs-form">
          <h3>طبيعة الأرض (الميل بالنسبة المئوية؛ الإضافة تمد الحد الأقصى فقط)</h3>
          <label>
            مجموعة بيانات الأرض
            <select
              value={values.terrainSlopeClassification.datasetCode + '|' + values.terrainSlopeClassification.datasetVersion}
              onChange={(e) => {
                const [code, version] = e.target.value.split('|');
                set({ terrainSlopeClassification: { ...values.terrainSlopeClassification, datasetCode: code, datasetVersion: version } });
              }}
            >
              <option value="|">— اختر —</option>
              {datasets.map((d) => (
                <option key={d.id} value={d.code + '|' + d.version}>
                  بيانات ميل الأرض، الإصدار {d.version}
                </option>
              ))}
            </select>
          </label>
          <table className="rs-table">
            <thead>
              <tr><th>الفئة</th><th>التسمية</th><th>من ٪</th><th>إلى ٪</th></tr>
            </thead>
            <tbody>
              {classes.map((c, i) => (
                <tr key={c.code}>
                  <td>{TERRAIN_CLASS[c.code] ?? c.code}</td>
                  <td><input value={c.label} onChange={(e) => set({ terrainSlopeClassification: { ...values.terrainSlopeClassification, classes: classes.map((x, j) => (j === i ? { ...x, label: e.target.value } : x)) } })} /></td>
                  <td>{c.fromPct}</td>
                  <td>{c.toPct ?? '∞'}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <fieldset className="rs-inline" data-testid="slope-limits">
            <legend>ألوان الانحدار على الخريطة (للعرض فقط، لا تدخل في أي قاعدة)</legend>
            <label>
              أخضر أقل من ٪
              <NumberField label="أخضر أقل من" value={slopeLimits.greenBelowPct} onChange={(v) => set({ slopeDisplay: { ...slopeLimits, greenBelowPct: v ?? 0 } })} />
            </label>
            <label>
              أحمر من ٪
              <NumberField label="أحمر من" value={slopeLimits.redFromPct} onChange={(v) => set({ slopeDisplay: { ...slopeLimits, redFromPct: v ?? 0 } })} />
            </label>
            <span className="tz-muted">بينهما برتقالي. تظهر داخل الموقع ومنطقتي الانتشار أثناء وضعها في الطلب.</span>
          </fieldset>
          <div>
            <b>ترتيب الأولوية عند تعادل أكبر مساحة (الأعلى أولاً):</b>
            <ol className="rs-priority">
              {values.terrainClassPriority.map((code, i) => (
                <li key={code}>
                  {classes.find((c) => c.code === code)?.label ?? code}
                  <button className="chip" disabled={i === 0} onClick={() => { const p = [...values.terrainClassPriority]; [p[i - 1], p[i]] = [p[i], p[i - 1]]; set({ terrainClassPriority: p }); }}>▲</button>
                  <button className="chip" onClick={() => set({ terrainClassPriority: values.terrainClassPriority.filter((x) => x !== code) })}>✕</button>
                </li>
              ))}
            </ol>
            {classes.filter((c) => !values.terrainClassPriority.includes(c.code)).map((c) => (
              <button key={c.code} className="chip" onClick={() => set({ terrainClassPriority: [...values.terrainClassPriority, c.code] })}>＋ {c.label}</button>
            ))}
          </div>
        </section>

        <section className="card rs-form">
          <h3>تجاوز المسافة المسموحة، وإضافة وحدة من فرع آخر</h3>
          <fieldset className="rs-inline">
            <legend>تجاوز مسافة الانتشار المسموحة</legend>
            <label><input type="checkbox" checked={values.exception.allowed} onChange={(e) => set({ exception: { ...values.exception, allowed: e.target.checked } })} /> مسموح، بعد موافقة منفصلة</label>
            <label>أقصى زيادة ({distWord}) <NumberField disabled={!values.exception.allowed} value={toDist(values.exception.maxExtraM)} onChange={(v) => set({ exception: { ...values.exception, maxExtraM: fromDist(v) ?? 0 } })} /></label>
          </fieldset>
          <fieldset>
            <legend>إضافة وحدة من فرع آخر إلى الطلب</legend>
            <label className="rs-check"><input type="checkbox" checked={values.crossBranch.allowed} onChange={(e) => set({ crossBranch: { ...values.crossBranch, allowed: e.target.checked } })} /> مسموح (باختيار مقدم الطلب، ولا تنتقل أي وحدة تلقائياً)</label>
            {AUTHORITIES.map(([a, label]) => (
              <label key={a} className="rs-check">
                <input
                  type="checkbox"
                  disabled={!values.crossBranch.allowed}
                  checked={values.crossBranch.authorities.includes(a)}
                  onChange={(e) => set({ crossBranch: { ...values.crossBranch, authorities: e.target.checked ? [...values.crossBranch.authorities, a] : values.crossBranch.authorities.filter((x) => x !== a) } })}
                />{' '}
                {label}
              </label>
            ))}
            <label className="rs-check"><input type="checkbox" disabled={!values.crossBranch.allowed} checked={values.crossBranch.independent} onChange={(e) => set({ crossBranch: { ...values.crossBranch, independent: e.target.checked } })} /> كل موافقة منفصلة، ومن شخص مختلف</label>
          </fieldset>
        </section>

        <section className="card rs-form rs-routing-card">
          <h3>مسار الاعتماد (من الوحدة الطالبة صعوداً في الهيكل التنظيمي)</h3>
          <RoutingLadder routing={values.routing} levels={levels} stages={values.approvalStages} suggested={suggested} onChange={setRouting} />
        </section>

        <SelfApprovalCard />

        <PolicyTrial routing={values.routing} stages={values.approvalStages} />

        <section className="card rs-form">
          <h3>النشر</h3>
          <label>سبب التغيير<textarea value={reason} onChange={(e) => setReason(e.target.value)} /></label>
          <label>المرجع<input value={reference} onChange={(e) => setReference(e.target.value)} /></label>
          <label>تاريخ السريان (فارغ = الآن)<input type="datetime-local" value={effective} onChange={(e) => setEffective(e.target.value)} /></label>
          <div className="rs-tools">
            <button className="button" disabled={busy} onClick={validate}>فحص على الخادم</button>
            <button className="button primary" disabled={busy || !check?.ok || reason.trim().length < 5} onClick={publish}>نشر نسخة جديدة</button>
          </div>
          {check && (
            <div>
              <div className={'rs-verdict ' + (check.ok ? 'ok' : 'no')}>{check.ok ? 'القيم صالحة للنشر' : 'قيم غير صالحة'}</div>
              <ul className="rs-problems">{check.problems.map((p) => <li key={p}>{p}</li>)}</ul>
            </div>
          )}
        </section>

        <section className="card rs-form">
          <h3>النسخ المنشورة</h3>
          {history.length === 0 && <span className="muted">لا نسخ بعد.</span>}
          <ul className="rs-revisions">
            {history.map((h) => (
              <li key={h.version.id}>
                <b>نسخة {h.version.version}</b> · سارية من {fullDate(h.version.effectiveFrom)} · {h.version.createdByName} · {h.version.reference} — {h.version.reason}
                {h.changes.length > 0 && <div className="muted">تغيّر: {h.changes.map((c) => POLICY_KEY[c.key] ?? c.key).join('، ')}</div>}
              </li>
            ))}
          </ul>
        </section>
      </div>
    </>
  );
}
