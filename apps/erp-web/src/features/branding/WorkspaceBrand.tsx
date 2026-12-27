import type { User } from '../../lib/api';
import { brandCaption, brandOf, POWERED_BY } from './brand';
import type { Brand } from './brand';
import './branding.css';
import { useLocale } from '../i18n/LocaleProvider';

export function WorkspaceBrand({ user, caption }: { user: User; caption?: boolean }) {
  const brand = brandOf(user);
  return (
    <>
      <img className="workspace-brand-image" src={brand.mark} alt="" />
      <div className="workspace-brand-label">
        {brand.workspace ? (
          <div className="brand workspace-company-brand">{brand.product}</div>
        ) : (
          <div className="brand">
            <span>Dex</span>Lanka<span className="pro-label">PRO</span>
          </div>
        )}
        {caption && !brand.workspace && <div className="brand-caption">{brandCaption(user)}</div>}
      </div>
    </>
  );
}

/**
 * The brand block and closing line of the sign-in style pages (sign-in, activation, two-step, password change).
 * `login-story` lays out its first `div` as the brand and its second as the message, so the brand is one `div`.
 */
export function SignInBrand({ brand }: { brand: Brand }) {
  if (!brand.workspace)
    return (
      <>
        <div className="brand">
          <span>Dex</span>Lanka
        </div>
        <span className="login-eyebrow">MANUFACTURING PRO</span>
      </>
    );
  return (
    <div className="brand sign-in-brand">
      <img src={brand.mark} alt="" />
      <strong>{brand.product}</strong>
    </div>
  );
}

export function SignInFoot({ brand }: { brand: Brand }) {
  const { t } = useLocale();
  return (
    <span className="login-foot">{brand.workspace ? POWERED_BY : t('Precision in every process.')}</span>
  );
}
