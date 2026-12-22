---
id: manufacturing.orders-list
title: Find and filter manufacturing orders
module: MANUFACTURING
page: /manufacturing
roles: ALL
keywords: manufacturing orders, MO list, production orders, job orders, find an order, active orders, work orders list
---
The Manufacturing orders page lists every production order, with counts for active orders, orders awaiting approval, orders in production and orders in quality review.

1. Open Manufacturing orders.
2. Pick a filter tab: All orders, Active, Draft, Completed or Closed.
3. Type in the search box to find an order by order number, customer, product or work center.
4. Select a row to open the order drawer with its lifecycle, material snapshot, operations, cost reconciliation and document activity.

---
id: manufacturing.create-order
title: Create a manufacturing order
module: MANUFACTURING
page: /manufacturing
roles: ADMIN, PLANNER
keywords: new manufacturing order, create MO, create production order, make to order, make to stock, plan production, new job
---
A planner creates a manufacturing order from an approved BOM revision, either for a customer order line (make to order) or for stock. The new order starts as DRAFT and needs an independent approval.

1. Open Manufacturing orders and choose New manufacturing order.
2. Optionally pick a Customer order line; the product and the unplanned quantity then come from that line. Leave it empty to make to stock.
3. Pick the Product & approved BOM (optional when a customer order line is chosen).
4. Enter the Planned quantity (pieces), choose the Work center, the Priority (Normal, High or Urgent) and the due date.
5. Choose Create order.

Material requirements are snapshotted from the BOM revision, so later BOM changes do not alter this order.

---
id: manufacturing.order-statuses
title: What manufacturing order statuses mean
module: MANUFACTURING
page: /manufacturing
roles: ALL
keywords: MO status, order status, production status, DRAFT, RELEASED, QUALITY_REVIEW, ON_HOLD, order lifecycle
---
A manufacturing order moves through approval, material reservation and issue, production, quality review and closing. The order drawer shows these steps as a lifecycle bar.

Statuses:
- DRAFT: created, waiting for approval by someone other than the creator.
- APPROVED: approved; materials can now be reserved.
- MATERIALS_RESERVED: released stock lots are reserved for the order.
- RELEASED: materials issued to production; work can start.
- IN_PROGRESS: production has started.
- ON_HOLD: work was paused; resume it to continue.
- PARTIALLY_COMPLETED: some output posted, quantity still remaining.
- QUALITY_REVIEW: all quantity posted; final inspections are pending.
- COMPLETED: production and quality reviews are finished.
- CLOSED: the order was reconciled and closed.
- CANCELLED: cancelled before materials were issued.

---
id: manufacturing.approve-order
title: Approve a manufacturing order
module: MANUFACTURING
page: /manufacturing
roles: ADMIN, PLANNER
keywords: approve MO, approve manufacturing order, approve production order, second approval, independent approval, order approval
---
A draft manufacturing order must be approved by a different authorised person than the one who created it. Who can approve follows the manufacturing order approval policy (planners by default; an administrator always can).

1. Open Manufacturing orders and choose the Draft tab.
2. Open the order.
3. Choose Approve order. The order becomes APPROVED.

If you created the order yourself, the drawer says it needs approval from someone else and the button is not shown.

---
id: manufacturing.reserve-materials
title: Reserve materials for a manufacturing order
module: MANUFACTURING
page: /manufacturing
roles: ADMIN, PLANNER, WAREHOUSE
keywords: reserve materials, allocate stock, material reservation, reserve stock for MO, shortage, insufficient stock
---
Reserving materials sets aside released stock lots for every material in the order's snapshot, oldest lots first. Lots in quarantine, rejected or on recall hold are never reserved.

1. Open the APPROVED manufacturing order.
2. Choose Reserve materials. The order becomes MATERIALS_RESERVED.

If there is not enough released stock, the reservation is refused with "Insufficient released stock. Run material planning to resolve shortages." Check Material planning, receive or release stock, then try again.

---
id: manufacturing.issue-materials
title: Issue materials and release an order to production
module: MANUFACTURING
page: /manufacturing
roles: ADMIN, WAREHOUSE
keywords: issue materials, material issue, release order, release to production, issue stock to production, WIP
---
The warehouse issues the reserved lots to production, which moves their cost into work in progress and releases the order. The order becomes RELEASED.

