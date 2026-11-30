/**
 * «مركز التحديث» without a command (owner, 30 Nov 2026; ADR-128): the administrator only chooses the update folder. A folder
 * that carries a signed release is sent with its signature; any other is read here — its application files listed with their
 * SHA-256 by the folder's own rules (ops/update/managed-paths.conf, the same globs as ops/update/make-release.sh) — and sent as an
 * unsigned release that applies only with the administrator's explicit acceptance. The maintenance worker classifies every
 * path again with the INSTALLED rules and a fixed protected list, so a folder's rules can never reach .env, data or certificates.
 */
import { sha256Bytes, sha256File } from './sha256';

export const RULES_PATH = 'ops/update/managed-paths.conf';

type Rule = { cls: string; re: RegExp };

/** The glob of make-release.sh: «**\/» any directories, «**» anything, «*» within a name, «?» one character. */
export function globToRegExp(glob: string): RegExp {
  let r = '';
  for (let i = 0; i < glob.length; i++) {
    const c = glob[i];
    if (c === '*' && glob[i + 1] === '*') {
      if (glob[i + 2] === '/') {
        r += '(.*/)?';
        i += 2;
      } else {
        r += '.*';
        i++;
      }
    } else if (c === '*') r += '[^/]*';
    else if (c === '?') r += '[^/]';
    else if ('.+()^$|{}[]\\'.includes(c)) r += '\\' + c;
    else r += c;
  }
  r = r.replace(/\/\.\*$/, '(/.*)?');
  return new RegExp('^' + r + '$');
}

export function parseRules(text: string): Rule[] {
  const out: Rule[] = [];
  for (const raw of text.split('\n')) {
    const line = raw.replace(/\r$/, '');
    if (/^[ \t]*(#|$)/.test(line)) continue;
    const [cls, glob] = line.trim().split(/[ \t]+/);
    if (cls && glob) out.push({ cls, re: globToRegExp(glob) });
  }
  return out;
}

/** The class of a path: the first rule that matches, «dev» when none does (as make-release.sh). */
export function classify(path: string, rules: Rule[]): string {
  for (const r of rules) if (r.re.test(path)) return r.cls;
  return 'dev';
}

/** Only application, configuration and documentation files are released. */
export const RELEASED = new Set(['app', 'config', 'docs']);

/**
 * The TMRKZ folder inside what was chosen: the shallowest folder holding the release rules (the administrator may choose the
 * TMRKZ folder itself or the folder that contains it). Paths come back relative to it.
 */
export function rootOf(paths: readonly string[]): string | null {
  let best: string | null = null;
  for (const p of paths) {
    if (p === RULES_PATH || p.endsWith('/' + RULES_PATH)) {
      const prefix = p.slice(0, p.length - RULES_PATH.length);
      if (best === null || prefix.split('/').length < best.split('/').length) best = prefix;
    }
  }
  return best;
}

export function underRoot<T>(files: Map<string, T>, prefix: string): Map<string, T> {
  if (!prefix) return files;
  const out = new Map<string, T>();
  for (const [p, f] of files) if (p.startsWith(prefix)) out.set(p.slice(prefix.length), f);
  return out;
}

/** The lines of MANIFEST.tsv (class, sha256, size, path), sorted by path as make-release.sh does. */
export function manifestText(rows: { cls: string; sha: string; size: number; path: string }[]): string {
  return [...rows].sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0))
    .map((r) => `${r.cls}\t${r.sha}\t${r.size}\t${r.path}\n`).join('');
}

function stamp(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getUTCFullYear()}${p(d.getUTCMonth() + 1)}${p(d.getUTCDate())}-${p(d.getUTCHours())}${p(d.getUTCMinutes())}${p(d.getUTCSeconds())}`;
}

/** RELEASE.json of an unsigned release whose list the browser built (format 1, as make-release.sh writes it). */
export function releaseJson(manifest: string, rulesText: string, files: number, bytes: number, now = new Date()): string {
  const enc = new TextEncoder();
  return JSON.stringify({
    format: 1, release: stamp(now) + '-unsigned', createdAt: now.toISOString().replace(/\.\d{3}Z$/, 'Z'), commit: '', localChanges: true,
    files, bytes, manifestSha256: sha256Bytes(enc.encode(manifest)), rulesSha256: sha256Bytes(enc.encode(rulesText)), builtBy: 'browser',
  });
}

/** Reads the chosen folder and builds its release list; reports progress per file. */
export async function buildRelease(files: Map<string, File>, onProgress?: (done: number, total: number) => void): Promise<{ release: string; manifest: string; files: number }> {
  const rulesFile = files.get(RULES_PATH);
  if (!rulesFile) throw new Error('لم يُعثر على مجلد TMRKZ في المجلد المختار: اختر مجلد التحديث نفسه (فيه backend و frontend و ops).');
  const rulesText = await rulesFile.text();
  const rules = parseRules(rulesText);
  const candidates = [...files.entries()].filter(([p]) => RELEASED.has(classify(p, rules)));
  const rows: { cls: string; sha: string; size: number; path: string }[] = [];
  let bytes = 0;
  for (let i = 0; i < candidates.length; i++) {
    const [path, file] = candidates[i];
    rows.push({ cls: classify(path, rules), sha: await sha256File(file), size: file.size, path });
    bytes += file.size;
    onProgress?.(i + 1, candidates.length);
  }
  const manifest = manifestText(rows);
  return { release: releaseJson(manifest, rulesText, rows.length, bytes), manifest, files: rows.length };
}
