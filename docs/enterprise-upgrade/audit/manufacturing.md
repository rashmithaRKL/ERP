# Phase 0 audit — manufacturing domain (P7 MFG, P8 APS, P9 MES, P10 QMS, P11 EAM, P12 PLM)

Branch `phase0-enterprise-audit` (copy of `main` at V67, commit `ce51523`). This audit only reads the code. No code
was changed, nothing was built and no tests were run. Each status in `manufacturing.csv` comes from reading the code
and from the test methods named there. A status of VERIFIED COMPLETE means an existing test method exercises the
behaviour. The auditor did not run that test.

Paths below are relative to the repository root. `J/` = `services/erp-api/src/main/java/lk/dexlanka/erp/`,
`M/` = `services/erp-api/src/main/resources/db/migration/`, `T/` = `services/erp-api/src/test/java/lk/dexlanka/erp/`,
`W/` = `apps/erp-web/src/`.

## Scope & coverage

**Inspected (targeted reads, not whole files):**

- Backend packages: `catalog` (BomService, BomGraph, CatalogService.approveBom), `manufacturing` (ManufacturingService
  create/transition/complete, OperationService start/report, OperationPlanner, OrderTreeService header),
  `reporting/MrpPlanner`, `scheduling` (ScheduleEngine header, ScheduleInputs blocked time, ScheduleService.publish),
  `performance` (OeeCalculator body, OeeEngine report window), `quality` (QualityService.inspect, QualityRules,
  NcrService.raise/hold, ReworkService checks), `traceability` (TraceService header, RecallService contain/close),
  `maintenance` (MaintenanceRules, MaintenanceMetrics, DowntimeService roles, WorkOrderService labour posting),
  `telemetry` (service header, schema), `platform/QueuedWriteOwner`, and `sales/SalesService` (the dispatch lot check).
- Migrations: V1 (core tables), V2 (approved BOM triggers), V7, V10, V11, V12, V13, V14 (`lot_genealogy_links`
  view), V15 and V33. I also read the README trigger table.
- Frontend: `features/offline/*` (engine, transport, store), the labour cost form in `features/manufacturing/forms.ts`,
  dragging in `features/schedule/Gantt.tsx`, and the route roles in `app/routes.tsx`.
- Tests: I listed every test method in the domain test classes (names in the CSV) and read the bodies of
  `ManufacturingIntegrationTest` (held lot dispatch, BOM snapshot), `ChildOrderTest` (quarantine child output) and the
  containment assertions in `RecallTest`.

**Not inspected:**

- Most query/read-model classes (`*Query.java`, `*StateSections.java`), `PerformanceQuery`, `Rollup`, `CapaService`
  internals, `InspectionPlanService` evaluation, `PlanService` generation and `SparePartService` returns.
- `ForecastQuery` and `ShipmentForecaster` beyond their headers, and the demo seeds.
- Frontend pages in detail. I did no browser QA, so the V67 adaptive and touch layouts are unverified.
- Report and dashboard accuracy. I did not run the vitest `engine.test.ts`, the API suite or any migration.

## How it actually works

**BOM → MO.** A PLANNER creates a draft BOM (`POST /api/boms`) and approves it (`J/catalog/CatalogService.java:119`).
On approval, `BomService.checkApprovable` (`J/catalog/BomService.java:143`) runs inside the tenant lock taken by
`Store.once`. It requires an approved BOM for every semi-finished component (bottom-up) and refuses any path that
leads back to the product through any approved revision (`BomGraph.approvedPath`, `J/catalog/BomGraph.java:150`).
DB triggers make an APPROVED BOM and its lines immutable (`M/V2__approved_bom_integrity.sql:7,22`).

Creating an MO (`J/manufacturing/ManufacturingService.java:62`) works like this:

- It refuses anything other than an approved BOM revision.
- It snapshots the requirements into `order_materials` (`:127`) and the current routing into `mo_operations`. The
  `mo_operation_snapshot` trigger freezes those operations (`M/V10__…sql:341`).
- It evaluates the approval policy (`:145`). Approval must come from someone other than the creator.

