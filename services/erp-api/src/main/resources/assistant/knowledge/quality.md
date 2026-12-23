---
id: quality.raise-ncr
title: Raise a nonconformance (NCR)
module: QUALITY
page: /quality?tab=ncrs
roles: ADMIN, QUALITY
keywords: ncr, nonconformance, non conformance, raise ncr, defect report, quality issue, quality hold, reject material
---
A nonconformance report (NCR) records a quality problem. Failed inspections raise an NCR automatically; quality users can also raise one by hand. When you raise it against a lot, the affected quantity is put on quality hold until the NCR is dispositioned.

1. Open Quality control and choose the Nonconformances tab.
2. Choose Raise NCR.
3. Pick the Affected lot (optional) or an Item, and enter the Affected quantity.
4. Choose the Source, Severity and Defect code.
5. Enter a Title and Description, and optionally the Containment you have done.
6. Choose Raise NCR.

Fields:
- Source: PRODUCTION, SUPPLIER, CUSTOMER, INTERNAL or AUDIT (INSPECTION and RECALL NCRs are raised by the system).
- Severity: CRITICAL, MAJOR or MINOR.

---
id: quality.ncr-statuses
title: What NCR statuses mean
module: QUALITY
page: /quality?tab=ncrs
roles: ALL
keywords: ncr status, nonconformance status, dispositioned, open ncr, closed ncr, cancel ncr, close ncr
---
An NCR moves from Open to Dispositioned to Closed. The Nonconformances tab filters by status; the default view shows Open & dispositioned NCRs.

Statuses:
- OPEN: raised; the affected quantity still needs a disposition.
- DISPOSITIONED: every affected unit has a disposition.
- CLOSED: a quality user confirmed the dispositions are complete and verified with Close NCR. Linked CAPAs stay open.
- CANCELLED: withdrawn with Cancel NCR. A containment hold on the lot is lifted; a lot rejected by its inspection stays rejected.

Quality users can Edit an OPEN NCR (severity, defect code, title, description, containment) and Open CAPA from any NCR that is not cancelled.

---
id: quality.ncr-dispositions
title: Disposition an NCR (scrap, rework, use as is, return to supplier)
module: QUALITY
page: /quality?tab=ncrs
roles: ADMIN, QUALITY
keywords: disposition, mrb decision, scrap, rework, use as is, concession, return to supplier, debit note, rma
---
A disposition decides what happens to the held quantity of an NCR. Postings are immediate and auditable.

1. Open Quality control, choose the Nonconformances tab and open the NCR.
2. Choose Add disposition.
3. Pick the Disposition, enter the Quantity and the Reason / MRB decision (and Rework instructions if you rework).
4. Choose Record disposition.

Dispositions:
- Use as is (concession): accepts the quantity; a different quality approver must Approve it before the lot is released.
- Scrap: writes the quantity off the held lot; its value moves to quality loss.
- Return to supplier: purchased lots only. A warehouse user then chooses Post return and enters the Debit note / RMA reference.
- Rework: moves the quantity into a rework order.

Statuses: PENDING_APPROVAL (concession waiting), AWAITING_RETURN (waiting for the warehouse), POSTED, REJECTED.

---
id: quality.rework-orders
title: Complete a rework order
module: QUALITY
page: /quality?tab=rework
roles: ADMIN, QUALITY, OPERATOR, PLANNER
keywords: rework, rework order, repair stock, reworked lot, complete rework, rework cost
---
A Rework disposition on an NCR opens a rework order. When the work is done you record the good output, and the output becomes a new quarantined lot that waits for its re-inspection.

1. Open Quality control and choose the Rework tab.
2. Open the rework order.
3. Choose Complete rework.
4. Enter the Good output (at most the quantity taken into rework) and the Labour cost (LKR).
5. Optionally choose Add material for labels, packaging or components issued from released lots, and add a Completion note.
6. Choose Complete rework.

The output value is the input value plus labour plus material. The drawer shows the lot genealogy from input lot to output lot.

Statuses:
- OPEN: work not yet completed.
- COMPLETED: output recorded; the new lot is in quarantine.

---
id: quality.capa
title: Create and work a CAPA (corrective and preventive action)
module: QUALITY
page: /quality?tab=capa
roles: ADMIN, QUALITY
keywords: capa, corrective action, preventive action, root cause, 5 why, why analysis, effectiveness check
---
A CAPA records a problem, its root cause, the corrective and preventive actions and a check that they worked.

