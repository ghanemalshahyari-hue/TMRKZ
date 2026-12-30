const KEY = 'tmrkz-add-user';

/** From another page: «إضافة مستخدم» in this unit, on «إدارة الصلاحيات والوحدات» (kept in this tab only, read once). */
export function openAddUser(unit: { id: string; name: string }) {
  sessionStorage.setItem(KEY, JSON.stringify({ id: unit.id, name: unit.name }));
  location.hash = '#permissions';
}

export function takeAddUser(): { id: string; name: string } | null {
  const v = sessionStorage.getItem(KEY);
  if (!v) return null;
  sessionStorage.removeItem(KEY);
  return JSON.parse(v);
}
