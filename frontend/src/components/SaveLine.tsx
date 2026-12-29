import { saveStateText, type SaveState } from '../lib/autosave';

/** One line above a form: what is saved, and what to do when it is not (ADR-141). */
export function SaveLine({ state, returned = false }: { state: SaveState; returned?: boolean }) {
  return <p className="save-line" data-testid="autosave" data-state={state.kind} role="status">{saveStateText(state, returned)}</p>;
}
