import { describe, expect, it } from 'vitest';
import { byTopic } from './helpTopics';

const doc = (name: string, type: string, screen: string | null) => ({ resource: 'tmrkz://okf/' + type + '/' + name, title: name, type, screen });

describe('the guides by topic', () => {
  const docs = [doc('home', 'how-to', 'home'), doc('overview', 'concept', null), doc('roles', 'reference', null), doc('restationing', 'how-to', 'restationing'),
    doc('map-cannot-draw', 'troubleshooting', 'home'), doc('something', 'how-to', null)];
  it('puts every guide in one topic, the start first and problems near the end', () => {
    const t = byTopic(docs);
    expect(t.map((x) => x.title)).toEqual(['البداية', 'طلبات التمركز', 'الصلاحيات', 'عند ظهور مشكلة', 'شروح أخرى']);
    expect(t[0].docs.map((d) => d.title)).toEqual(['overview', 'home']);
    expect(t.flatMap((x) => x.docs)).toHaveLength(docs.length);
  });
  it('the guides of the screen in front come first', () => {
    expect(byTopic(docs, 'restationing')[0]).toMatchObject({ title: 'هذه الشاشة', docs: [{ title: 'restationing' }] });
  });
});