1. Open Quality control and choose the CAPA tab, then New CAPA (or Open CAPA from an NCR).
2. Enter the Title, Problem statement, Source, Owner and optional Target date, then Create CAPA.
3. Open the CAPA, choose Root cause and record the Root-cause category, the whys and the Root cause.
4. Choose Add action for each Corrective or Preventive action, with an Owner and Due date.
5. Choose Start. Owners mark their actions Done.
6. When every action is done or cancelled, choose Send to verification.
7. A person other than the owner chooses Verify effectiveness: Effective closes the CAPA, Not effective returns it to work.

Statuses: OPEN, IN_PROGRESS, VERIFICATION, CLOSED, CANCELLED. Use Overdue only to see late actions.

---
id: quality.inspection-plans
title: Set up inspection plans and defect codes
module: QUALITY
page: /quality?tab=plans
roles: ADMIN, QUALITY
keywords: inspection plan, quality plan, characteristics, specification, tolerance, defect code, sampling, measurement
---
An inspection plan lists the characteristics measured when an item or item category is inspected. Without a plan, inspectors record a pass/fail decision with notes.

1. Open Quality control and choose the Inspection plans tab.
2. Choose New plan and enter the Plan name.
3. Under Applies to, choose One item or Item category, then the Inspection type (INCOMING, FINAL, RETURN or REWORK).
4. Choose Add characteristic. For Measured ones enter the Unit, Lower limit, Nominal, Upper limit and Readings (1-20); for Pass/fail ones enter the Units checked.
5. Optionally set a Defect code and Method per characteristic.
6. Choose Create plan. Editing an existing plan saves a new version.

A final plan also governs returned and reworked lots that have no plan of their own. Defect codes are kept on the same tab under Defect codes with New defect code.

---
id: quality.cost-summary
title: Quality cost and quality alerts
module: QUALITY
page: /quality
roles: ALL
keywords: quality cost, cost of quality, scrap value, rework cost, top defects, quality kpi, overdue capa
---
The strip at the top of Quality control summarises quality. Open nonconformances shows open NCRs and how many are critical, Quality cost, 30 days is scrap value plus rework cost for the last 30 days, and Overdue CAPA actions counts late CAPA actions.

On the Nonconformances tab, Top defects, 30 days lists the defect codes with the most NCRs, plus the concession approvals and supplier returns still waiting.

Cost figures are shown only to roles that can see costs.

---
id: quality.genealogy
title: Trace a lot (genealogy and where-used)
module: QUALITY
page: /traceability
roles: ALL
keywords: traceability, genealogy, trace lot, where used, where did it go, batch trace, forward trace, backward trace
---
Traceability shows where a lot's material came from and where it went, backward and forward, as a graph or an indented tree.

1. Open Traceability & recalls. The Genealogy tab opens first.
2. Search a lot number, manufacturing order, goods receipt (GRN), purchase order, sales order, delivery or supplier.
3. Pick the result to see its trace.
4. Switch between Graph and Indented tree.
5. Select a node to see its details and trace it further.

Quality users can choose Open recall on a lot node to start a recall from it.

---
id: quality.recalls
title: Open, contain and close a recall
module: QUALITY
page: /traceability?tab=recalls
roles: ADMIN, QUALITY
keywords: recall, product recall, contain recall, recall hold, notify customers, suspect lot, withdraw product
---
A recall finds everything made from suspect material through its genealogy, holds it and tracks customer notification.

1. Open Traceability & recalls, choose the Recalls tab and choose Open recall.
2. Choose Chosen lots or Supplier deliveries (lots received from a supplier between two dates), then the Severity, Defect code, Title and Reason.
3. In the recall, choose Contain. Every affected lot goes on recall hold and released stock gets a RECALL nonconformance.
4. For each customer, choose Record notification. Export notification list downloads the list.
5. Use Release from recall for a lot that is cleared.
6. Choose Close recall. With customers not notified or lots without a disposition it becomes Close with override, which another quality user must do.

Statuses:
- OPEN: affected set found; nothing held yet (can be cancelled).
- CONTAINED: affected lots are on recall hold.
- CLOSED: finished and read-only.
- CANCELLED: withdrawn before containment.
