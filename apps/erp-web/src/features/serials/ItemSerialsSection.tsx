import { useQueryClient } from '@tanstack/react-query';
import { Barcode, Pencil } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { SERIAL_ROLES } from './api';
import { editSerialSettings, trackingBlocker, turnOnUnitBarcodes } from './forms';
import { UnitBarcodesPanel } from './UnitBarcodesPanel';
import './serials.css';

/**
 * V112 item drawer section: the item's serial tracking and warranty terms; V122: its units and their own barcodes
 * (`UnitBarcodesPanel`). `focus` is a unit code scanned in Products search.
 */
export function ItemSerialsSection({ item, focus }: { item: Row; focus?: string }) {
  const workspace = useWorkspace();
  const qc = useQueryClient();
  const tracked = item.serial_tracked === true;
  const blocker = trackingBlocker(item);
  const editable = workspace.can(...SERIAL_ROLES.settings) && (tracked || !blocker);
  return (
    <>
      <div className="drawer-section">
        <h3>
          <span>Serials & warranty</span>
          {editable && (
            <button
              className="button secondary small"
              onClick={() => editSerialSettings(workspace, item, qc)}
            >
              <Pencil size={13} />
              Edit
            </button>
          )}
        </h3>
        <div className="serial-warranty">
          <div>
            <span>Serial tracking</span>
            <strong>{tracked ? 'One serial (own barcode) per unit' : 'Off'}</strong>
          </div>
          <div>
            <span>Serial format</span>
            <strong>
              {item.serial_format === 'IMEI' ? 'IMEI (15 digits)' : 'Any serial or unit barcode'}
            </strong>
          </div>
          <div>
            <span>Warranty</span>
            <strong>
              {item.warranty_months
                ? `${text(item.warranty_months)} months · ${item.warranty_type === 'MANUFACTURER' ? 'manufacturer' : 'seller'}`
                : 'None'}
            </strong>
          </div>
        </div>
        {!tracked && blocker && <p className="muted inv-small">{blocker}</p>}
        {!tracked && editable && (
          <div className="unit-turn-on">
            <p className="muted inv-small">
              Give every unit its own barcode when each piece must be told apart (for example cakes with their
              own label): each code sells once at the till.
            </p>
            <button
              type="button"
              className="button secondary small"
              onClick={() => turnOnUnitBarcodes(workspace, item, qc)}
            >
              <Barcode size={13} /> Each unit has its own barcode
            </button>
          </div>
        )}
      </div>
      {tracked && <UnitBarcodesPanel item={item} focus={focus} />}
    </>
  );
}
