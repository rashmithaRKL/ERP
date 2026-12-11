# 08 — Business workflows as they work today

**Summary.** This document traces six end-to-end flows through the code at V67: lead and quote to cash, procure to
pay, plan to produce, quality and recall, maintenance, and period close. The happy paths work and post correctly to
stock and the ledger; most steps are covered by integration tests. The breaks are where one person can bypass a
control or where a step is missing: no lead or quotation document, credit limits that only warn, no sales
reservation, dispatch to the first warehouse by id, recall lots that leak, operator-typed production cost, a WIP
balance that is never reconciled, a period close that can skip the checklist, and a GL reversal that can desync
subledgers. Each break is marked **BREAK** with its source. Sources: the "How it actually works" sections of
`audit/commercial.md`, `audit/supply.md`, `audit/finance.md` and `audit/manufacturing.md`, plus the facts the lead
re-checked in the code (`01-codebase-audit.md`). Path prefixes: `J/` = `services/erp-api/src/main/java/lk/dexlanka/erp/`.

## 1. Lead and quote to cash

| # | Step | What happens today | Code | Status |
|---|---|---|---|---|
| 1 | Lead, opportunity | Nothing. Customers are created directly as partners. | absence (grep) | **BREAK** MISSING (CRM-001, CRM-002) |
| 2 | Customer master | Partner with `credit_limit`. SALES can edit the limit. | `J/catalog/PartnerService.java:31-38` | **BREAK** SALES raises its own limit; audit has no old/new values (CRM-024, BROKEN) |
| 3 | Quotation | A DRAFT sales order plays the role. No number series, validity or acceptance. Editing deletes and re-inserts all lines; the audit stores only the line count. | `J/sales/SalesService.java:132,144` | **BREAK** revisions lost (CRM-006, CRM-007) |
| 4 | Price and discount | The client sends any `unitPrice` (zero allowed) and up to 100 % discount. No price list or approval. | `J/sales/SalesCommands.java:66-72` | **BREAK** no pricing control (CRM-018, CRM-019) |
| 5 | Create order | `POST /api/sales/orders`; `allow("SALES","PLANNER")`; Bean Validation; `Store.once`; units converted to base; audit `SO_DRAFT_CREATED`. Finished-goods lines only. | `J/sales/SalesService.java:96,405-460` | Works (`SalesDocumentsTest`, `SalesUnitsTest`) |
| 6 | Confirm | Checks active customer and products. Computes a credit warning from `customer_open_balance()` plus this order. The order is confirmed regardless. Exposure ignores other confirmed, undelivered orders. A dunning hold is shown in the UI only. No approval. (Lead) | `J/sales/SalesService.java:150-178,493-500`; `V47:241` | **BREAK** credit not enforced (CRM-022, P0; CRM-023) |
| 6a | Legacy sale | `POST /api/sales` skips the credit check entirely. | `J/sales/SalesService.java:66-90` | **BREAK** (CRM-022) |
| 7 | Make to order | An MO can link to the sales order (`sales_order_id`). | MAP-004 | Works (`ManufacturingIntegrationTest.fullPurchaseToCustomerWorkflowReconciles`) |
| 8 | Reserve stock for the order | Nothing. Reservations reference only manufacturing orders, so stock promised to one customer can ship to another. No ATP. | `V1:17`; `J/sales/SalesService.java:295-305` | **BREAK** (WMS-011, WMS-029) |
| 9 | Dispatch | WAREHOUSE, per order line, from one or more RELEASED lots. Checks open period, RELEASED, unreserved stock and outstanding quantity. Each lot is a `deliveries` row under a free-text, non-unique reference. Ledger `CUSTOMER_DISPATCH`; journals Dr COGS / Cr FG_INVENTORY and Dr AR / Cr SALES_REVENUE. | `J/sales/SalesService.java:270-372` | Works (`SalesDocumentsTest`). **BREAK** credit and holds not checked; multi-line shipment is several non-atomic calls; no delivery document, POD or carrier (LOG-001; `audit/supply.md` F10, F12) |
| 10 | Revenue | Recognised at dispatch, before any invoice, into the AR control account. Statements bridge "unbilled". | `J/sales/SalesService.java:331-337` | Design choice to confirm with an accountant (`audit/finance.md` F10) |
| 11 | Invoice | V26 invoice `INV-…` from deliveries posts only tax, charges and price difference. Printed document titled "Invoice", issuer name and currency only. Number is `INV-YEAR-<6 hex>`. | `J/receivables/InvoiceService.java:30-41,106,216-231`; `W/features/receivables/invoiceDocument.ts` | Works (`CustomerInvoiceTest`). **BREAK** no seller TIN/VAT number (L10N-008); non-sequential number (WF-011) |
| 12 | Receipt, credit note, refund, write-off | Receipts with allocation. Credit notes and refunds by one FINANCE user, no approval. Write-offs need an independent approver (V46). | `J/receivables/CreditNoteService.java:63`; `RefundService.java:24-47` | Works (`ReceiptTest`). **BREAK** single-person credit notes and refunds (`audit/finance.md` F3) |
| 13 | Dunning | Levels, runs, letters and holds (V47). Holds never block sales. | `V47:193-242` | Works (`DunningAccessTest`); hold not enforced (CRM-023) |
| 14 | Customer return | SALES, PLANNER or WAREHOUSE posts a return of part of a delivery: a QUARANTINE lot in the delivery's FINISHED warehouse (or the first FINISHED one), a RETURN inspection, compensating journals. | `J/sales/ReturnsService.java:32-150` | Works (`CustomerReturnsTest`). **BREAK** no RMA or approval (`audit/supply.md` F8) |
| 15 | GL correction | Any journal entry, including the invoice's or receipt's SYSTEM entry, can be reversed from the GL. The document stays POSTED with its open amount. (Lead) | `J/accounting/ReversalService.java:37-56` | **BREAK** subledger desync (FIN-006, P0) |