The order then moves through reserve, issue, start, complete and close:

- **Reserve** takes stock FIFO from RELEASED lots only, under `FOR UPDATE` (`:223`). It is all or nothing (`:245`).
- **Issue** checks each reserved lot again for RELEASED (`:261`) and refuses a machine under maintenance (`:255`).
  It writes the ledger issue and posts Dr WIP / Cr RAW_INVENTORY (`:289`).
- **Complete** (`:386`, role OPERATOR) posts the labour and machine cost that the operator types in (`:421`). It
  creates a QUARANTINE output lot with a FINAL inspection (`:431`). It moves WIP to FG_INVENTORY (or to RAW for
  semi-finished output) and expenses scrap to SCRAP_EXPENSE (`:453`).
- **Close** requires zero WIP (`:339`). Cancel is allowed only before issue (`:346`).

**Quality and lot holds.** A lot's quality state is `lots.status ∈ {QUARANTINE, RELEASED, REJECTED}`
(`M/V1__…sql:14`). An inspection decision sets the lot to RELEASED or REJECTED (`J/quality/QualityService.java:71`).
A failed incoming lot is returned to the supplier automatically. Every FAILED inspection raises an NCR. A manual NCR
on a released lot quarantines it (`J/quality/NcrService.java:136`). Dispositions (scrap, use-as-is with independent
approval, return to supplier, rework) settle the NCR. `QualityRules.settleLot` (`J/quality/QualityRules.java:112`)
then lifts the hold. Dispatch refuses any lot that is not RELEASED (`J/sales/SalesService.java:299`).

**Traceability and recall.** The `lot_genealogy_links` view (`M/V14__genealogy_recalls.sql:36`) links lots through
four paths:

- issued reservations to the MO's output lots;
- transfers;
- rework;
- customer returns.

A recursive CTE walks the view forward and backward (`J/traceability/TraceService.java:65,70`). A recall stores the
affected set. Containment raises a RECALL NCR on each released lot that is in stock (`RecallService.java:190`).
Closing the recall needs every customer notified and every lot the recall itself held dispositioned, or an override
reason from a second person.

**MRP.** `J/reporting/MrpPlanner.java:22` plans infinite capacity, lot-for-lot, in a single bucket. Gross demand is
the material snapshot of DRAFT/APPROVED MOs. Supply counts released stock, QUARANTINE stock (`:146`), open MOs and
incoming purchases. The result is read-only: suggestions only, nothing is persisted.

**Scheduling.** `ScheduleEngine` (`J/scheduling/ScheduleEngine.java:18`) is a pure, deterministic, forward,
finite-capacity scheduler over machines. Its inputs are:

- calendars (shifts, breaks, holidays, overtime);
- blocked time from maintenance work orders and open downtime (`ScheduleInputs.java:79,92`);
- priority, due date, operation sequence and parent/child order dependencies;
- alternate work centers and pins.

Runs are DRAFT, then PUBLISHED, then SUPERSEDED, guarded by a DB trigger with one published run per tenant. No other
package reads the published schedule. The only other code that reads `schedule_runs` is `ScheduleDemoSeed`.

**MES and OEE.** Operations start (with skill check, machine status check and alternates), pause, resume, take quantity
reports and finish. Time logs and reports are append-only. OEE is computed in `J/performance/OeeCalculator.java`:

```java
// OeeCalculator.java:119-122
else if (stop.planned()) plannedStops.add(span);
...
Spans planned = scheduled.minus(Spans.union(plannedStops));
// :199-213
availability = runMin / plannedMin;
performanceRaw = idealMinutes / coveredRunMin;     // Σ(ideal min/unit × (good+scrap)) / run time of timed ops
performance = Math.min(1.0, performanceRaw);       // capped, raw value flagged
oee = availability * performance * quality;        // quality = good / (good + scrap)
```

Planned stops are any downtime flagged `planned` except CHANGEOVER. They are removed from planned production time.
BREAKDOWN, CHANGEOVER and other unplanned stops count as availability losses. Output from orders without a routing is
reported as "untimed" and never feeds OEE. Closed days are frozen as versioned snapshots (`oee_snapshot_guard`).

