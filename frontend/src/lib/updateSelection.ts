import type { UpdateChange } from '../api/client';

/** What became of the chosen folder's own copy of a file: the one the release lists, missing, or changed since. */
export type LocalCopy = Record<string, 'ok' | 'missing' | 'changed'>;

/** Left to the administrator: the containers' own settings, and a release that would delete much of the installation. */
const byHand = (c: UpdateChange) => c.flags.includes('CONFIG') || c.flags.includes('MASS_DELETION');
const ready = (c: UpdateChange, copy: LocalCopy) => c.change === 'DELETED' || copy[c.path] === 'ok';

/**
 * What an update applies unless the administrator changes it: the whole release. A file «changed on this machine» — every file the
 * drag tool or the VM tool wrote since the last browser update — is part of it too: leaving such files out gave the server half a
 * release that could not be built (owner, 17 Dec 2026; ADR-137). What is replaced is backed up.
 */
export const wholeRelease = (changes: readonly UpdateChange[], copy: LocalCopy): Set<string> =>
  new Set(changes.filter((c) => !c.blocked && !byHand(c) && ready(c, copy)).map((c) => c.path));

/** The release's files that are not ticked: with any of them left out it may not build. */
export const leftOut = (changes: readonly UpdateChange[], selected: ReadonlySet<string>): UpdateChange[] =>
  changes.filter((c) => !c.blocked && !byHand(c) && !selected.has(c.path));
