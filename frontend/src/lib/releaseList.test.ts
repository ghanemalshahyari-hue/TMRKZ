import { describe, expect, it } from 'vitest';
import { classify, globToRegExp, manifestText, parseRules, releaseJson, rootOf, underRoot } from './releaseList';
import { sha256Bytes } from './sha256';

const RULES = `# comment
protected .env
protected data/**
protected docker-compose.*.yml
dev backend/src/test/**
dev tests/**
config docker-compose.yml
app backend/**
app frontend/**
app ops/**
app start.sh
docs docs/**
`;

describe('the release list built in the browser (ADR-128)', () => {
  it('globs read as make-release.sh reads them', () => {
    expect(globToRegExp('backend/**').test('backend/src/main/A.java')).toBe(true);
    expect(globToRegExp('backend/**').test('backend')).toBe(true);
    expect(globToRegExp('docker-compose.*.yml').test('docker-compose.dc-hosts.yml')).toBe(true);
    expect(globToRegExp('docker-compose.*.yml').test('docker-compose.yml')).toBe(false);
    expect(globToRegExp('**/x.txt').test('a/b/x.txt')).toBe(true);
    expect(globToRegExp('**/x.txt').test('x.txt')).toBe(true);
  });

  it('the first matching rule decides; unnamed paths are development files', () => {
    const rules = parseRules(RULES);
    expect(classify('backend/src/test/X.java', rules)).toBe('dev');
    expect(classify('backend/src/main/X.java', rules)).toBe('app');
    expect(classify('docker-compose.yml', rules)).toBe('config');
    expect(classify('docker-compose.dc-hosts.yml', rules)).toBe('protected');
    expect(classify('data/db/PG_VERSION', rules)).toBe('protected');
    expect(classify('.env', rules)).toBe('protected');
    expect(classify('README-old.md', rules)).toBe('dev');
  });

  it('finds the TMRKZ folder inside the chosen one, the shallowest first', () => {
    const paths = ['TMRKZ/ops/update/managed-paths.conf', 'TMRKZ/start.sh', '2_FIRST/TMRKZ/ops/update/managed-paths.conf', 'START_HERE.txt'];
    expect(rootOf(paths)).toBe('TMRKZ/');
    expect(rootOf(['ops/update/managed-paths.conf', 'start.sh'])).toBe('');
    expect(rootOf(['START_HERE.txt'])).toBeNull();
    const m = underRoot(new Map(paths.map((p) => [p, p])), 'TMRKZ/');
    expect([...m.keys()].sort()).toEqual(['ops/update/managed-paths.conf', 'start.sh']);
  });

  it('the list is sorted by path and RELEASE.json names its checksum', () => {
    const manifest = manifestText([
      { cls: 'app', sha: 'b'.repeat(64), size: 2, path: 'start.sh' },
      { cls: 'app', sha: 'a'.repeat(64), size: 1, path: 'backend/pom.xml' },
    ]);
    expect(manifest.split('\n')[0]).toBe('app\t' + 'a'.repeat(64) + '\t1\tbackend/pom.xml');
    const json = JSON.parse(releaseJson(manifest, RULES, 2, 3, new Date('2026-11-30T05:06:07.123Z')));
    expect(json.release).toBe('20261130-050607-unsigned');
    expect(json.createdAt).toBe('2026-11-30T05:06:07Z');
    expect(json.manifestSha256).toBe(sha256Bytes(new TextEncoder().encode(manifest)));
    expect(json.files).toBe(2);
  });
});