**Offline queue (V43).** This is a browser-side LAN write queue in IndexedDB (`W/features/offline/*`). It covers only
`/operations/{id}/report` and `/inventory/counts/{id}/entries` (`transport.ts:5`, `QueuedWriteOwner.java:25`).

- Each job keeps the exact body and its Idempotency-Key.
- Replay is FIFO and needs the original tenant and user. The server enforces this with the `X-Dex-Queue-*` headers.
- A 409 response blocks the head of the queue until the user resolves it.
- Duplicates are prevented by `idempotency_keys` (`M/V1__…sql:26`): the payload hash is checked and the stored
  response is replayed.

The brief mentions V37/V38/V42. V37 is site and warehouse access. V42's idempotency table is for platform operators.
The shop-floor replay is V43.

**Maintenance.** Corrective and preventive work orders (`M/V11__…sql:71`) go through REQUESTED, APPROVED (by a
different person), SCHEDULED, IN_PROGRESS and COMPLETED. Spare parts are issued through the stock ledger. Labour and
parts post to MAINTENANCE_EXPENSE. Downtime events are append-only and never overlap.
`MaintenanceMetrics` (`:213-214`) computes:

- MTTR = the mean duration of closed BREAKDOWN events;
- MTBF = (shift working time − downtime inside working time) / BREAKDOWN count.

Maintenance windows block the scheduler. A machine in MAINTENANCE blocks issue and operation start.

## Findings

