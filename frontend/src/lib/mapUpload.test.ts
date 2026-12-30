import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, api } from '../api/client';
import { firstName, uploadMap, usefulFiles, type Chosen } from './mapUpload';

const f = (path: string, size = 3): Chosen => ({ path, file: new File([new Uint8Array(size)], path.split('/').pop()!, { lastModified: 5 }) });
afterEach(() => vi.restoreAllMocks());

describe('uploading a map', () => {
  it('takes from a folder only what can be a map, and names it after the folder', () => {
    const all = [f('خرائط/50k/a.tif'), f('خرائط/50k/a.tfw'), f('خرائط/readme.docx'), f('خرائط/.DS_Store'), f('خرائط/7/80/52.pbf'), f('__MACOSX/a.tif')];
    expect(usefulFiles(all).map((x) => x.path)).toEqual(['خرائط/50k/a.tif', 'خرائط/50k/a.tfw', 'خرائط/7/80/52.pbf']);
    expect(firstName(all)).toBe('خرائط');
    expect(firstName([f('My_map.tar.gz')])).toBe('My map');
  });

  it('goes on from what the server has, waits out a cut and then finishes', async () => {
    vi.spyOn(api, 'beginMapUpload').mockResolvedValue({ id: 'u', name: 'x', files: 1, totalBytes: 10, doneBytes: 4, received: [4], partBytes: 4, replaces: null, updatedAt: '' });
    let cut = true;
    const sent: number[] = [];
    vi.spyOn(api, 'sendMapPart').mockImplementation(async (_u, _i, at, part) => {
      if (cut) {
        cut = false;
        throw new ApiError(0, { code: 'NETWORK', message: 'x' });
      }
      sent.push(at);
      return { received: at + part.size };
    });
    const done = vi.spyOn(api, 'finishMapUpload').mockResolvedValue({ id: 'm' });
    const seen: string[] = [];
    await expect(uploadMap([f('a.pmtiles', 10)], 'x', null, new AbortController().signal, (p) => seen.push(p.done + (p.waiting ? '…' : '')))).resolves.toBe('m');
    expect(sent).toEqual([4, 8]);
    expect(seen).toEqual(['4', '4…', '8', '10']);
    expect(done).toHaveBeenCalledOnce();
  });
});