1. Open the MATERIALS_RESERVED manufacturing order.
2. Choose Issue materials & release.

The issue is refused while the order's work center is under maintenance, while a reserved lot is held by quality control or on recall hold, or when the accounting period is closed.

---
id: manufacturing.start-production
title: Start, pause and resume production
module: MANUFACTURING
page: /shopfloor
roles: ADMIN, PLANNER, OPERATOR
keywords: start production, start order, pause order, put on hold, resume production, resume work, on hold
---
Operators and planners start released orders on the Shop floor. An order with a routing starts with its first operation; an order without a routing has its own card under Orders without a routing.

1. Open Shop floor and pick the work center.
2. For an order without a routing, choose Start operation. The order becomes IN_PROGRESS.
3. To pause it, choose the pause button on its card. The order becomes ON_HOLD.
4. To continue, choose Resume work (or Resume production in the order drawer).

Starting or resuming is refused while the work center is under maintenance.

---
id: manufacturing.record-output
title: Record production output (good and scrap quantity)
module: MANUFACTURING
page: /shopfloor
roles: ADMIN, OPERATOR
keywords: record output, post production, production output, good quantity, scrap, finished goods, report production
---
Posting output records good and scrap quantity for an order that is IN_PROGRESS or PARTIALLY_COMPLETED. Good output goes into a new lot that waits for final quality review.

1. Open Shop floor (or the order drawer) and choose Record output.
2. Enter Good quantity (pieces) and Scrap quantity (pieces).
3. Optionally enter Additional labour cost (LKR), Additional machine cost (LKR) and Production notes / scrap reason.
4. Choose Post output.

When less than the planned quantity is posted the order is PARTIALLY_COMPLETED. When everything is posted it moves to QUALITY_REVIEW, and to COMPLETED once its final inspections pass in Quality control. Routed orders report quantities per operation instead.

---
id: manufacturing.close-or-cancel-order
title: Close or cancel a manufacturing order
module: MANUFACTURING
page: /manufacturing
roles: ADMIN, PLANNER
keywords: close order, close MO, reconcile order, cancel order, cancel MO, cancel production order
---
A planner closes a COMPLETED order once its work in progress has reconciled to zero, and can cancel an order only before materials are issued.

1. Open the order from Manufacturing orders.
2. For a COMPLETED order, choose Close reconciled order. It becomes CLOSED.
3. For a DRAFT, APPROVED or MATERIALS_RESERVED order, choose Cancel order. Reserved stock is released and the order becomes CANCELLED.

Orders whose materials are already issued cannot be cancelled.

---
id: manufacturing.child-orders
title: Create child orders for semi-finished shortages
module: MANUFACTURING
page: /manufacturing
roles: ADMIN, PLANNER
keywords: child order, sub-assembly order, semi-finished shortage, multi-level order, order structure, intermediate product
---
When a draft or approved order is short of a semi-finished material that has its own approved BOM, you can plan child orders for it from the order drawer.