| # | Sev | Finding | Evidence | Proposed fix |
|---|---|---|---|---|
| F1 | **High** | **Recall containment leaks.** Containment skips lots that are `AWAITING_INSPECTION`, `ALREADY_HELD` (quarantined or rejected) or `UNDER_NCR`. Nothing then ties those lots to the recall. A later PASSED inspection sets the lot to RELEASED unconditionally, and a later NCR disposition releases it through `settleLot`. Both checks ignore recall membership. The lot can then be reserved and dispatched while the recall is CONTAINED. Closing counts only `containment='HELD'` lots, so the recall can close without dispositioning the skipped ones. No test covers a skipped lot being released later. | `J/traceability/RecallService.java:190-193`, `:396`; `J/quality/QualityService.java:71`; `J/quality/QualityRules.java:112-130`; `J/quality/NcrService.java:80` (an NCR cannot be raised on a lot awaiting inspection); `RecallTest` line 74 only asserts the skip | Add an active recall hold that does not depend on `lots.status`, for example `recall_lots` with `hold_active`, checked in QualityService.inspect, settleLot, reserve, transfer and dispatch. Close should require a disposition of every affected lot with stock. |
| F2 | **High** | **BOM approval has no maker-checker.** One PLANNER can draft and approve a BOM. `boms` has no `created_by`/`approved_by`/`approved_at`, so the approver is recorded only in the audit log. Routings and MOs do require a different approver. A BOM change drives material cost, MRP and every new MO. | `J/catalog/CatalogService.java:119-142`; `M/V1__manufacturing_core.sql:8`; compare `J/routing/RoutingService.java:112` | Add the columns. Require approver ≠ creator and ≠ last editor, applied to ADMIN too, with a DB `CHECK`. |
| F3 | **High** | **The operator types conversion cost by hand.** `Complete.labourCost` and `machineCost` are free amounts (up to 12 digits) entered by the OPERATOR role. They post Dr WIP / Cr CONVERSION_CLEARING and flow into FG value and COGS. Time logs and `machines.hourly_rate` are never used. The UI also hard-codes "LKR" in the field label. | `J/manufacturing/ManufacturingCommands.java:81`; `J/manufacturing/ManufacturingService.java:409-421`; `W/features/manufacturing/forms.ts:242` | Derive cost from RUN/SETUP time logs × rates. Allow manual adjustment only to PLANNER/FINANCE, with a reason and an audit record. Take the currency from the tenant. |
| F4 | Medium | **Operators can inflate OEE availability.** `MaintenanceRules.planned` lets the reporter mark MATERIAL_SHORTAGE, NO_OPERATOR, QUALITY_HOLD, UTILITIES or OTHER as planned. REPORTERS includes OPERATOR. Planned stops are removed from the denominator, so a shortage recorded as "planned" raises Availability and OEE. | `J/maintenance/MaintenanceRules.java:202`; `J/maintenance/DowntimeService.java:27`; `J/performance/OeeCalculator.java:119-122` | Restrict `planned=true` for non-maintenance reasons to PLANNER/MAINTENANCE. Better, make planned stops come only from calendars and approved maintenance windows. |
| F5 | Medium | **Offline reports are dated at replay time.** Queued quantity reports carry no capture time. The server stamps `created_at=now()` on replay, and OEE selects reports by `created_at`. Reports replayed after midnight or a shift change move to the wrong day or shift. This distorts Performance (it can exceed 100%) and Quality on both days. | `J/manufacturing/OperationCommands.java:42-49`; `M/V10__…sql:393-405`; `J/performance/OeeEngine.java:145` | Add `captured_at` (accepted within a skew bound and audited) and use it for OEE. |
| F6 | Medium | **No negative test that consumption is blocked for quarantined material.** The server checks RELEASED at reserve and again at issue, but no test feeds a QUARANTINE or REJECTED lot or holds a lot after reservation. Shipment blocking is tested. | `J/manufacturing/ManufacturingService.java:223,261`; tests: `ManufacturingIntegrationTest.heldFinishedLotCannotBeDispatched` only | Add the tests. |
| F7 | Medium | **The published schedule is advisory only.** Nothing outside `scheduling` reads `schedule_runs`. The operation queue, release and start ignore it, and publishing needs no second approver. | `grep schedule_run J/` returns only `scheduling/*` and `demo/ScheduleDemoSeed.java`; `J/scheduling/ScheduleService.java:226` | Order the operation queue by the published sequence. Add an optional publish approval. |
| F8 | Medium | **MRP is optimistic and narrow.** QUARANTINE stock counts as supply, so a lot that is later rejected hides a shortage. Sales orders and forecasts are not demand. There are no time buckets. `LocalDate.now()` uses the JVM time zone while other modules use Asia/Colombo. | `J/reporting/MrpPlanner.java:114,139,146` | Make "count inspection stock" a parameter. Add MPS and sales/forecast demand, time buckets and the tenant time zone. |
| F9 | Medium | **Issued production cannot be reversed.** There is no material return, extra issue, un-complete or controlled closed-order adjustment. Cancel is blocked after issue, so the only recourse for an issue error is a manual stock adjustment. | `J/manufacturing/ManufacturingService.java:346` | Add compensating commands that keep ledger and journal symmetric. |
| F10 | Medium | **Implicit active BOM revision.** The "active" revision is the newest approved one by `created_at`. There is no effectivity, no explicit current pointer (routings have `routing_defaults`) and no OBSOLETE status. Approving a revision changes MRP and child-order explosion immediately. Any old approved revision can still be chosen for a new MO. | `J/catalog/BomGraph.java:99`; `J/reporting/MrpPlanner.java:120-124`; `M/V1__…sql:8` (status ∈ DRAFT/APPROVED) | Add a current pointer, effective dates and an OBSOLETE state that blocks new orders. |
| F11 | Low | **Hard-coded business data.** The default maintenance labour rate is 1500 (LKR) when no setting exists. The business zone `Asia/Colombo` is a constant in maintenance, recall and trace. Downtime reasons are a fixed DB `CHECK`. | `J/maintenance/MaintenanceRules.java:47,50`; `J/traceability/RecallService.java:48`; `M/V11__…sql:153` | Make these tenant settings and a reason table. |
| F12 | Low | **Positive stock adjustments bypass QC.** An adjustment creates a new lot as RELEASED with no inspection. This belongs to the WMS domain and is noted for P10 blocking rules. | `J/inventory/AdjustmentPosting.java:303` | Option to create found stock in QUARANTINE. |
| F13 | Low | **Genealogy is order-level.** Every lot issued to an MO links to every output lot of that MO, with no operation-level or per-posting consumption. This is conservative and safe for recalls but over-broad. | `M/V14__genealogy_recalls.sql:36-40` | Record consumption per output posting or operation. |
| F14 | Low | **Trace reads are open to every role.** Every role, including SALES and VIEWER, can read traces that expose suppliers, customers and costs. | `J/traceability/TraceController.java:11` | Consider role- or field-scoped trace output (P2 field-level security). |
| F15 | Low | **`order_materials.required_qty` has no DB freeze.** Only the Java code never updates it. | `J/manufacturing/ManufacturingService.java:127` | Add a trigger after APPROVED. |