Test coverage: steps are tested separately. No single chained test runs SO → MO → dispatch → invoice → receipt →
GL reconciliation (TST-016, scenario A, PARTIALLY IMPLEMENTED).

## 2. Procure to pay

| # | Step | What happens today | Code | Status |
|---|---|---|---|---|
| 1 | Requisition | Nothing. MRP shortages become draft POs per preferred supplier. | absence | **BREAK** MISSING (SCM-001, WF-014) |
| 2 | RFQ and comparison | Nothing. | absence | MISSING (SCM-002, SCM-003) |
| 3 | Purchase order | Draft by PLANNER or WAREHOUSE; finished goods are not purchasable. Submit → auto-approved at or below the `PURCHASE_ORDER` threshold, or approved by a policy approver who is not the creator or submitter, ADMIN included. One level, one threshold, LKR default. | `J/procurement/PurchaseOrderService.java:120-190`; `PurchaseRules.java:60-69` | Works (`PurchaseOrderDocumentsTest`); no per-user limits or chain (SCM-008) |
| 4 | Goods receipt | WAREHOUSE receives lines under a delivery note into an active RAW warehouse only. One QUARANTINE lot and one INCOMING inspection per line. Ledger `GOODS_RECEIPT`; Dr RAW_INVENTORY / Cr GRNI at PO price. The supplier lot code becomes the tenant-unique internal lot number. | `J/procurement/ReceivingService.java:79-188,120-125` | Works (`GoodsReceiptTest`). **BREAK** two suppliers with the same lot code collide (`audit/supply.md` F11) |
| 5 | Incoming QC | Release, or fail: a failed lot reverses stock and GRNI, reopens the PO line and raises an NCR. | `J/quality/QualityService.java:71` | Works (`ManufacturingIntegrationTest.failedIncomingInspectionReversesStockAndClearing`) |
| 6 | Supplier invoice | FINANCE matches per released receipt; quantity ≤ received and not invoiced; price variance to PPV; duplicate supplier reference refused; tax through `PayablesPostings`. Any variance posts at once; status `VARIANCE` is informational. | `J/procurement/SupplierInvoiceService.java:61-82,113-175,255-262,303-325` | Works (`SupplierInvoiceTest`). **BREAK** no tolerance or payment hold (SCM-021; `audit/supply.md` F9) |
| 7 | Payment | Payment runs and allocation (V27); supplier payments need an independent approver. Supplier refunds post immediately (V48). Write-offs need approval. | `J/payables/SupplierRefundService.java:46-47` | Works (`SupplierPaymentTest`). **BREAK** single-person supplier refunds (`audit/platform.md` F10) |
| 8 | Supplier return | WAREHOUSE returns released stock with a debit note, reversing GRNI for the uninvoiced part and AP for the invoiced part. | `J/procurement/SupplierReturnService.java:43-140` | Works (`SupplierReturnTest`) |
| 9 | Landed cost | Nothing. PPV is expensed; lot costs are never revalued; freight and duty cannot be capitalised. | `SupplierInvoiceService.java:28-37` | MISSING (MFA-012, SCM-010) |
| 10 | Close a PO | Cancel only while nothing is received; close short with a reason. | `PurchaseOrderService.java:196-250` | Works |

