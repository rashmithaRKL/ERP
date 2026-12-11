-- V70 (EP-1d): recall holds on every affected lot, BOM maker-checker. Count variance at count time needs no schema.
--
-- 1. recall_holds: containment puts a hold on every lot of the recall's affected set (recall_lots), whatever the lot's
--    quality status, so a lot that was already quarantined, under another NCR or awaiting inspection at containment can
--    no longer be released, reserved, issued, transferred or dispatched behind the recall's back. A hold ends when a
--    quality user releases the lot from the recall (with a note), when the recall's own RECALL NCR on the lot is
--    dispositioned or closed, or when the recall closes. active_recall_hold() is the one definition the services use.
-- 2. boms.created_by / updated_by / approved_by / approved_at: the approver must differ from the author and the last
--    editor (service rule and CHECK). Approved revisions from before V70 keep NULL columns (they are immutable).

-- ---------------------------------------------------------------- recall holds
CREATE TABLE recall_holds (
    tenant_id text NOT NULL REFERENCES tenants(id),
    recall_id text NOT NULL,
    lot_id text NOT NULL,
    -- HELD: the recall restricts the lot. RELEASED: a quality user released it from the recall (note required).
    -- ENDED: the recall closed while the hold stood (or after its RECALL NCR settled the lot).
    status text NOT NULL DEFAULT 'HELD' CHECK (status IN ('HELD', 'RELEASED', 'ENDED')),
    held_at timestamptz NOT NULL DEFAULT now(),
    released_by text,
    released_at timestamptz,
    release_note text,
    PRIMARY KEY (tenant_id, recall_id, lot_id),
    FOREIGN KEY (tenant_id, recall_id) REFERENCES recalls(tenant_id, id),
    FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id),
    FOREIGN KEY (tenant_id, recall_id, lot_id) REFERENCES recall_lots(tenant_id, recall_id, lot_id),
    FOREIGN KEY (tenant_id, released_by) REFERENCES users(tenant_id, id),
    CHECK ((status = 'HELD') = (released_at IS NULL AND released_by IS NULL)),
    CHECK (status <> 'RELEASED' OR length(btrim(COALESCE(release_note, ''))) > 0));
CREATE INDEX recall_holds_active_lot ON recall_holds(tenant_id, lot_id) WHERE status = 'HELD';

-- Existing contained recalls: every lot of their affected set is put on hold now (no stock or status changes).
INSERT INTO recall_holds(tenant_id, recall_id, lot_id)
SELECT x.tenant_id, x.recall_id, x.lot_id
FROM recall_lots x
JOIN recalls r ON r.tenant_id = x.tenant_id AND r.id = x.recall_id
WHERE r.status = 'CONTAINED';

-- Holds are placed while the recall is contained (the recall is still OPEN inside the containment command), end once,
-- only while the recall is CONTAINED, and are never deleted.
CREATE FUNCTION protect_recall_hold() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    v_status text;
    v_number text;
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Recall holds are history and cannot be deleted';
    END IF;
    SELECT status, number INTO v_status, v_number FROM recalls WHERE tenant_id = NEW.tenant_id AND id = NEW.recall_id;
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'HELD' OR v_status IS DISTINCT FROM 'OPEN' THEN
            RAISE EXCEPTION 'Recall % places its holds when it is contained', v_number;
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.tenant_id <> OLD.tenant_id OR NEW.recall_id <> OLD.recall_id OR NEW.lot_id <> OLD.lot_id
       OR NEW.held_at <> OLD.held_at THEN
        RAISE EXCEPTION 'A recall hold keeps its recall, lot and start';
    END IF;
    IF OLD.status <> 'HELD' THEN
        RAISE EXCEPTION 'The hold of recall % on this lot has already ended', v_number;
    END IF;
    IF NEW.status = 'HELD' THEN
        RAISE EXCEPTION 'A standing hold of recall % changes only by ending it', v_number;
    END IF;
    IF v_status <> 'CONTAINED' THEN
        RAISE EXCEPTION 'Recall % is not contained; its holds cannot change', v_number;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER recall_holds_guard BEFORE INSERT OR UPDATE OR DELETE ON recall_holds
    FOR EACH ROW EXECUTE FUNCTION protect_recall_hold();

-- The number of the contained recall that holds a lot, or NULL. A lot the recall held through its own RECALL NCR is
-- free once that NCR is dispositioned or closed (the recall's disposition of the lot).
CREATE FUNCTION active_recall_hold(p_tenant text, p_lot text) RETURNS text LANGUAGE sql STABLE AS $$
    SELECT r.number
    FROM recall_holds h
    JOIN recalls r ON r.tenant_id = h.tenant_id AND r.id = h.recall_id
    JOIN recall_lots x ON x.tenant_id = h.tenant_id AND x.recall_id = h.recall_id AND x.lot_id = h.lot_id
    LEFT JOIN ncrs n ON n.tenant_id = x.tenant_id AND n.id = x.ncr_id
    WHERE h.tenant_id = p_tenant AND h.lot_id = p_lot AND h.status = 'HELD' AND r.status = 'CONTAINED'
      AND NOT (COALESCE(x.containment, '') = 'HELD' AND COALESCE(n.status, '') IN ('DISPOSITIONED', 'CLOSED'))
    ORDER BY r.contained_at, r.number
    LIMIT 1
$$;

-- ---------------------------------------------------------------- BOM maker-checker
-- Adding columns and constraints fires no row trigger (approved_bom_immutable stays untouched).
ALTER TABLE boms
    ADD COLUMN created_by text,
    ADD COLUMN updated_by text,
    ADD COLUMN approved_by text,
    ADD COLUMN approved_at timestamptz,
    ADD CONSTRAINT boms_created_by_fk FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    ADD CONSTRAINT boms_updated_by_fk FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id),
    ADD CONSTRAINT boms_approved_by_fk FOREIGN KEY (tenant_id, approved_by) REFERENCES users(tenant_id, id),
    ADD CONSTRAINT boms_approval_recorded CHECK (
        (approved_by IS NULL) = (approved_at IS NULL) AND (approved_by IS NULL OR status = 'APPROVED')),
    -- Maker-checker: whenever the approver and the author or last editor are known, they are different people.
    ADD CONSTRAINT boms_independent_approver CHECK (
        approved_by IS NULL
        OR ((created_by IS NULL OR approved_by <> created_by) AND (updated_by IS NULL OR approved_by <> updated_by)));

-- Drafts: the author where the audit trail names exactly one user (the audit event and the draft share their
-- transaction's timestamp and revision). Unknown authors stay NULL; approved revisions are immutable and stay NULL.
UPDATE boms b SET created_by = u.id
FROM audit_events e
JOIN users u ON u.tenant_id = e.tenant_id AND u.name = e.actor
WHERE b.status = 'DRAFT' AND b.created_by IS NULL
  AND e.tenant_id = b.tenant_id AND e.action IN ('BOM_DRAFT_CREATED', 'BOM_COPIED')
  AND e.reference = b.revision AND e.created_at = b.created_at
  AND (SELECT COUNT(*) FROM users v WHERE v.tenant_id = e.tenant_id AND v.name = e.actor) = 1
  AND (SELECT COUNT(*) FROM audit_events f
       WHERE f.tenant_id = b.tenant_id AND f.action IN ('BOM_DRAFT_CREATED', 'BOM_COPIED')
         AND f.reference = b.revision AND f.created_at = b.created_at) = 1;
