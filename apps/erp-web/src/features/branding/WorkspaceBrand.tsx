import { text } from '../../lib/format';
import type { User } from '../../lib/api';
import './branding.css';

export function WorkspaceBrand({ user, caption }: { user: User; caption?: boolean }) {
  const logo = user.branding?.logo;
  const branded = logo || user.branding?.accentColor;
  return (
    <>
      <img className="workspace-brand-image" src={logo || '/favicon.svg'} alt="" />
      <div className="workspace-brand-label">
        {branded ? (
          <div className="brand workspace-company-brand">{text(user.tenant.name)}</div>
        ) : (
          <div className="brand">
            <span>Dex</span>Lanka<span className="pro-label">PRO</span>
          </div>
        )}
        {caption && (
          <div className="brand-caption">{branded ? 'DexLanka Pro' : 'MANUFACTURING, CONNECTED.'}</div>
        )}
      </div>
    </>
  );
}