Test coverage: steps tested separately through fixtures; no chained scenario test (TST-017, scenario B).

## 3. Plan to produce

| # | Step | What happens today | Code | Status |
|---|---|---|---|---|
| 1 | Planning (MRP) | Infinite capacity, lot-for-lot, single bucket. Gross demand = the material snapshot of DRAFT and APPROVED MOs. Supply = released stock, QUARANTINE stock, open MOs and incoming POs. Suggestions only; nothing is stored. `LocalDate.now()` uses the JVM time zone. | `J/reporting/MrpPlanner.java:22,114,139,146` | Works (`MultiLevelMrpTest`). **BREAK** sales orders and forecasts are not demand; quarantine counted as supply (APS-001; `audit/manufacturing.md` F8) |
| 2 | BOM | PLANNER drafts and approves. Approval checks that every semi-finished component has an approved BOM and refuses cycles. Approved BOMs are immutable. The active revision is the newest approved one. | `J/catalog/CatalogService.java:119-142`; `BomService.java:143`; `BomGraph.java:99,150`; `V2:7,22` | Works (`MultiLevelBomTest`). **BREAK** the same person drafts and approves (MFG-003); no effectivity or OBSOLETE (`audit/manufacturing.md` F10) |
| 3 | Create MO | Approved revision only. Requirements snapshotted to `order_materials`; routing to `mo_operations` (frozen by trigger). Approval policy with approver ≠ creator. | `J/manufacturing/ManufacturingService.java:62,127,145`; `V10:341` | Works (`ManufacturingIntegrationTest.orderMaterialSnapshotSurvivesFutureBomChanges`) |
| 4 | Schedule | Deterministic finite-capacity forward scheduler over machines with calendars, maintenance blocks, priorities, dependencies, alternates and pins. Runs DRAFT → PUBLISHED → SUPERSEDED. Nothing outside `scheduling` reads the published run; publishing needs no second person. | `J/scheduling/ScheduleEngine.java:18`; `ScheduleService.java:226` | Works (`FiniteCapacitySchedulingTest`, `ScheduleRunTest`). **BREAK** schedule is advisory (`audit/manufacturing.md` F7) |
| 5 | Reserve | FIFO from RELEASED lots, `FOR UPDATE`, all or nothing. Any warehouse, any site. | `ManufacturingService.java:214-246` | Works (`concurrentFinalStockReservationsHaveOneWinner`). **BREAK** ignores warehouse and site (`audit/supply.md` F3) |
| 6 | Issue | Re-checks RELEASED per lot; refuses a machine under maintenance; ledger issue; Dr WIP / Cr RAW_INVENTORY at lot cost. After issue the order cannot be cancelled and there is no material return. | `ManufacturingService.java:249-290,346` | Works. **BREAK** no reversal after issue (MFG-025); no negative test for quarantined material (MFG-039) |
| 7 | Operations | Start (skill and machine checks), pause, resume, quantity reports, finish; append-only time logs. Quantity reports can queue offline and replay; the server stamps `created_at` at replay. | `OperationService`; `J/manufacturing/OperationCommands.java:42-49` | Works (`OperationTrackingTest`, `QueuedWritesTest`). **BREAK** capture time lost (MES-016) |
| 8 | Complete | OPERATOR enters labour and machine cost as free amounts: Dr WIP / Cr CONVERSION_CLEARING. Output becomes a QUARANTINE lot with a FINAL inspection in the first FINISHED (or RAW for semi-finished) warehouse by id. WIP moves to FG (or RAW); scrap to SCRAP_EXPENSE. (Lead) | `ManufacturingService.java:385-480,409-421,424-428` | Works (`ManufacturingIntegrationTest`). **BREAK** operator-typed cost, clearing never relieved (MFA-002, MFA-003); output warehouse ignores the MO's factory (`audit/supply.md` F2) |
| 9 | Close | Requires `wip_cost = 0`. WIP in the GL is never reconciled to open orders. | `ManufacturingService.java:336-340`; `PeriodCloseQuery.java:537-566` | Works. **BREAK** no WIP reconciliation (FIN-035) |
| 10 | Measure (OEE) | A × P × Q from records; planned stops removed from planned time. OPERATOR may flag shortages and other non-maintenance stops as planned. | `J/performance/OeeCalculator.java:119-122,199-213`; `MaintenanceRules.java:202` | Works. **BREAK** availability can be inflated (MES-013) |

