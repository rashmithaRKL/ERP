---
id: maintenance.request-work-order
title: Request maintenance or report a breakdown
module: MAINTENANCE
page: /maintenance
roles: ADMIN, OPERATOR, PLANNER, MAINTENANCE
keywords: request maintenance, breakdown, machine broken, repair request, work order, maintenance request, job card
---
A maintenance request creates a corrective work order for a work center. A planner other than you approves it before a technician starts.

1. Open Maintenance. The Work orders tab opens first.
2. Choose Request maintenance.
3. Pick the Work center, describe the Problem and optional Details, and set the Priority (Normal, High or Urgent).
4. Under Machine stopped?, choose Yes to record open breakdown downtime (optionally with the Stopped at time), or No if it can keep running.
5. Choose Send request.

You can also report a breakdown from the work center drawer on the Work centers page.

---
id: maintenance.work-order-statuses
title: Work order lifecycle and statuses
module: MAINTENANCE
page: /maintenance
roles: ADMIN, PLANNER, MAINTENANCE
keywords: work order status, approve work order, schedule maintenance, start work, complete work, cancel work order, technician
---
A work order is approved by a planner, scheduled, worked by a technician and completed.

1. A planner opens the order and chooses Approve, optionally with a Window start, Window end and Technician.
2. A planner chooses Schedule (or Reschedule) to set the maintenance window.
3. A technician chooses Start work; the machine goes into maintenance.
4. While working, the technician records checklist results, Issue parts, Log labour and findings.
5. The technician chooses Complete work, enters Findings, Actions taken and the Run-hour meter; the machine returns to idle and its open downtime closes.

Statuses:
- REQUESTED: awaiting approval (by a different planner or administrator).
- APPROVED: approved, no window yet.
- SCHEDULED: window and technician set.
- IN_PROGRESS: work started.
- COMPLETED: work finished.
- CANCELLED: cancelled before start with Cancel order.

---
id: maintenance.spare-parts
title: Issue spare parts and log labour on a work order
module: MAINTENANCE
page: /maintenance
roles: ADMIN, MAINTENANCE
keywords: spare parts, issue parts, return parts, maintenance labour, log labour, maintenance cost, parts used
---
Technicians issue spare parts from stock and log labour hours on an in-progress work order; both are costed and posted.

1. Open Maintenance and open the work order.
2. Under spare parts, pick the Spare part and Quantity, then choose Issue parts. Only spare parts with available stock can be picked.
3. To give unused parts back, choose Return on the issue line and enter the quantity, then Return parts.
4. Enter the technician hours and choose Log labour. Negative hours reverse an earlier entry.

Labour is costed at the maintenance labour rate. Spare parts are items of the spare part type.

---
id: maintenance.preventive-plans
title: Create preventive maintenance plans
module: MAINTENANCE
page: /maintenance?tab=plans
roles: ADMIN, PLANNER
keywords: preventive maintenance, pm plan, service schedule, maintenance plan, checklist, run hours, generate work orders
---
A preventive plan creates a work order for a work center at a calendar interval, or at a run-hour interval, whichever comes first.

1. Open Maintenance and choose the Plans tab.
2. Choose New plan and pick the Work center.
3. Enter the Title, Every (days) and optionally Or every (run hours).
4. Set the First due date, Estimated duration (hours) and Priority.
5. Add checklist lines with Add item, then choose Create plan.
6. Choose Generate due orders and a Horizon to create the due work orders.

Generated orders are approved and scheduled on their due date; running it again never duplicates an order. Cancelling a preventive order skips that occurrence. Filter plans by Due in 7 days, Overdue, All active or Inactive.

---
id: maintenance.downtime
title: Report, close and correct downtime
module: MAINTENANCE
page: /maintenance?tab=downtime
roles: ADMIN, OPERATOR, PLANNER, MAINTENANCE
keywords: downtime, machine stop, stoppage, breakdown time, changeover, report downtime, close downtime
---
Downtime records when a work center was stopped and why. Stops of one machine never overlap.

1. Open Maintenance and choose the Downtime tab.
2. Choose Report downtime, pick the Work center and the Reason, and set Planned stop, Started and Ended (leave Ended empty while it is still stopped).
3. Choose Report downtime.
4. When the machine runs again, choose Close on the open event.

A planner can Correct a closed event (change the reason or times, or withdraw it). Reasons: Breakdown, Planned maintenance, Changeover, Material shortage, No operator, Quality hold, Utilities, Other.

Statuses: OPEN, CLOSED, Corrected (SUPERSEDED), Withdrawn (VOID).

---
id: maintenance.metrics
title: Maintenance metrics (MTBF, MTTR and downtime Pareto)
module: MAINTENANCE
page: /maintenance?tab=downtime
roles: ADMIN, PLANNER, MAINTENANCE, OPERATOR, VIEWER
keywords: mtbf, mttr, reliability, downtime pareto, downtime by reason, machine failures, maintenance kpi
---
The Downtime tab shows Downtime by reason as a Pareto and Reliability per work center for the last 7, 30 or 90 days.

MTBF (mean time between failures) is operating time divided by failures, using the work center's shift working time. MTTR (mean time to repair) is the average repair time. The table lists Failures, MTBF, MTTR and Downtime per work center.

The strip at the top of Maintenance also shows Open breakdowns, Awaiting approval, Work in progress and Overdue preventive plans.
