---
id: workforce.overview
title: What the Workforce page shows each role
module: WORKFORCE
page: /workforce
roles: ALL
keywords: workforce, hr, staff, employees page, attendance, who can see workforce, workforce tabs
---
Workforce holds employee records, weekly rosters, attendance and timesheets, leave, labour cost and the payroll preparation export. Which tabs you see depends on your role.

- My time & leave: anyone whose user account is linked to an employee record.
- Employees and Rosters: everyone.
- Attendance & timesheets and Leave: ADMIN, HR and PLANNER.
- Labour cost: ADMIN and FINANCE.
- Payroll export: ADMIN, HR and FINANCE.

The strip at the top shows Timesheets awaiting your approval, Leave awaiting your decision and Crew gaps this week.

---
id: workforce.my-time
title: Clock in, clock out and submit my timesheet
module: WORKFORCE
page: /workforce?tab=mine
roles: ALL
keywords: clock in, clock out, my timesheet, my hours, attendance, punch in, submit timesheet, my leave balance
---
If your user account is linked to an employee record, My time & leave lets you clock in and out, see your week and your leave.

1. Open Workforce and choose My time & leave.
2. Choose Clock in now when you start. When you finish, choose Clock out and enter any Unpaid break (minutes).
3. Pick the week and check the rostered, attended and overtime hours.
4. Choose Submit week for approval (Resubmit week if it was returned).

Leave this year shows each type's Allowance, Approved, Pending and Remaining days. A different supervisor approves your own week.

---
id: workforce.employees
title: Add or edit an employee
module: WORKFORCE
page: /workforce?tab=employees
roles: ADMIN, HR
keywords: new employee, add employee, staff record, employee number, link user to employee, employee grade, hire date
---
HR keeps the employee records. Only what HR needs is stored: no national ID numbers, bank details, salary or date of birth.

1. Open Workforce and choose the Employees tab.
2. Choose New employee.
3. Enter the Employee number, Name, Department, Position and Employment type (Full time, Part time, Contract or Temporary).
4. Optionally set the Grade (for labour rates), Hire date, End date, Contact phone and the User account to link.
5. Choose Create employee.

Open an employee to Edit employee, Set skill, Add labour rate or Set allowance for leave. Statuses: Active, On leave, Left.

---
id: workforce.rosters
title: Roster employees on shifts
module: WORKFORCE
page: /workforce?tab=rosters
roles: ADMIN, HR, PLANNER
keywords: roster, shift roster, duty roster, assign shift, weekly roster, copy roster, day off, crew gap
---
A roster assigns an employee to a work center and a shift of that work center's calendar for a week. Everyone can read rosters; supervisors change them.

1. Open Workforce and choose the Rosters tab, then pick the week.
2. Choose Assign shift, pick the Employee, Work center, Shift and optional Days, then Assign shift.
3. To change one date only, select the employee's day and choose Day off or Different shift, then Save day.
4. Choose Copy a week to copy every assignment from an earlier week.

Holidays on the calendar are kept free automatically. Crew gaps show where fewer people are rostered than the routing crew needs.

---
id: workforce.timesheets
title: Record attendance and approve timesheets
module: WORKFORCE
page: /workforce?tab=attendance
roles: ADMIN, HR, PLANNER
keywords: approve timesheet, timesheet approval, attendance entry, sign-in sheet, overtime, return timesheet, correct attendance
---
Supervisors record attendance and approve or return weekly timesheets. Nobody approves their own week.

1. Open Workforce and choose Attendance & timesheets.
2. Under Attendance entries, use Clock in an employee, Record attendance (a complete entry from a sign-in sheet), Clock out, Correct or Void.
3. Under Timesheets, filter by Awaiting approval and open a timesheet.
4. Choose Approve, or Return with what needs fixing.

Statuses: Not submitted, SUBMITTED (awaiting approval), RETURNED, APPROVED. Approved weeks freeze their attendance. HR sets the daily and weekly overtime thresholds with Overtime rules.

---
id: workforce.leave
title: Request and approve leave
module: WORKFORCE
page: /workforce?tab=leave
roles: ALL
keywords: leave, apply leave, annual leave, sick leave, casual leave, approve leave, leave balance, half day
---
Employees request their own leave from My time & leave; supervisors can request leave for an employee and decide requests on the Leave tab.

1. Choose Request leave (or Request leave for an employee on the Leave tab).
2. Pick the Leave type, First day and Last day, and the half-day options if needed, then Request leave.
3. A supervisor (ADMIN, HR or PLANNER) who did not request it and is not the employee opens the Leave tab and chooses Approve or Reject.

Statuses: PENDING, APPROVED, REJECTED, CANCELLED. Leave days count the workspace leave weekdays. HR keeps Leave types (days a year, paid or unpaid) and personal allowances.

---
id: workforce.labour-cost
title: Labour cost rates and the labour cost report
module: WORKFORCE
page: /workforce?tab=cost
roles: ADMIN, FINANCE
keywords: labour cost, labor cost, hourly rate, grade rate, wage rate, idle cost, labour rate
---
Labour cost multiplies attended and productive hours by hourly rates, per work center and week. It is a report only; nothing posts to the ledger.

1. Open Workforce and choose Labour cost.
2. Choose Grade rate, enter the Grade, Hourly rate (Rs.) and Effective from, then Add rate.
3. For one person, open the employee and choose Add labour rate; it overrides the grade rate.
4. Read Attended, Productive, Idle cost and Hours without a rate.

Rates are kept from their effective date until a later rate.

---
id: workforce.payroll-export
title: Export payroll preparation data
module: WORKFORCE
page: /workforce?tab=payroll
roles: ADMIN, HR, FINANCE
keywords: payroll, payroll export, salary sheet, overtime hours, payroll csv, pay period, epf etf
---
Payroll export lists, per employee, normal and overtime hours, leave days by type and absences for a period, and downloads them as CSV. It is preparation data only: no statutory deductions (such as EPF, ETF or PAYE) or payslips are calculated.

1. Open Workforce and choose Payroll export.
2. Set From and To.
3. Review the table, including Approved weeks.
4. Choose CSV to download.

Every download is audited.