## 4. Quality and recall

| # | Step | What happens today | Code | Status |
|---|---|---|---|---|
| 1 | Lot quality state | `lots.status` ∈ QUARANTINE, RELEASED, REJECTED. Receipts, production output and customer returns enter QUARANTINE with an inspection. Only RELEASED lots can be reserved, issued or dispatched. | `V1:14`; `ManufacturingService.java:223,259`; `SalesService.java:299` | Works (`ManufacturingIntegrationTest.heldFinishedLotCannotBeDispatched`) |
| 2 | Inspection | A decision sets RELEASED or REJECTED. Every FAILED inspection raises an NCR. No in-process inspection or hold point. | `J/quality/QualityService.java:71` | Works. MISSING in-process inspection (QMS-002) |
| 3 | NCR | A manual NCR on a released lot quarantines it. Dispositions: scrap, use-as-is (independent approval), return to supplier, rework. `settleLot` lifts the hold. | `J/quality/NcrService.java:80,136`; `QualityRules.java:112-130` | Works (`NcrDispositionTest`) |
| 4 | Found stock | A positive stock adjustment creates a RELEASED lot with no inspection. | `J/inventory/AdjustmentPosting.java:303` | **BREAK** bypasses QC (`audit/manufacturing.md` F12) |
| 5 | Trace | `lot_genealogy_links` joins issued reservations to the MO's output lots, transfers, rework and customer returns. A recursive CTE walks forward and backward. Every lot issued to an MO links to every output lot of that MO. Every role can read traces. | `V14:36-40`; `J/traceability/TraceService.java:65,70`; `TraceController.java:11` | Works (`TraceEngineTest`). Over-broad but safe; open to every role (`audit/manufacturing.md` F13, F14) |
| 6 | Recall containment | The recall stores the affected set and raises a RECALL NCR on each RELEASED lot in stock. Lots that are ALREADY_HELD, AWAITING_INSPECTION or UNDER_NCR are classified and skipped, not held under the recall. A later PASSED inspection or NCR disposition releases them; they can then be reserved and dispatched while the recall is CONTAINED. (Lead) | `J/traceability/RecallService.java:188-195,396` | **BREAK** recall leak (QMS-015, P0) |
| 7 | Customer notification | Recorded manually and exported as CSV. Nothing is sent. | `RecallService` | PARTIAL (QMS-029) |
| 8 | Recall close | Every customer notified and every lot the recall held dispositioned, or an override with a reason from a second person. Counts only lots with containment HELD. | `RecallService.java:330` | Works (`RecallTest`). **BREAK** skipped lots never need disposition (QMS-030) |

