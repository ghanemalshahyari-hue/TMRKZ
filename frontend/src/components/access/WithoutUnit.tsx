import { useEffect, useState } from 'react';
import { api, type NewUserAdded, type UnplacedPerson } from '../../api/client';
import { useApp } from '../../lib/app';
import { personFacts, ranked } from '../../lib/people';

type Unit = { id: string; name: string };

/**
 * «دخلوا بلا وحدة» (owner, 30 Dec 2026, as «تنقل»; ADR-153): who signed in and whose unit is not known here, so nobody saw them.
 * Only a manager over everything sees it, and only when there is someone in it; one press puts the person in the chosen unit.
 */
export function WithoutUnit({ unit, revision, onAdded }: { unit: Unit | null; revision: number; onAdded: (a: NewUserAdded, at: Unit | null) => void }) {
  const app = useApp();
  const [people, setPeople] = useState<UnplacedPerson[]>([]);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    api.workspaceWithoutUnit().then(setPeople).catch(() => setPeople([]));
  }, [revision]);
  if (!people.length) return null;
  const add = (p: UnplacedPerson) => {
    if (!unit) return;
    setBusy(true);
    api.addNewUser({ personId: p.id, employeeNo: null, userId: null, displayName: null, roleCode: null, organizationId: unit.id, includeDescendants: true })
      .then((a) => onAdded(a, unit)).catch((e: Error) => app.toast(e.message)).finally(() => setBusy(false));
  };
  return (
    <details className="aw-card aw-nounit" data-testid="aw-without-unit">
      <summary><b>دخلوا بلا وحدة</b> <span className="um-tag latin">{people.length}</span> <small className="aw-muted">دخلوا بحساباتهم ولم تُعرف وحداتهم هنا، فلا يراهم مسؤول أي وحدة.</small></summary>
      <ul>
        {people.map((p) => (
          <li key={p.id} data-person={p.id}>
            <span>
              <b>{ranked({ name: p.displayName, rank: p.rank })}</b>
              <small>{[personFacts({ employeeNo: p.employeeNo, position: p.position }), p.username].filter(Boolean).join(' · ')}</small>
              <small>{p.statedUnitId || p.statedUnitName ? 'وحدته كما وصلت: ' + [p.statedUnitName, p.statedMainUnit !== p.statedUnitName && p.statedMainUnit, p.statedUnitId].filter(Boolean).join(' · ') : 'لم تصل له وحدة.'}</small>
            </span>
            <button className="button compact" disabled={!unit || busy} onClick={() => add(p)}>{unit ? 'إضافة إلى «' + unit.name + '»' : 'اختر وحدة من الشجرة أولاً'}</button>
          </li>
        ))}
      </ul>
    </details>
  );
}
