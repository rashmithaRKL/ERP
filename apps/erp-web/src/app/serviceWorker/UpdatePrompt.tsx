import { useState, useSyncExternalStore } from 'react';
import { pendingUpdate, subscribeUpdate } from './register';
import './updatePrompt.css';

/** V123: "New version available": the new build takes over only when the user reloads. */
export function UpdatePrompt() {
  const apply = useSyncExternalStore(subscribeUpdate, pendingUpdate, () => null);
  const [later, setLater] = useState<unknown>(null);
  if (!apply || later === apply) return null;
  return (
    <div className="update-prompt" role="status">
      <span>A new version of the workspace is ready. Finish the sale or form you are on, then reload.</span>
      <button type="button" className="button secondary" onClick={() => setLater(apply)}>
        Later
      </button>
      <button type="button" className="button primary" onClick={apply}>
        Reload
      </button>
    </div>
  );
}
