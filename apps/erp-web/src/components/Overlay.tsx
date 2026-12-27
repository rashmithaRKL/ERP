import { useId, useLayoutEffect, useRef } from 'react';
import type { PointerEvent, ReactNode } from 'react';
import { motion, useDragControls, useIsPresent } from 'motion/react';
import { X } from 'lucide-react';
import { usePlatform } from '../app/platform';
import { easeOut, spring, useMotionPreferences } from '../motion/motion';
import { useLocale } from '../features/i18n/LocaleProvider';

/** Bottom sheets on phones in a native style: iOS settles without a bounce, Android rises with one. */
const sheetSprings = {
  ios: { type: 'spring', stiffness: 300, damping: 33, mass: 1 },
  android: { type: 'spring', stiffness: 340, damping: 26, mass: 1 },
} as const;
const sheetExit = { duration: 0.24, ease: [0.32, 0, 0.67, 0] } as const;

/**
 * Native modal <dialog> (or side drawer) with enter/exit motion. Render inside <AnimatePresence>. In the iOS glass and
 * Android styles at phone width it opens as a bottom sheet that slides up and closes by dragging its heading down.
 */
export function Overlay({
  title,
  subtitle,
  children,
  onClose,
  wide = false,
  drawer = false,
  className = '',
  focusFirstField = true,
}: {
  title: string;
  subtitle?: string;
  children: ReactNode;
  onClose: () => void;
  wide?: boolean;
  drawer?: boolean;
  className?: string;
  focusFirstField?: boolean;
}) {
  const { t } = useLocale();
  const ref = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const present = useIsPresent();
  const { reduced } = useMotionPreferences();
  const { sheet, platform } = usePlatform();
  const dragControls = useDragControls();
  const draggable = sheet && !reduced;
  function startDrag(event: PointerEvent<HTMLDivElement>) {
    if (!present || (event.target as Element).closest('button, a, input, select, textarea')) return;
    dragControls.start(event);
  }
  useLayoutEffect(() => {
    const dialog = ref.current;
    const trigger = document.activeElement;
    dialog?.showModal();
    if (focusFirstField)
      dialog?.querySelector<HTMLElement>('input:not([type="hidden"]), select, textarea')?.focus();
    return () => {
      // Close before React removes the node, then restore keyboard focus after exit.
      dialog?.close();
      queueMicrotask(() => {
        if (!(trigger instanceof HTMLElement) || !trigger.isConnected) return;
        const active = document.activeElement;
        const otherDialogs = Array.from(document.querySelectorAll('dialog[open]')).filter(
          (item) => item !== dialog,
        );
        if (
          (active === document.body || active === dialog || (active && dialog?.contains(active))) &&
          otherDialogs.every((item) => item.contains(trigger))
        )
          trigger.focus({ preventScroll: true });
      });
    };
  }, [focusFirstField]);
  return (
    <motion.dialog
      ref={ref}
      className={`dialog ${wide ? 'wide' : ''} ${drawer ? 'drawer' : ''} ${className}`}
      inert={!present}
      data-motion-state={present ? 'open' : 'exiting'}
      initial={
        draggable
          ? { opacity: 1, x: 0, y: '100%', scale: 1 }
          : {
              opacity: 0,
              x: !reduced && drawer ? 40 : 0,
              y: !reduced && !drawer ? 14 : 0,
              scale: !reduced && !drawer ? 0.98 : 1,
            }
      }
      animate={{ opacity: 1, x: 0, y: 0, scale: 1 }}
      exit={
        draggable
          ? { opacity: 1, y: '100%', transition: sheetExit }
          : {
              opacity: 0,
              x: !reduced && drawer ? 28 : 0,
              y: !reduced && !drawer ? 8 : 0,
              scale: !reduced && !drawer ? 0.985 : 1,
              transition: { duration: reduced ? 0.06 : 0.16, ease: easeOut },
            }
      }
      transition={
        reduced
          ? { duration: 0.08 }
          : draggable
            ? sheetSprings[platform === 'android' ? 'android' : 'ios']
            : { ...spring, opacity: { duration: 0.16 } }
      }
      drag={draggable ? 'y' : false}
      dragListener={false}
      dragControls={dragControls}
      dragConstraints={{ top: 0, bottom: 0 }}
      dragElastic={{ top: 0.04, bottom: 0.9 }}
      onDragEnd={(_, info) => {
        if (present && (info.offset.y > 110 || info.velocity.y > 650)) onClose();
      }}
      onCancel={(e) => {
        e.preventDefault();
        if (present) onClose();
      }}
      onClick={(e) => {
        if (present && e.target === e.currentTarget) onClose();
      }}
      aria-labelledby={titleId}
      aria-describedby={subtitle ? `${titleId}-subtitle` : undefined}
    >
      <div className="dialog-heading" onPointerDown={draggable ? startDrag : undefined}>
        <div>
          <h2 id={titleId}>{title}</h2>
          {subtitle && <p id={`${titleId}-subtitle`}>{subtitle}</p>}
        </div>
        <button className="icon-button" aria-label={t('Close dialog')} disabled={!present} onClick={onClose}>
          <X size={20} />
        </button>
      </div>
      {children}
    </motion.dialog>
  );
}
