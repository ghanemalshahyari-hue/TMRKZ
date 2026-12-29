import { describe, expect, it } from 'vitest';
import { leavesTo } from './unsaved';

describe('leaving a request that is not saved', () => {
  it('asks for another page of the application only', () => {
    expect(leavesTo('#restationing', '#restationing/new?purpose=RESTATIONING')).toBe('#restationing');
    expect(leavesTo('#home', '#restationing/new')).toBe('#home');
    expect(leavesTo('#home', '#home')).toBeNull();
    expect(leavesTo('#main', '#home')).toBeNull();
    expect(leavesTo('#', '#home')).toBeNull();
    expect(leavesTo('/docs/', '#home')).toBeNull();
    expect(leavesTo(null, '#home')).toBeNull();
  });
});
