/** A unit as «الموقف العملياتي» draws its deployment areas. */
export type AreaUnit = { id: string; code: string; name: string; primary?: unknown; alternative?: unknown };

type Geom = { type?: string; coordinates?: unknown } | null | undefined;
const polygonal = (g: unknown): g is GeoJSON.Polygon | GeoJSON.MultiPolygon => {
  const t = (g as Geom)?.type;
  return t === 'Polygon' || t === 'MultiPolygon';
};

/**
 * The deployment areas on the map: one unit's, or every unit's at a chosen camp (owner, 18 Dec 2026: «choosing the unit or the camp
 * on the map must show its stationing and all its data, the deployment area too»). Each area carries its unit's name, so several units'
 * areas at one camp can be told apart and a click on one opens that unit.
 */
export function areaFeatures(units: readonly AreaUnit[]): GeoJSON.Feature[] {
  const out: GeoJSON.Feature[] = [];
  for (const u of units) {
    const name = u.name || u.code;
    for (const [role, g, word] of [['PRIMARY', u.primary, 'الرئيسية'], ['SUB', u.alternative, 'الفرعية']] as const) {
      if (!polygonal(g)) continue;
      out.push({ type: 'Feature', geometry: g, properties: { role, unitId: u.id, unitCode: u.code, unitName: u.name, label: name + '\n' + 'منطقة الانتشار ' + word } });
    }
  }
  return out;
}

/** A camp clicked on the map: with one unit it opens that unit, with several the camp (its card lists them and the map shows their areas). */
export const openOnClick = (unitIds: readonly string[] | null): 'unit' | 'site' | 'wait' =>
  unitIds === null ? 'wait' : unitIds.length === 1 ? 'unit' : 'site';
