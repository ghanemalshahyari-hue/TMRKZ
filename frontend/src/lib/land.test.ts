import { describe, expect, it } from 'vitest';
import type { LandInside } from '../api/client';
import { buildingCount, landText } from './land';

const base: LandInside = { areaM2: 1_000_000, coveredPct: 100, buildings: 0, partly: 0, builtM2: 0, roads: [], names: [], shapes: { type: 'FeatureCollection', features: [] }, source: 'x', release: '2026-12-16.0' };

describe('buildings and roads in words (ADR-157)', () => {
  it('counts as Arabic does', () => {
    expect([1, 2, 5, 10, 11, 42, 103].map(buildingCount).map((s) => s.replace(/[\d٠-٩]+/, '#'))).toEqual(['مبنى واحد', 'مبنيان', '# مبانٍ', '# مبانٍ', '# مبنى', '# مبنى', '# مبانٍ']);
  });
  it('never says there is no building, only that none is recorded', () => {
    const t = landText(base);
    expect(t.found).toBe(false);
    expect(t.title).toContain('مسجلة');
    expect(landText({ ...base, roads: [{ kind: 'T', metres: 300 }] }).title).toContain('ولا مبانٍ مسجلة');
  });
  it('says the share of the area and the kinds of road', () => {
    const t = landText({ ...base, buildings: 3, partly: 1, builtM2: 50_000, roads: [{ kind: 'M', metres: 1500 }, { kind: 'S', metres: 0.4 }] });
    expect(t.rows.map((r) => r[0])).toEqual(['المباني', 'مساحة المباني', 'الطرق', '— رئيسية']);
    expect(t.rows[1][1]).toContain('٪');
  });
  it('knows nothing outside the country, and says when the shapes are left out', () => {
    expect(landText({ ...base, coveredPct: 0 }).title).toContain('لا بيانات');
    expect(landText({ ...base, coveredPct: 60, shapes: null }).notes).toHaveLength(2);
  });
});
