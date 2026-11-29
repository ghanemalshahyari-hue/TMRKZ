import { useEffect, useRef, useState } from 'react';
import type { Map as MlMap } from 'maplibre-gl';
import { api } from '../../api/client';
import type { RestationingRequest, SiteGeometry } from '../../api/types';
import { formatArea } from '../../lib/footprint';
import { useApp } from '../../lib/app';
import { SiteEditor, type SiteLive } from '../map/maplibre/SiteEditor';
import { Dialog, DialogHead } from '../ui';
import { RequestMap } from './RequestMap';

const PART_NAME = { primary: 'منطقة الانتشار الرئيسية', alternative: 'منطقة الانتشار الفرعية' } as const;

/**
 * «تعديل بنفسي» (owner, 29 Nov 2026; ADR-117): the approver deciding the current stage corrects a deployment area himself on
 * the request's own map — move it, or drag its corners — sees its size as he goes, writes a short note and saves. The server
 * checks the shape and his right again; the change is recorded and shown to the requester and every later stage. He then
 * approves, returns or rejects the request as usual.
 */
export function ApproverEditDialog({ request, part, onDone, onClose }: {
  request: RestationingRequest;
  part: 'primary' | 'alternative';
  onDone: (r: RestationingRequest) => void;
  onClose: () => void;
}) {
  const app = useApp();
  const editor = useRef<SiteEditor | null>(null);
  const [live, setLive] = useState<SiteLive | null>(null);
  const [mode, setModeState] = useState<'move' | 'vertices'>('move');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const original = (part === 'primary' ? request.content.primary : request.content.alternative) as unknown as SiteGeometry | null;
  const before = useRef<number | null>(null);

  const onMap = (m: MlMap) => {
    if (editor.current || !original) return;
    editor.current = new SiteEditor(m, { onChange: (l) => setLive(l), maxAreaM2: () => null, flyOnFinish: false });
    editor.current.load(original, true);
    editor.current.setMode('move');
  };
  useEffect(() => () => editor.current?.destroy(), []);
  useEffect(() => {
    if (live && before.current == null) before.current = live.areaM2;
  }, [live]);

  const setMode = (m: 'move' | 'vertices') => {
    editor.current?.setMode(m);
    setModeState(m);
  };
  const save = async () => {
    const geometry = live?.geometry;
    if (!geometry) return app.toast('ارسم حدود المنطقة أولاً.');
    setBusy(true);
    try {
      const r = await api.approverEditRestationing(request.id, part, geometry, note.trim() || null);
      app.toast('حُفظ تعديلك على ' + PART_NAME[part] + ' — يظهر لمقدم الطلب، وتعيد المراحل السابقة الاعتماد');
      onDone(r);
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  // the request as drawn, without the area being edited (the editor draws that one)
  const shown = { ...request, content: { ...request.content, [part]: null } } as RestationingRequest;
  return (
    <Dialog open onClose={onClose} className="large-dialog">
      <DialogHead eyebrow={request.number} title={'تعديل ' + PART_NAME[part]} small="حرّك المنطقة أو اسحب زواياها على الخريطة، ثم احفظ — تعيد المراحل التي اعتمدت قبلك الاعتماد بعد التعديل، ثم يعود الطلب إليك" onClose={onClose} />
      <div className="dialog-content" data-testid="approver-edit">
        <div className="flex" style={{ gap: 8, marginBottom: 8, flexWrap: 'wrap' }}>
          <button type="button" className={'button compact' + (mode === 'move' ? ' primary' : '')} aria-pressed={mode === 'move'} onClick={() => setMode('move')}>تحريك المنطقة</button>
          <button type="button" className={'button compact' + (mode === 'vertices' ? ' primary' : '')} aria-pressed={mode === 'vertices'} onClick={() => setMode('vertices')}>تعديل الزوايا</button>
          <button type="button" className="button compact" onClick={() => editor.current?.undo()}>↶ تراجع</button>
          <button type="button" className="button compact" onClick={() => editor.current?.reset()}>إعادة الأصل</button>
          <span className="pill" data-testid="approver-edit-area">
            المساحة: {live ? formatArea(live.areaM2) : '—'}
            {before.current != null && live && Math.abs(live.areaM2 - before.current) > 1 ? ` (كانت ${formatArea(before.current)})` : ''}
          </span>
        </div>
        <div style={{ height: 460, position: 'relative' }}>
          <RequestMap request={shown} checks={null} mode="terrain" onMap={onMap} fit fitMaxZoom={14} />
        </div>
        <label className="field" style={{ marginTop: 8 }}>
          <span>ملاحظة لمقدم الطلب (اختيارية)</span>
          <input value={note} onChange={(e) => setNote(e.target.value)} placeholder="مثال: نُقلت المنطقة إلى أرض مستوية ضمن المسافة المسموحة" />
        </label>
      </div>
      <div className="dialog-actions">
        <button className="button primary" disabled={busy || !live?.geometry} onClick={() => void save()} data-testid="approver-edit-save">حفظ التعديل</button>
        <button className="button" onClick={onClose}>إلغاء</button>
      </div>
    </Dialog>
  );
}
