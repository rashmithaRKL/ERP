---
id: scheduling.run-scheduler
title: Run the production scheduler
module: SCHEDULING_PERFORMANCE
page: /schedule
roles: ADMIN, PLANNER
keywords: run scheduler, production schedule, finite capacity, capacity planning, schedule orders, plan the week, scheduling run
---
The scheduler places every open operation on its work center from now, on finite capacity: shift calendars, holidays and overtime, maintenance windows and open downtime, one operation at a time per work center. The result is a draft run.

1. Open Production schedule and choose Run scheduler.
2. Set the Horizon (days), from 1 to 90 (28 by default).
3. Choose whether to Use alternate work centers and whether to Include draft orders.
4. Set how long an Open breakdown lasts (hours) when it has no maintenance window.
5. Add optional Notes and choose Run scheduler.

The new draft opens on the page so you can review and publish it.

---
id: scheduling.publish-schedule
title: Compare, publish or discard a schedule run
module: SCHEDULING_PERFORMANCE
page: /schedule
roles: ADMIN, PLANNER
keywords: publish schedule, compare schedule, discard draft, schedule run, published schedule, out of date schedule
---
A planner reviews a draft run and publishes it; operators, maintenance staff and viewers see only the published schedule.

1. Open Production schedule; the newest run is selected.
2. Choose Compare with published to see what changes against the current published run.
3. Choose Publish to make the draft the published schedule, or Discard to drop it.

The page warns when the published schedule may be out of date because orders, operations, maintenance windows, downtime or calendars changed since it was run. Run the scheduler again and publish the new run.

Statuses:
- DRAFT: a run not yet published.
- PUBLISHED: the schedule everyone follows.
- SUPERSEDED: a published run replaced by a newer one.
- DISCARDED: a draft that was dropped.

---
id: scheduling.gantt-and-pins
title: Read the Gantt and pin or move an operation
module: SCHEDULING_PERFORMANCE
page: /schedule
roles: ADMIN, PLANNER
keywords: Gantt, pin operation, move operation, reschedule, drag operation, fix start time, schedule chart
---
The Gantt shows work centers over time in Sri Lanka time. Hatched areas are maintenance or downtime and grey areas are not working. A pin fixes an operation's work center and start for every later run.

1. Open Production schedule and use Day or Week zoom, Earlier and Later to move through time.
2. Drag an operation that has not started to another time or work center, or select it and choose Pin / move.
3. Choose the Work center and Start (Sri Lanka time), add an optional Reason, and keep Run the scheduler again with this pin (new draft) ticked.
4. Confirm. To undo, select the operation and choose Remove pin.

Other roles can read the published Gantt but cannot move operations.

---
id: scheduling.late-orders
title: See late and unscheduled orders and capacity load
module: SCHEDULING_PERFORMANCE
page: /schedule
roles: ADMIN, PLANNER, OPERATOR, MAINTENANCE, VIEWER
keywords: late orders, projected completion, lateness, unscheduled orders, capacity load, overloaded work center, due date risk
---
The Orders panel of a schedule run shows each order's projected completion against its due date, and the Capacity load panel shows scheduled against available minutes per work center and day for the first two weeks.

1. Open Production schedule.
2. In Orders, choose Late (sorted by how late), Unscheduled or All orders.
3. Select an order to open it, or review Capacity load for overloaded days.

Statuses:
- SCHEDULED: all its open operations were placed.
- NO_ROUTING: shown as Unscheduled: no routing.
- BEYOND_HORIZON: work falls beyond the run's horizon.
- NO_OPEN_WORK: no open operations remain.

---
id: scheduling.oee
title: Read OEE and work-center performance
module: SCHEDULING_PERFORMANCE
page: /performance
roles: ADMIN, PLANNER, MAINTENANCE, QUALITY, VIEWER
keywords: OEE, overall equipment effectiveness, availability, performance, quality rate, machine efficiency, loss waterfall
---
Performance (OEE) measures each work center from real records: OEE = availability x performance x quality. Availability is logged run time against planned production time from the shift calendar, performance compares ideal minutes with run time, and quality is good against good plus scrap.

1. Open Performance (OEE).
2. Pick a period (7, 14, 30 or 90 days, or a From and To date), a Work center, and By day or By week.
3. Review Plant OEE with Availability, Performance and Quality, the OEE trend, the Loss waterfall and OEE by work center.
4. Select a cell in the heatmap to open that work center's day.

Days without planned time or records are labelled not scheduled, not measured or untimed, never 0 %. The Data coverage and quality panel explains what to fix.

---
id: scheduling.close-day
title: Close or recalculate an OEE day
module: SCHEDULING_PERFORMANCE
page: /performance
roles: ADMIN, PLANNER
keywords: close a day, close OEE day, freeze OEE, recalculate OEE, recalculate day, closed day
---
Closing a day freezes the OEE of a completed business day, so later calendar changes do not rewrite it. Days already closed stay unchanged.

1. Open Performance (OEE) and choose Close a day.
2. Pick the Business day (yesterday by default) and the Work center, or All work centers.
3. Choose Close day.

To apply a calendar change or a late downtime report to a closed day, open that day and choose Recalculate this day, give a Reason for the recalculation and choose Recalculate. The previous version stays in the history.

---
id: scheduling.utilization-and-losses
title: Review utilization, downtime and losses
module: SCHEDULING_PERFORMANCE
page: /performance
roles: ADMIN, PLANNER, MAINTENANCE, QUALITY, VIEWER
keywords: utilization, machine utilization, downtime by reason, six big losses, quality losses, busy time, idle time
---
The Performance (OEE) page also shows where time and output are lost.

1. Open Performance (OEE) and choose the period and work center.
2. Utilization shows busy time (setup, changeover and run) against shift time and against 24 hours.
3. Downtime by reason shows recorded downtime in shift time.
4. Six big losses and Quality losses show measured losses during and after production.
