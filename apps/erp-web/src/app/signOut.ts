import {
  OFFLINE_QUEUE_SESSION_ENDING,
  OFFLINE_QUEUE_SESSION_RESUMED,
} from '../features/offline/OfflineQueueProvider';
import { request } from '../lib/api';
import type { Session } from '../lib/api';
import { endBrowserSession } from '../lib/browserStorage';
import { SIGN_IN_PATH } from './session';

/**
 * Ends the session and opens the sign-in page, also in the demo (where a reload elsewhere would sign a persona in
 * again). The offline queue pauses first and resumes if the server refuses; the account's browser data is removed.
 */
export async function signOut(user: Session) {
  window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_ENDING));
  try {
    await request('/auth/logout', {}, undefined, { refreshSessionOnError: false });
  } catch (e) {
    window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_RESUMED));
    throw e;
  }
  endBrowserSession(user);
  window.location.replace(SIGN_IN_PATH);
}
