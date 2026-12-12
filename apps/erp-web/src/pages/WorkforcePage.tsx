import { AnimatePresence } from 'motion/react';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useStateData, useWorkspace } from '../app/workspace';
import { Panel } from '../components';
import '../features/inventory/inventory.css';
import { AttendanceTab } from '../features/workforce/AttendanceTab';
import { LabourCostTab, PayrollTab } from '../features/workforce/CostTabs';
import { EmployeeDrawer } from '../features/workforce/EmployeeDrawer';
import { EmployeesTab } from '../features/workforce/EmployeesTab';
import { LeaveTab } from '../features/workforce/LeaveTab';
import { MyTimeTab } from '../features/workforce/MyTimeTab';
import { RostersTab } from '../features/workforce/RostersTab';
import { TAB_LABELS, useWorkforce, visibleTabs } from '../features/workforce/api';
import type { Me } from '../features/workforce/api';
import '../features/workforce/workforce.css';
import { writeBlock } from '../features/subscription/subscription';
import { fmt, num } from '../lib/format';
import { Tabs } from '../motion/motion';

/**
 * Route `/workforce` (V82, WORKFORCE plan module): My time & leave (any user linked to an employee record), Employees
 * (everyone; personal fields for ADMIN/HR and the employee), Rosters (everyone reads; supervisors assign), Attendance &
 * timesheets and Leave (ADMIN, HR, PLANNER), Labour cost (ADMIN, FINANCE) and Payroll export (ADMIN, HR, FINANCE).
 * `?tab=`, `?employee=` opens the employee drawer. Writes are refused while the workspace is read-only and are never
 * queued offline.
 */
export default function WorkforcePage() {
  const { user } = useWorkspace();
  const data = useStateData();
  const me = useWorkforce<Me>('/workforce/me');
  const tabs = visibleTabs(user.role, !!me.data?.employee);
  const [tab, setTab] = useTabParam(tabs, tabs[0]);
  const [params, update] = useUrlParams();
  const employee = params.get('employee');
  const blocked = writeBlock(data.licence, user.entitlements);
  const w = data.workforce;
  if (me.isPending)
    return (
      <Panel className="inventory-panel">
        <div className="server-loading">
          <div className="skeleton" />
        </div>
      </Panel>
    );
  const openEmployee = (id: string) => update({ employee: id });
  return (
    <>
      {w && (
        <div className="summary-strip">
          <div>
            <span>Timesheets awaiting your approval</span>
            <strong>{fmt(w.timesheets_awaiting_my_approval)}</strong>
          </div>
          <div>
            <span>Leave awaiting your decision</span>
            <strong>{fmt(w.leave_awaiting_my_approval)}</strong>
          </div>
          <div>
            <span>Crew gaps this week</span>
            <strong>{fmt(w.roster_gaps)}</strong>
          </div>
        </div>
      )}
      {me.isError && (
        <div className="form-error" role="alert">
          {(me.error as Error).message}
        </div>
      )}
      <Panel className="inventory-panel">
        <Tabs
          label="Workforce views"
          items={tabs.map((t) => ({
            value: t,
            label: TAB_LABELS[t],
            count:
              t === 'attendance' && num(w?.timesheets_awaiting_my_approval)
                ? num(w?.timesheets_awaiting_my_approval)
                : t === 'leave' && num(w?.leave_awaiting_my_approval)
                  ? num(w?.leave_awaiting_my_approval)
                  : undefined,
          }))}
          value={tab}
          onChange={setTab}
        />
        {tab === 'mine' && me.data?.employee && <MyTimeTab me={me.data} blocked={blocked} />}
        {tab === 'employees' && <EmployeesTab onOpen={openEmployee} blocked={blocked} />}
        {tab === 'rosters' && <RostersTab onOpenEmployee={openEmployee} blocked={blocked} />}
        {tab === 'attendance' && <AttendanceTab blocked={blocked} />}
        {tab === 'leave' && <LeaveTab blocked={blocked} />}
        {tab === 'cost' && <LabourCostTab blocked={blocked} />}
        {tab === 'payroll' && <PayrollTab />}
      </Panel>
      <AnimatePresence>
        {employee && (
          <EmployeeDrawer
            key={`employee-${employee}`}
            id={employee}
            blocked={blocked}
            onClose={() => update({ employee: null })}
          />
        )}
      </AnimatePresence>
    </>
  );
}
