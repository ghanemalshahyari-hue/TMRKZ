/** An Arabic count with its noun in the form the number asks for: دقيقتين، 5 دقائق، 16 يوماً. One and two are said without a figure. */
export function counted(n: number, one: string, two: string, few: string, many: string): string {
  if (n === 1) return one;
  if (n === 2) return two;
  const tail = n % 100;
  return `${n} ${tail >= 3 && tail <= 10 ? few : many}`;
}

/** «منذ 16 يوماً»: how long something has been in the state shown beside it. */
export function since(when: string, now = Date.now()): string {
  const min = Math.floor((now - new Date(when).getTime()) / 60_000);
  if (min < 1) return 'منذ قليل';
  if (min < 60) return 'منذ ' + counted(min, 'دقيقة', 'دقيقتين', 'دقائق', 'دقيقة');
  const h = Math.floor(min / 60);
  if (h < 24) return 'منذ ' + counted(h, 'ساعة', 'ساعتين', 'ساعات', 'ساعة');
  return 'منذ ' + counted(Math.floor(h / 24), 'يوم', 'يومين', 'أيام', 'يوماً');
}
