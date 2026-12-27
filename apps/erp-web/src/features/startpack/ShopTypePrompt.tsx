import { useNavigate } from 'react-router-dom';
import { ArrowRight, Store } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { SHOP_TYPE_PATH } from './startPack';
import './startpack.css';

/** V133: the overview's first-run card for an administrator of a new, empty workspace. */
export function ShopTypePrompt() {
  const navigate = useNavigate();
  const { can } = useWorkspace();
  const data = useStateData();
  if (!can() || !data.start_pack?.firstRun) return null;
  return (
    <section className="panel spk-first-run" aria-label="Choose your shop type">
      <div>
        <Store size={22} aria-hidden="true" />
        <div>
          <h2>Choose your shop type</h2>
          <p>
            Bakery and cake shop, grocery, pharmacy or phone and electronics: categories, sample products, a
            till and its receipt, ready to sell in minutes. Preview first; nothing changes until you apply.
          </p>
        </div>
      </div>
      <button type="button" className="button primary" onClick={() => navigate(SHOP_TYPE_PATH)}>
        Choose shop type
        <ArrowRight size={14} />
      </button>
    </section>
  );
}
