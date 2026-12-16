import { renderToReadableStream } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import { LocaleProvider } from '../i18n/LocaleProvider';
import { MotionProvider } from '../../motion/motion';
import { ActivationLink } from './ActivationLink';
import { activationLinkForm, provisionForm } from './api';
import type { AdminActivation, ProvisionedWorkspace, WorkspaceDetail } from './api';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

const origin = 'https://erp.example.test';

async function render(access: AdminActivation) {
  const stream = await renderToReadableStream(
    <MotionProvider>
      <LocaleProvider>
        <ActivationLink access={access} origin={origin} onClose={() => {}} />
      </LocaleProvider>
    </MotionProvider>,
  );
  await stream.allReady;
  return new Response(stream).text();
}

const workspace = {
  id: 'tenant-1',
  name: 'Cafe Aroma',
  firstAdmin: { name: 'Owner', email: 'owner@aroma.example', canResendPassword: true },
} as WorkspaceDetail;

describe('operator activation link (V97)', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} }));
  afterEach(() => vi.unstubAllGlobals());

  it('shows the absolute link once with a copy button, expiry and hand-over warning', async () => {
    const html = await render({
      adminEmail: 'owner@aroma.example',
      activation: { path: '/activate#token=tok-123', expiresAt: '2026-12-17T04:30:00Z' },
    });
    expect(html).toContain(`value="${origin}/activate#token=tok-123"`);
    expect(html).toContain('Copy link');
    expect(html).toContain('2026');
    expect(html).toContain('separate channel');
    expect(html).toContain('works once and expires in 24 hours');
    expect(html).toContain('You will not see');
    expect(html).not.toContain('type="password"');
    expect(html.toLowerCase()).not.toContain('temporary password');
  });

  it('explains that a replayed request needs a new link', async () => {
    const html = await render({ adminEmail: 'owner@aroma.example', activation: null });
    expect(html).toContain('Issue new activation link');
    expect(html).not.toContain('Copy link');
    expect(html).not.toContain('<input');
  });

  it('does not show a link that points to another origin', async () => {
    const html = await render({
      adminEmail: 'owner@aroma.example',
      activation: { path: 'https://evil.example/activate#token=x', expiresAt: '2026-12-17T04:30:00Z' },
    });
    expect(html).not.toContain('evil.example');
    expect(html).not.toContain('Copy link');
  });
});

describe('operator activation contract', () => {
  beforeEach(() => vi.mocked(request).mockReset());

  it('passes the provisioning response, with its activation link, to the dialog', async () => {
    const response: ProvisionedWorkspace = {
      id: 'tenant-1',
      name: 'Cafe Aroma',
      planCode: 'STARTER',
      trialEndsOn: null,
      adminId: 'admin-1',
      adminEmail: 'owner@aroma.example',
      activation: { path: '/activate#token=tok', expiresAt: '2026-12-17T04:30:00Z' },
    };
    vi.mocked(request).mockResolvedValueOnce(response);
    const issued = vi.fn();
    const form = provisionForm([], [], issued);
    await form.run(
      {
        name: 'Cafe Aroma',
        location: '',
        currency: 'lkr',
        taxRegime: 'lk',
        planCode: 'STARTER',
        industryPackage: '',
        trialEndsOn: '',
        adminName: 'Owner',
        adminEmail: 'owner@aroma.example',
      },
      'key-1',
    );
    expect(vi.mocked(request).mock.calls[0][0]).toBe('/operator/workspaces');
    expect(issued).toHaveBeenCalledWith(response);
    expect(Object.keys(response)).not.toContain('temporaryPassword');
  });

  it('issues a new activation link with the reason and the idempotency key', async () => {
    const response: AdminActivation = { adminEmail: 'owner@aroma.example', activation: null };
    vi.mocked(request).mockResolvedValueOnce(response);
    const issued = vi.fn();
    const form = activationLinkForm(workspace, issued);
    expect(form.title).toBe('Issue new activation link');
    expect(form.description).toContain('stops working');
    expect(form.fields.map((field) => field.name)).toEqual(['reason']);
    await form.run({ reason: '  Lost the first link  ' }, 'key-2');
    expect(vi.mocked(request)).toHaveBeenCalledWith(
      '/operator/workspaces/tenant-1/activation-link',
      { reason: 'Lost the first link' },
      'key-2',
    );
    expect(issued).toHaveBeenCalledWith(response);
  });
});
