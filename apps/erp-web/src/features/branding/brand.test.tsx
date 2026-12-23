import { renderToStaticMarkup } from 'react-dom/server';
import { Building2, Factory } from 'lucide-react';
import { describe, expect, it } from 'vitest';
import type { OperatorUser, SubscriptionEntitlements, User } from '../../lib/api';
import { receiptPrinterTestHtml } from '../pos/receipt';
import {
  brandCaption,
  brandOf,
  monogram,
  PLATFORM_NAME,
  platformBrand,
  POWERED_BY,
  workspaceIcon,
} from './brand';
import { SignInBrand, SignInFoot, WorkspaceBrand } from './WorkspaceBrand';

const LOGO = 'data:image/png;base64,iVBORw0KGgo=';

function user(overrides: Partial<User> = {}, modules?: string[]): User {
  return {
    id: 'u1',
    name: 'Kamal',
    email: 'kamal@example.test',
    role: 'ADMIN',
    tenant: { id: 't1', name: 'Cafe Aroma', currency: 'LKR', demo: false },
    branding: { accentColor: null, logo: null },
    theme: {},
    entitlements: modules ? ({ modules } as SubscriptionEntitlements) : undefined,
    ...overrides,
  } as User;
}

const operator = {
  id: 'op',
  name: 'Operator',
  email: 'op@example.test',
  kind: 'OPERATOR',
  role: 'PLATFORM_OPERATOR',
  tenant: { id: null, name: 'the DexLanka platform', currency: null, demo: false },
} as OperatorUser;

describe('MB-3b workspace brand', () => {
  it('uses the platform default without a session, for operators and for workspaces without branding', () => {
    expect(brandOf(null)).toBe(platformBrand);
    expect(brandOf(operator)).toBe(platformBrand);
    expect(brandOf(user())).toBe(platformBrand);
    expect(platformBrand.title).toContain(PLATFORM_NAME);
  });

  it('names a branded workspace after itself, with its logo or a monogram, and never the vendor', () => {
    const logo = brandOf(user({ branding: { accentColor: null, logo: LOGO } }));
    expect(logo).toEqual({ product: 'Cafe Aroma', title: 'Cafe Aroma', mark: LOGO, workspace: true });

    const accent = brandOf(user({ branding: { accentColor: '#0055AA', logo: null } }));
    expect(accent.workspace).toBe(true);
    expect(accent.mark).toBe(monogram('Cafe Aroma', '#0055AA'));
    expect(decodeURIComponent(accent.mark)).toContain('fill="#0055aa"');

    const themed = brandOf(user({ theme: { radius: 4 } }));
    expect(themed.product).toBe('Cafe Aroma');
    for (const brand of [logo, accent, themed]) expect(JSON.stringify(brand)).not.toContain(PLATFORM_NAME);
  });

  it('escapes the monogram letter and falls back to a neutral colour', () => {
    const svg = decodeURIComponent(monogram('<script>', 'not-a-colour'));
    expect(svg).toContain('>&lt;</text>');
    expect(svg).not.toContain('<script');
    expect(svg).toContain('fill="#475467"');
    expect(decodeURIComponent(monogram('ශ්‍රී ලංකා'))).toContain('>ශ</text>');
  });

  it('renders the sidebar brand from the workspace and drops the platform caption', () => {
    const branded = renderToStaticMarkup(
      <WorkspaceBrand user={user({ branding: { accentColor: '#123456', logo: null } })} caption />,
    );
    expect(branded).toContain('Cafe Aroma');
    expect(branded).not.toMatch(/Dex|MANUFACTURING|CONNECTED/);

    const plain = renderToStaticMarkup(<WorkspaceBrand user={user()} caption />);
    expect(plain).toContain('<span>Dex</span>Lanka');
    expect(plain).toContain('MANUFACTURING, CONNECTED.');
  });

  it('keeps manufacturing wording and the factory icon to clients with the Manufacturing module', () => {
    const retail = user({}, ['CORE', 'POS', 'FINANCE', 'INVENTORY']);
    const factory = user({}, ['CORE', 'MANUFACTURING']);
    expect(brandCaption(retail)).toBe('BUSINESS, CONNECTED.');
    expect(brandCaption(factory)).toBe('MANUFACTURING, CONNECTED.');
    expect(workspaceIcon(retail)).toBe(Building2);
    expect(workspaceIcon(factory)).toBe(Factory);
    expect(renderToStaticMarkup(<WorkspaceBrand user={retail} caption />)).not.toContain('MANUFACTURING');
  });

  it('shows the workspace on sign-in steps with a "Powered by" line, and the platform mark otherwise', () => {
    const brand = brandOf(user({ branding: { accentColor: null, logo: LOGO } }));
    const html = renderToStaticMarkup(
      <>
        <SignInBrand brand={brand} />
        <SignInFoot brand={brand} />
      </>,
    );
    expect(html).toContain('Cafe Aroma');
    expect(html).toContain(LOGO);
    expect(html).toContain(POWERED_BY);
    expect(html).not.toContain('MANUFACTURING PRO');

    const platform = renderToStaticMarkup(<SignInBrand brand={platformBrand} />);
    expect(platform).toContain('MANUFACTURING PRO');
  });

  it('prints no vendor name on the receipt printer test', () => {
    expect(receiptPrinterTestHtml('Till 1', 80)).not.toMatch(/dexlanka/i);
  });
});