Test coverage: scenario C is marked VERIFIED COMPLETE (TST-018, `RecallTest`), but `RecallTest` line 74 asserts the
skip, and no test covers a skipped lot being released later (`audit/manufacturing.md` F1).

## 5. Maintenance

| # | Step | What happens today | Code | Status |
|---|---|---|---|---|
| 1 | Work order | Corrective or preventive: REQUESTED → APPROVED (by a different person) → SCHEDULED → IN_PROGRESS → COMPLETED. Preventive plans generate orders. | `V11:71` | Works (`PreventiveMaintenanceTest`) |
| 2 | Machine status | A machine in MAINTENANCE blocks material issue and operation start. Maintenance windows and open downtime block the scheduler. | `ManufacturingService.java:255`; `ScheduleInputs.java:79,92` | Works (`RoutedOperationMaintenanceTest`, `ScheduleStalenessTest`) |
| 3 | Spare parts | Issued FIFO from released lots through the stock ledger (`MAINTENANCE_ISSUE`), returned at issue value (`MAINTENANCE_RETURN`); Dr / Cr `MAINTENANCE_EXPENSE`. | `J/maintenance/SparePartService.java:68`; README posting table | Works (`SparePartTest`) |
| 4 | Labour | Posts to `MAINTENANCE_EXPENSE`. The default rate is 1,500 (LKR) when no setting exists. No asset or cost-centre dimension. | `J/maintenance/WorkOrderService.java:350`; `MaintenanceRules.java:47,50` | Works. **BREAK** hard-coded rate; no dimension (EAM-014) |
| 5 | Downtime | Append-only, non-overlapping events with fixed reason codes. The reporter (OPERATOR included) can mark non-maintenance reasons as planned. | `MaintenanceRules.java:202`; `DowntimeService.java:27`; `V11:153` | Works (`DowntimeTest`). **BREAK** planned-stop abuse (MES-013) |
| 6 | Metrics | MTTR = mean duration of closed breakdowns; MTBF = (shift time − downtime in shift) / breakdown count. | `MaintenanceMetrics.java:213-214` | Works |
| 7 | Assets | Asset = machine. No hierarchy, lifecycle, contracts or warranties. | absence | MISSING (EAM-002, EAM-003) |

## 6. Period close

| # | Step | What happens today | Code | Status |
|---|---|---|---|---|
| 1 | Posting guard | `Store.journal` checks the period; a trigger refuses an entry insert in a closed period. | `J/platform/Store.java:247-255`; `V24:219-228` | Works (`ManufacturingIntegrationTest.closedPeriodRollsBackProductionIncludingInventory`) |
| 2 | Checklist (V28) | Blocking checks: trial balance, AR, AP and inventory reconciliation, pending approvals. Warnings: GRNI, uninvoiced deliveries, advances, review accounts. Closing from the checklist is refused while a check blocks. | `J/accounting/PeriodCloseQuery.java:30-50`; `PeriodCloseService.java:195` | Works (`PeriodCloseChecklistTest`) |
| 3 | Admin close | `/api/admin/periods/close` closes in date order **without** evaluating the checklist. A test asserts this is intended. (Lead) | `J/admin/PeriodService.java:64-97`; `PeriodCloseChecklistTest.java:324-345` | **BREAK** close bypass (FIN-030, P0) |
| 4 | Inventory and WIP | Stock valuation reconciles to RAW_INVENTORY + FG_INVENTORY. The WIP balance is only printed. `CONVERSION_CLEARING` is not checked. | `PeriodCloseQuery.java:536-566` | **BREAK** WIP and clearing unreconciled (FIN-035, FIN-048; `audit/finance.md` F5, F6) |
| 5 | Corrections before close | Any entry can be reversed from the GL, including document-owned SYSTEM entries. A later document reversal can post a second opposite entry. | `J/accounting/ReversalService.java:37-56`; `ReceivablesRules.java:134-143` | **BREAK** (FIN-006, FIN-031, FIN-041, P0) |
| 6 | DB edge | A balanced pair of lines could be appended to a posted entry in a closed period; application code never does it. | `V24:219-228,246-262` | Gap (FIN-001; `audit/finance.md` F9) |
| 7 | Reopen | The latest closed period is reopened with a reason by one FINANCE or ADMIN user. | `PeriodService.java:101-114` | **BREAK** no second person (`audit/finance.md` F3) |
| 8 | Year end | Not built. The balance sheet shows computed current earnings, never retained earnings. V49 is reserved by another session. | `StatementsQuery.java:46-47` | MISSING (FIN-009 note) |
| 9 | Bank | No bank reconciliation; a manual tick-box only. V50 is reserved. | — | MISSING (FIN-011) |