**Positive integrity observations (verified by tests named in the CSV):**

- Approved BOMs, routings and MO operation snapshots are immutable.
- Idempotency plus the tenant lock serialize commands, so a final reservation under concurrency has exactly one
  winner.
- Closed periods roll back production postings.
- Use-as-is concessions and CAPA verification need independent approval.
- OEE never fabricates values: a holiday reads "not applicable", not 0.
- Schedule runs, recalls, OEE snapshots and downtime corrections are protected by DB triggers.

## Gaps vs the master prompt (most valuable first)

1. **Integrity and governance (P7/P10/P12):**
   - recall hold leakage (F1);
   - no BOM maker-checker (F2);
   - manual conversion cost (F3);
   - no in-process inspection or hold points;
   - no reversal or material return (F9);
   - quality plan versions are not approved.
2. **Costing (P7 ↔ P4 MFA):**
   - no standard labour, machine or overhead;
   - no variance analysis (V51 "costing variance drivers" is reserved and not on `main`);
   - no co-products or by-products;
   - no subcontracting.
3. **Planning (P8):**
   - no MPS, ATP or CTP;
   - MRP ignores sales and forecast demand and has no time buckets;
   - the scheduler has no material, skill or crew constraints, no sequence-dependent setup and no efficiency factors;
   - no automatic rescheduling;
   - the published schedule does not drive dispatch.
4. **MES (P9):**
   - only quantity reports can be queued offline;
   - capture time is not preserved (F5);
   - no terminal or badge login and no machine counters;
   - telemetry is import-only and not used for OEE;
   - downtime reasons cannot be configured.
5. **QMS (P10):** no AQL tables, SPC, calibration, certificates of analysis, supplier scorecards or SCAR, and recall
   notifications are not sent.
6. **EAM (P11):** no asset hierarchy or lifecycle, no contracts or warranties, no condition or predictive
   maintenance, no technician capacity, and no cost-centre dimension on maintenance cost.
7. **PLM (P12):** no ECR or ECO, no effective-dated revisions, no lifecycle states beyond DRAFT/APPROVED and the item
   `active` flag, and no drawings, CAD or attachments.

## Proposed subphases

| # | Subphase | Objective | Depends on | Size | Migration |
|---|---|---|---|---|---|
| MFG-A | Recall and quality hold integrity | Close F1/F6/F12. Add a recall hold independent of lot status, checked by inspect, settleLot, reserve, transfer and dispatch. Recall close covers every affected lot. Add negative consumption tests. | — | M | Y |
| MFG-B | Engineering approval parity | Close F2/F10/F15. Add BOM `created_by`/`approved_by`, an independent approver, an explicit current revision, an OBSOLETE state and effective dates. | — | M | Y |
| MFG-C | Conversion costing from the shop floor | Close F3. Derive labour and machine cost from time logs × rates, allow manual override by role with a reason, and take the currency from the tenant. Feeds V51 variances. | V51 (costing) | M | Y |
| MFG-D | OEE data integrity | Close F4/F5. Restrict who can mark stops as planned, add `captured_at` on queued reports, and add configurable downtime reasons mapped to the six losses. | — | M | Y |
| MFG-E | Production reversals | Close F9. Add material return, extra issue, un-complete and split/merge, all with compensating ledger and journal entries. | MFG-C | L | Y |
| MFG-F | In-process quality and QMS depth | Add in-process inspection hold points on routing operations, AQL sampling, SPC charts, calibration, certificates of analysis and plan-version approval. | MFG-A | L | Y |
| MFG-G | Planning backbone | Add MPS with sales and forecast demand, time-bucketed MRP, ATP, dispatch from the published schedule and an optional publish approval. | MFG-B | L | Y |
| MFG-H | APS constraints | Add skills and crew capacity, material availability dates, a changeover matrix, efficiency factors, automatic rescheduling to a draft and binding-constraint explanations. | MFG-G | XL | Y |
| MFG-I | EAM depth | Add an asset hierarchy and lifecycle, contracts and warranties, condition rules, technician calendars and cost dimensions. | P4 cost centres | L | Y |
| MFG-J | PLM | Add ECR and ECO grouping BOM, routing and spec revisions with effectivity, lifecycle states, and DMS attachments with access control. | MFG-B, P18 | XL | Y |

