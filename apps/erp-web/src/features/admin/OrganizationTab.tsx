import { useQueryClient } from '@tanstack/react-query';
import { ArrowUpRight, Factory, Wifi } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Badge, Panel } from '../../components';
import { fmt, labelState, text } from '../../lib/format';
import { AppStyleSettings } from '../../app/AppStyleSettings';
import { MotionSettings } from '../../motion/motion';
import { useLocale } from '../i18n/LocaleProvider';
import { BrandingForm } from '../branding/BrandingForm';
import { defaultAppearance } from '../branding/branding';
import { ThemeForm } from '../branding/ThemeForm';
import { writeBlock } from '../subscription/subscription';
import { localeNames, locales, resolveLocale } from '../i18n/locale';

/** Organization settings, connectivity and the motion preference (everyone sees it; ADMIN edits). */
export function OrganizationTab() {
  const qc = useQueryClient();
  const { can, postForm, user } = useWorkspace();
  const data = useStateData();
  const { locale, setLocale, t } = useLocale();
  return (
    <>
      <div className="settings-grid">
        <Panel
          title="Organization"
          subtitle="Current operational workspace"
          action={
            can() && (
              <button
                className="text-button"
                onClick={() =>
                  postForm('Organization settings', '/organization', [
                    {
                      name: 'name',
                      label: 'Organization name',
                      defaultValue: text(data.company.name),
                    },
                    {
                      name: 'factoryName',
                      label: 'Factory name',
                      defaultValue: text(data.factories[0]?.name),
                    },
                    {
                      name: 'location',
                      label: 'Factory location',
                      defaultValue: text(data.factories[0]?.location),
                    },
                  ])
                }
              >
                Edit settings
                <ArrowUpRight size={13} />
              </button>
            )
          }
        >
          <div className="settings-body">
            <div className="organization-card">
              <span className="workspace-logo large">
                <Factory size={24} />
              </span>
              <div>
                <strong>{text(data.company.name)}</strong>

                <Badge value={data.company.demo ? 'DEMO' : 'PRODUCTION'} />
              </div>
            </div>
            <dl>
              <dt>Factory</dt>
              <dd>{text(data.factories[0]?.name)}</dd>
              <dt>Location</dt>
              <dd>{text(data.factories[0]?.location)}</dd>
              <dt>Base currency</dt>
              <dd>{text(data.company.currency)}</dd>
              <dt>Deployment</dt>
              <dd>Local server · PostgreSQL</dd>
              <dt>Current role</dt>
              <dd>{labelState(user.role)}</dd>
            </dl>
            <label className="field">
              <span>{t('settings.language')}</span>
              <select
                value={locale}
                onChange={(event) => setLocale(resolveLocale(event.currentTarget.value))}
              >
                {locales.map((code) => (
                  <option key={code} value={code} lang={code}>
                    {localeNames[code]}
                  </option>
                ))}
              </select>
              <em>{t('settings.languageScope')}</em>
            </label>
          </div>
        </Panel>
        <Panel
          title="Synchronization & connectivity"
          subtitle="Local transactions are durable; cloud synchronization is not configured"
        >
          <div className="settings-body">
            <div className="sync-state">
              <Wifi size={22} />
              <div>
                <strong>Local server connected</strong>
                <span>Cloud synchronization: not configured</span>
              </div>
            </div>
            <dl>
              <dt>Durable local events</dt>
              <dd>{fmt(data.sync.local_events)}</dd>
              <dt>Cloud acknowledgements</dt>
              <dd>0</dd>
              <dt>Last cloud sync</dt>
              <dd>Not connected</dd>
              <dt>Authoritative writer</dt>
              <dd>This local deployment</dd>
            </dl>
            <p className="settings-note">
              Internet-free operations require this server and database to remain available. Browser-only
              offline posting and cloud reconciliation are future milestones.
            </p>
          </div>
        </Panel>
      </div>
      {can() && (
        <Panel title="Workspace appearance">
          <div className="settings-body">
            <BrandingForm
              appearance={user.branding ?? defaultAppearance}
              endpoint="/admin/workspace-branding"
              blocked={writeBlock(data.licence, user.entitlements)}
              onSaved={() => qc.invalidateQueries({ queryKey: ['user'] })}
            />
          </div>
        </Panel>
      )}
      {can() && (
        <Panel
          title="Workspace theme"
          subtitle="Colors, fonts, sizes and layout for everyone in this workspace"
        >
          <div className="settings-body">
            <ThemeForm
              blocked={writeBlock(data.licence, user.entitlements)}
              onSaved={() => qc.invalidateQueries({ queryKey: ['user'] })}
            />
          </div>
        </Panel>
      )}
      <AppStyleSettings />
      <MotionSettings />
    </>
  );
}
