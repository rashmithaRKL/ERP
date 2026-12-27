import { text } from '../../lib/format';
import type { SessionReport, Till } from './api';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';

/**
 * V101 earlier-day shift recovery: what the till, My shift and the session history show when a register's open shift
 * belongs to an earlier business date or a recovery count awaits review. The server enforces every rule; these helpers
 * only decide which message and action the screen offers.
 */

export const RECOVERY_REASON_MIN = 5;
export const RECOVERY_REASON_MAX = 400;

/** The reason's problem, counted in characters (code points) after trimming, as the server counts it; else null. */
export function recoveryReasonProblem(note: string, t: Translate = englishText): string | null {
  const length = [...note.trim()].length;
  if (length < RECOVERY_REASON_MIN) return t('Enter a recovery reason of at least five characters.');
  if (length > RECOVERY_REASON_MAX) return t('Keep the recovery reason to 400 characters.');
  return null;
}

export type ShiftBlock = {
  title: string;
  body: string;
  /** The signed-in manager may recover the shift (another cashier's shift; never their own). */
  recover: boolean;
};

type TillShift = Pick<Till, 'session' | 'session_is_mine' | 'session_stale' | 'register_recovery_pending'>;

/** Why the register cannot sell or open a shift because of a recovery, or null when recovery is not involved. */
export function shiftBlock(till: TillShift, manager: boolean, t: Translate = englishText): ShiftBlock | null {
  const session = till.session;
  if (till.session_stale && session) {
    const shift = t('{number} from {date}', {
      number: text(session.number),
      date: text(session.business_date),
    });
    const owner = text(session.cashier) || t('the assigned cashier');
    if (manager && till.session_is_mine)
      return {
        title: t('Earlier-day shift'),
        body: t('{shift} is your own shift. Ask another POS manager to recover it.', { shift }),
        recover: false,
      };
    if (manager)
      return {
        title: t('Earlier-day shift'),
        body: t('{shift} belongs to {owner}. Recover it before this register opens a new shift.', {
          shift,
          owner,
        }),
        recover: true,
      };
    return {
      title: t('Earlier-day shift'),
      body: t('Ask a POS manager to recover {shift}. The shift belongs to {owner}.', { shift, owner }),
      recover: false,
    };
  }
  if (till.register_recovery_pending)
    return {
      title: t('Recovery awaiting review'),
      body: t('A manager must approve the recovery count before the next shift can open.'),
      recover: false,
    };
  return null;
}

type ReportGate = Pick<SessionReport, 'can_recover' | 'can_review' | 'stale'> & {
  session: { status?: unknown };
};

/** The actions a session's history detail offers, and why a manager sees none. */
export function reportActions(report: ReportGate, manager: boolean, t: Translate = englishText) {
  const recover = report.can_recover === true;
  const review = report.can_review === true;
  let notice: string | null = null;
  if (manager && report.session.status === 'REVIEW' && !review)
    notice = t('Another manager must review this count.');
  else if (manager && report.stale === true && !recover)
    notice = t('Another manager must recover this shift.');
  return { recover, review, notice };
}

/** The Sessions view filtered to one register's earlier-day shifts, with that shift's detail open. */
export function recoveryLink(registerId: string, sessionId: string) {
  return { tab: 'sessions', panel: null, shiftFilter: 'stale', shiftRegister: registerId, shift: sessionId };
}