Acceptance criteria per subphase:

- **MFG-A:**
  - A recall-affected lot that is awaiting inspection stays blocked after a PASSED inspection.
  - Disposition of a pre-existing NCR does not release a lot under a contained recall.
  - Reserve, transfer and dispatch refuse recall-held lots.
  - Close requires every affected lot with stock to be dispositioned.
  - Integration tests cover each path.
- **MFG-B:**
  - The creator or last editor of a BOM cannot approve it, even as ADMIN, and a DB `CHECK` enforces it.
  - Exactly one current revision exists per product.
  - An obsolete revision is refused for new MOs.
  - MRP uses the revision effective on the need date.
  - Existing data migrates with a `created_by` backfill.
- **MFG-C:**
  - Labour equals logged minutes × rate.
  - Machine cost equals RUN minutes × `hourly_rate`.
  - An OPERATOR cannot post an arbitrary amount.
  - A manual override requires a role and a reason and is audited.
  - WIP reconciles to the GL.
- **MFG-D:**
  - An operator cannot flag a shortage as planned.
  - A report captured before midnight and replayed after midnight lands on the capture day.
  - Reasons are tenant-configurable and every reason maps to an OEE loss.
  - Existing snapshots stay unchanged unless they are recalculated with a reason.
- **MFG-E:**
  - A material return reverses value at the issued cost.
  - Ledger and journal stay balanced.
  - A closed period is respected.
  - History stays immutable.
  - Split keeps the total quantity and the reservations.
- **MFG-F:**
  - An operation with a hold point cannot be followed until its inspection passes.
  - AQL accept and reject numbers come from the lot size.
  - A measurement with an out-of-calibration gauge is refused.
  - A certificate of analysis PDF is generated per delivery.
  - Plan versions require a second approver.
- **MFG-G:**
  - Sales orders and forecasts feed the MPS.
  - MRP is time-phased.
  - ATP is shown on sales order entry.
  - The operation queue follows the published schedule.
  - Publishing can require an approver.
- **MFG-H:**
  - The schedule respects crew, skills and material dates.
  - Changeover minutes depend on the sequence.
  - The infeasibility explanation names the binding resource.
  - Rescheduling never auto-publishes.
- **MFG-I:**
  - Asset parent and child links have no cycles.
  - Warranty status is shown on work orders.
  - Condition thresholds create work orders.
  - Maintenance cost carries an asset or cost-centre dimension.
- **MFG-J:**
  - An ECO releases BOM and routing revisions atomically on its effective date.
  - Released orders keep their snapshot.
  - Lifecycle transitions are guarded.
  - Attachments are permission-checked.

## External blockers

- **Hardware:** a PLC/IoT gateway (OPC-UA/MQTT), machine counters, barcode and badge readers, and shop-floor
  terminals. Telemetry is file-import only until an approved source exists (FEATURES.md row 37).
- **Pilot plant data:** routing time standards, labour and machine rates, shift calendars and skills are needed before
  OEE, MTBF and costing are meaningful (ROADMAP.md:79).
- **Specialists:**
  - a cost accountant to validate variance and overhead allocation (with V51);
  - a QA or regulatory specialist for recall regulator reporting, certificate formats and AQL standards (ISO 2859);
  - metrology input for calibration intervals.
- **Communications:** e-mail or SMS for recall and customer notifications needs a mail service and credentials. The
  user must approve these.