1. Open the manufacturing order and look at its Order structure section.
2. Choose Create child orders for shortages.
3. Pick the Work center (defaults to the parent order's) and the Priority.
4. Confirm. One draft child order is created per short semi-finished material, and each needs an independent approval.

---
id: manufacturing.shop-floor
title: Work operations on the shop floor
module: MANUFACTURING
page: /shopfloor
roles: ADMIN, PLANNER, OPERATOR
keywords: shop floor, operator, operation queue, start operation, setup, report quantity, finish operation, skill override
---
The Shop floor shows one work center's queue of running, paused and ready operations, ordered by priority and due date.

1. Open Shop floor and pick your work center.
2. On a ready operation choose Start, or Start setup when the operation has setup time (Skip setup goes straight to the run).
3. After setup choose Setup done.
4. Choose Report to post good and scrap quantity, or Finish to report the last quantity and end the operation.
5. Use the pause button to pause, and Resume to continue.

If the operation requires a skill you do not hold, a planner can start it with an override and a reason. Other roles see the queue as view-only.

---
id: manufacturing.boms
title: Create and approve a bill of materials (BOM) revision
module: MANUFACTURING
page: /boms
roles: ADMIN, PLANNER
keywords: BOM, bill of materials, recipe, formula, BOM revision, approve BOM, copy BOM, components
---
A BOM revision lists the materials needed to make a product. Drafts can be edited; an approved revision never changes and is the only kind new orders can use.

1. Open Bills of materials and choose New BOM revision.
2. Pick the Finished or semi-finished product and enter a Revision reference (for example R04).
3. Enter the Base output (pieces) and Expected yield factor (0.98 for 98%).
4. Under Material components choose Add material for each component and quantity.
5. Choose Save draft revision.
6. Another planner opens the draft and chooses Approve revision.

To change an approved revision choose Copy to draft, edit it and approve it. Structure shows the multi-level tree and Compare shows differences between revisions.

---
id: manufacturing.routings
title: Create and approve a routing
module: MANUFACTURING
page: /routings
roles: ADMIN, PLANNER
keywords: routing, operations, process steps, setup minutes, run minutes, approve routing, current routing
---
A routing defines the operations that make a product, on which work centers and for how long. New manufacturing orders copy the product's current approved routing into operations for the Shop floor.

1. Open Routings & shifts and choose New routing.
2. Pick the Finished or semi-finished product and a Revision reference.
3. Choose Add operation for each step: Sequence, Operation name, Work center, setup and run minutes per unit, Crew, an optional Required skill and Minimum level, and Instructions.
4. Choose Save draft routing.
5. Another planner opens it and chooses Approve routing.

In the routing drawer, Make current picks which approved revision new orders use, Copy to new draft starts a change, and Compare shows differences.

---
id: manufacturing.shift-calendars
title: Set up shift calendars, holidays and overtime
module: MANUFACTURING
page: /routings?tab=calendars
roles: ADMIN, PLANNER
keywords: shift calendar, shifts, working hours, holiday, overtime, plant default calendar, work center hours
---
Shift calendars decide when each work center can work. They feed the production schedule and OEE planned time.

1. Open Routings & shifts and choose the Shift calendars tab.
2. Choose New shift to add a shift pattern: Code, Name, Starts, Ends, an optional break and the Weekdays.
3. Choose New calendar to group shift patterns into a calendar.
4. Choose Exceptions on a calendar to add a holiday or overtime for a date.
5. In Available hours by work center, pick each work center's calendar. Plant default uses the plant's default calendar.

A holiday cancels the shifts that start that day; overtime adds working time. Times are Asia/Colombo.

---
id: manufacturing.skills
title: Manage skills and the operator skill matrix
module: MANUFACTURING
page: /routings?tab=skills
roles: ADMIN, PLANNER
keywords: skills, skill matrix, operator qualification, certification, training level, qualified operator
---
Skills are qualifications that routing operations can require. The skill matrix records who holds each skill and until when.

1. Open Routings & shifts and choose the Skills tab.
2. Choose New skill and enter the Code, Name and an optional Description, then Create skill.
3. In the Skill matrix, select a person's cell for a skill.
4. Choose the Level (1 trainee to 5 expert), an optional Certified until date and Notes, then Save skill.

An operator without the required skill and level cannot start the operation unless a planner overrides it with a reason.

---
id: manufacturing.material-planning
title: Run material planning (MRP) and act on shortages
module: MANUFACTURING
page: /planning
roles: ADMIN, PLANNER, WAREHOUSE
keywords: MRP, material planning, shortages, material requirements, what to order, purchase recommendations, planned production, pegging
---
Material planning explodes open manufacturing order demand level by level, nets it against released stock, stock in inspection, open orders, incoming purchases and safety stock, and shows what to make and what to buy.

1. Open Material planning.
2. Choose a view: All materials, Planned production or Purchase recommendations.
3. In the Pegging column, select the requirements count to see which orders drive a material's demand.
4. For planned production choose Create MO (planners).
5. For a bought-in item choose Create purchase (planners and warehouse, with Sales and procurement in the plan).

Late starts are flagged when the start or order date has already passed. Planning assumes infinite capacity; finite capacity is in Production schedule.

---
id: manufacturing.work-centers
title: Register a work center and read its status
module: MANUFACTURING
page: /machines
roles: ALL
keywords: work center, machine, register machine, machine status, idle, running, maintenance status, production line
---
Work centers are the machines or lines where operations run. Their status follows recorded work, not machine sensors.

1. Planners choose New work center on the Work centers page.
2. Enter the Machine identifier, Work-center name, Process / machine type and Hourly operating rate (LKR).
3. Choose Register work center. It starts IDLE.
4. On any card choose Maintenance & history for status history, downtime, maintenance and 7-day OEE, or View assigned work for its orders.

Statuses:
- IDLE: no operation or order is running on it.
- RUNNING: an operation or order is running on it.
- MAINTENANCE: a maintenance work order is in progress; it cannot run production.

---
id: manufacturing.work-center-status-meter
title: Correct a work center status or record a meter reading
module: MANUFACTURING
page: /machines
roles: ADMIN, PLANNER, OPERATOR, MAINTENANCE
keywords: correct status, wrong machine status, meter reading, run hours, machine hours, hour meter
---
Planners can correct a wrong recorded status, and operators, planners and maintenance staff can record run-hour meter readings that drive run-hour preventive plans.

1. Open Work centers and choose Maintenance & history on the work center.
2. To fix the status, choose Correct status, pick the Actual status (Idle or Running) and enter a Reason, then confirm. Planners only.
3. To record hours, choose Meter reading, enter Run hours and optional Notes, then choose Record reading.

Maintenance status is set and cleared only by maintenance work orders, and meter readings never go backwards.

---
id: manufacturing.standard-costs
title: Create and approve a standard cost
module: MANUFACTURING
page: /costing
roles: ADMIN, FINANCE, PLANNER
keywords: standard cost, standard costing, cost version, cost roll-up, work-center rates, overhead rate, product cost
---
A standard cost is the expected cost per good unit of an item, computed from an approved BOM and routing and the work-center standard rates. It is saved as a draft and put in effect when approved; approved versions never change.

1. Open Standard costs & variances on the Standard costs tab.
2. Choose New standard and pick the Item, Effective from date, BOM revision, Routing, Standard lot size and Expected scrap %.
3. Choose Save draft, then open the draft and choose Approve. Recompute, Edit and Cancel draft are also available on drafts.
4. Use the Work-center rates view to set each work center's rate per hour and overhead.

Statuses:
- DRAFT: computed, not yet in effect.
- APPROVED: in effect from its date.
- SUPERSEDED: replaced by a newer approved version.
- CANCELLED: a draft that was cancelled.

---
id: manufacturing.cost-variances
title: Review cost variances of manufacturing orders
module: MANUFACTURING
page: /costing?tab=variances
roles: ADMIN, FINANCE, PLANNER, VIEWER
keywords: variance, cost variance, actual vs standard, material usage variance, yield variance, unfavourable variance, costing report
---
The Variances tab compares each manufacturing order's actual cost with its standard and splits the difference into variance types. It is a report; nothing is posted.

1. Open Standard costs & variances and choose the Variances tab.
2. Pick a roll-up: By month, By product, By work center or By variance type, and choose Completed orders, In progress (partial) or All orders with output.
3. Select a group to filter the Order variance register, or tick Unfavourable only.
4. Open an order to see its drill-down.

Variance types include Material price, Material usage, Substitution, Labour & machine rate, Setup efficiency, Run efficiency, Overhead efficiency, Overhead spending, Lot size, Yield / scrap and Unexplained / rounding.

---
id: manufacturing.cost-register
title: See production costs and the manufacturing cost register
module: MANUFACTURING
page: /reports
roles: ADMIN, PLANNER, FINANCE
keywords: production cost, cost register, WIP value, cost report, manufacturing cost, posted journal, costs and reports
---
Costs & reports shows posted manufacturing cost, unfinished WIP value, recorded good output and scrap, and how material and conversion cost reconcile to WIP, finished output and scrap.

1. Open Costs & reports.
2. Review Production cost composition and Cost reconciliation.
3. In the Manufacturing cost register, search for an order to see its estimated and actual materials, conversion, WIP and finished cost. Choose CSV to download it.
4. With Finance and accounting in your plan, the Posted journal section lists journal lines, filterable by account and posting date.
