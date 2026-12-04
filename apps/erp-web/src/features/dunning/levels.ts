/** The first problem with the drafts, checked before saving (the server checks the same and more). */
export function levelsProblem(levels: { name: string; days: string; min: string }[]): string {
  if (!levels.length) return 'Keep at least one level.';
  const names = new Set<string>();
  for (const [i, l] of levels.entries()) {
    const label = `Level ${i + 1}`;
    if (!l.name.trim()) return `${label} needs a name.`;
    const name = l.name.trim().toLowerCase();
    if (names.has(name)) return `Two levels are called ${l.name.trim()}.`;
    names.add(name);
    const days = Number(l.days);
    if (l.days === '' || !Number.isInteger(days) || days < 1)
      return `${label}: days overdue must be a whole number from 1.`;
    if (i > 0 && days <= Number(levels[i - 1].days))
      return `${label}: days overdue must be more than level ${i}'s (${levels[i - 1].days}).`;
    if (l.min === '' || !(Number(l.min) >= 0)) return `${label}: the minimum amount must be zero or more.`;
  }
  return '';
}