Test coverage: scenario E is marked VERIFIED COMPLETE (TST-020) on `PeriodCloseChecklistTest` and
`AccountingPeriodTest`, and the same test class asserts the bypass in step 3.

## All breaks in one table

| # | Flow | Break | Rows | Severity in audit | EP |
|---|---|---|---|---|---|
| B1 | Cash, close | GL reversal of document-owned entries | FIN-006, FIN-031, FIN-041 | High | EP-1 |
| B2 | Close | Admin close bypasses the checklist | FIN-030 | High | EP-1 |
| B3 | Recall | Containment leaks held, pending and NCR lots | QMS-015, QMS-030 | High | EP-1 |
| B4 | Cash | Credit limit warning only; legacy sale and dispatch unchecked | CRM-022 | High | EP-1 |
| B5 | Cash | SALES edits the credit limit | CRM-024 | High | EP-1 |
| B6 | Cash | Dunning hold does not block | CRM-023 | High | EP-1 |
| B7 | Produce | BOM approval without maker-checker | MFG-003 | High | EP-1 |
| B8 | Stock | Cycle-count variance at posting time | WMS-019 | Medium | EP-1 |
| B9 | Produce, cash | Output and returns to the first warehouse by id; reservation ignores site | ORG-002, WMS-011 | High | EP-2 |
| B10 | Cash, pay | Random, non-sequential document numbers | WF-011, ORG-014 | High (foundation) | EP-2 |
| B11 | Cash, pay, close | Single-person refunds, credit notes, reopen | WF-023, FIN-026 | Medium | EP-4 |
| B12 | Produce | Operator-typed conversion cost; clearing never relieved | MFA-002, MFA-003 | High | EP-5 |
| B13 | Close | WIP not reconciled | FIN-035, FIN-048 | Medium | EP-5 |
| B14 | Cash | No sales reservation; delivery not a document | WMS-011, LOG-001 | Medium | EP-6 |
| B15 | Pay | Supplier lot code collision | WMS-007 | Medium | EP-1 or EP-6 |
| B16 | Pay | No invoice tolerance or hold | SCM-021 | Medium | EP-7 |
| B17 | Pay | No requisition | SCM-001 | — | EP-7 |
| B18 | Cash | Customer return without RMA | LOG-015 | Medium | EP-4 / EP-6 |
| B19 | Produce | MRP without sales or forecast demand; quarantine as supply | APS-001 | Medium | EP-8 |
| B20 | Produce | Schedule advisory only | APS-026 | Medium | EP-8 |
| B21 | Produce | No reversal after issue | MFG-025 | Medium | EP-8 |
| B22 | Produce | Offline capture time lost; planned-stop abuse | MES-016, MES-013 | Medium | EP-8 |
| B23 | Quality | Found stock bypasses QC | QMS-024 | Low | EP-8 |
| B24 | Cash | No pricing control; quotation revisions lost | CRM-018, CRM-019, CRM-007 | High / Medium | EP-9 |
| B25 | Cash | Tax invoice lacks seller TIN and VAT number | L10N-008 | High (specialist) | EP-12 |
| B26 | Lead | No lead or opportunity | CRM-001, CRM-002 | — | EP-9 |

Supplier lot collision (B15) is not named in the agreed EP-1 list; it is a small change and the supply audit groups
it with the count fix in subphase SUP-1.
