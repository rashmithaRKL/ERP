import type { CompanyMembership, User } from '../lib/api';

/** MB-28a: the companies the switcher offers; empty (no switcher) unless the user is a member of more than one. */
export function switchableCompanies(user: Pick<User, 'companies'>): CompanyMembership[] {
  const companies = user.companies ?? [];
  return companies.length > 1 ? companies : [];
}

/** `MAIN · DexLanka Plastics` */
export function companyLabel(company: { code: string; name: string }) {
  return `${company.code} · ${company.name}`;
}
