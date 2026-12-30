import { describe, expect, it } from 'vitest';
import { linesOf, needsPicture, openedHere } from './filePages';

const at = (str: string, x: number, y: number, width = str.length * 5) => ({ str, transform: [10, 0, 0, 10, x, y], width, height: 10 });

describe('filePages: the words of a PDF page', () => {
  it('reads an Arabic table right to left with its columns', () => {
    expect(linesOf([at('الاسم', 400, 700), at('خط العرض', 250, 700), at('خط الطول', 100, 700), at('موقع أ', 400, 680), at('24.4539', 250, 680), at('54.3773', 100, 680)])).toBe(
      'الاسم | خط العرض | خط الطول\nموقع أ | 24.4539 | 54.3773',
    );
  });
  it('keeps numbers standing together in their own order inside an Arabic line', () => {
    expect(linesOf([at('الموقع', 200, 700, 30), at('24.4539,', 100, 700, 40), at('54.3773', 145, 700, 35)])).toContain('24.4539, 54.3773');
  });
  it('joins an Arabic word written letter by letter, and keeps the space between two words', () => {
    // «مخزن الھلال» as Edge writes it: every letter its own piece, right to left
    const letters = ['م', 'خ', 'ز', 'ن', ' ', 'ا', 'ل', 'ھ', 'ﻼ', 'ل'];
    expect(linesOf(letters.map((c, i) => at(c, 300 - i * 5, 700, 5)))).toBe('مخزن الهلال');
  });
  it('reads a Latin line left to right, a split word unbroken', () => {
    expect(linesOf([at('Lat', 100, 700, 15), at('itude', 115, 700, 25), at('24.45', 200, 700)])).toBe('Latitude | 24.45');
  });
});

describe('filePages: when the picture of a page is needed', () => {
  const OPS = { save: 1, restore: 2, transform: 3, constructPath: 4, paintImageXObject: 5 };
  const words = 'كلمات '.repeat(40);
  const page = { w: 600, h: 800 };
  it('for a page of almost no words, and for a large picture', () => {
    expect(needsPicture('', { fn: [], args: [] }, page, OPS)).toBe(true);
    expect(needsPicture(words, { fn: [1, 3, 5, 2], args: [null, [500, 0, 0, 400, 0, 0], null, null] }, page, OPS)).toBe(true);
  });
  it('not for a logo beside full text', () => {
    expect(needsPicture(words, { fn: [1, 3, 5, 2], args: [null, [60, 0, 0, 60, 0, 0], null, null] }, page, OPS)).toBe(false);
  });
  it('knows which files the browser opens', () => {
    expect([openedHere('a.PDF'), openedHere('a.jpg'), openedHere('a.docx')]).toEqual([true, true, false]);
  });
});
