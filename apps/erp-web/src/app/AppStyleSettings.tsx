import { Smartphone } from 'lucide-react';
import { APP_STYLE_LABELS, APP_STYLES, setAppStyle, usePlatform } from './platform';
import type { AppStyle, Platform } from './platform';

const deviceNames: Record<Platform, string> = {
  ios: 'an iPhone or iPad',
  android: 'an Android phone or tablet',
  desktop: 'a computer',
};

const styleNames: Record<Platform, string> = {
  ios: 'iOS glass',
  android: 'Android',
  desktop: 'Classic',
};

/** Settings → Appearance: the app style of this device (kept in this browser only, for every account). */
export function AppStyleSettings() {
  const { style, detected, platform, native } = usePlatform();
  return (
    <section className="panel motion-settings-panel app-style-panel">
      <div className="panel-heading">
        <div>
          <h2>Appearance</h2>
          <p>Look and feel of the app on phones and tablets.</p>
        </div>
        <Smartphone size={18} />
      </div>
      <div className="motion-settings-body">
        <div className="motion-setting-copy">
          <span className="motion-setting-icon">
            <Smartphone size={21} />
          </span>
          <div>
            <strong>{styleNames[platform]} style is selected</strong>
            <p>
              Automatic follows the device: this is {deviceNames[detected]}. iOS glass and Android apply on
              phones, tablets and windows up to 1024 px wide; Classic keeps the standard look everywhere.
              {platform !== 'desktop' && !native && ' Narrow this window to see it here.'}
            </p>
          </div>
        </div>
        <label className="field">
          <span>App style</span>
          <select
            aria-label="App style"
            value={style}
            onChange={(event) => setAppStyle(event.target.value as AppStyle)}
          >
            {APP_STYLES.map((value) => (
              <option key={value} value={value}>
                {APP_STYLE_LABELS[value]}
              </option>
            ))}
          </select>
        </label>
      </div>
    </section>
  );
}
