-- V82 (built as V52): workforce and HR basics. Employee records (optionally one-to-one with a user account and holding V10 skills),
-- weekly rosters on the existing shift calendars, attendance with append-only corrections, weekly timesheet approval,
-- leave types/allowances/requests, labour cost rates with effective dates, and the workspace overtime thresholds.
-- Personal data is deliberately minimal: no national ID numbers, bank details, salary or date of birth.
-- Rosters only read the V10 calendars: the V13 scheduler and V15 OEE planned time are unchanged.

-- ------------------------------------------------------------------ HR role
ALTER TABLE users DROP CONSTRAINT users_role_check;
ALTER TABLE users ADD CONSTRAINT users_role_check
  CHECK (role IN ('ADMIN','PLANNER','WAREHOUSE','OPERATOR','QUALITY','SALES','VIEWER','MAINTENANCE','FINANCE','HR'));

-- ------------------------------------------------------------------ WORKFORCE plan module
-- The optional module of entitlements/modules.json. The system STANDARD plan keeps "all modules", so every existing
-- workspace (and every workspace without a subscription) keeps everything; other plans gain it only when edited.
ALTER TABLE subscription_plans DROP CONSTRAINT subscription_plans_modules_check;
ALTER TABLE subscription_plans ADD CONSTRAINT subscription_plans_modules_check CHECK (
    modules <@ ARRAY['SALES_PROCUREMENT', 'QUALITY', 'MAINTENANCE', 'SCHEDULING_PERFORMANCE', 'FINANCE',
                     'ANALYTICS', 'TELEMETRY', 'WORKFORCE']::text[]);
ALTER TABLE subscription_plans DISABLE TRIGGER subscription_plan_guard;
UPDATE subscription_plans SET modules = array_append(modules, 'WORKFORCE')
WHERE system AND code = 'STANDARD' AND NOT ('WORKFORCE' = ANY (modules));
ALTER TABLE subscription_plans ENABLE TRIGGER subscription_plan_guard;

-- ------------------------------------------------------------------ settings
-- Overtime thresholds per workspace: attended minutes above daily_overtime_minutes on a day are overtime; attended
-- minutes of an ISO week above weekly_overtime_minutes (after daily overtime is taken out) are overtime too.
-- leave_weekdays: the ISO weekdays a leave request counts (bit 0 = Monday ... bit 6 = Sunday; default Monday-Saturday).
CREATE TABLE workforce_settings (
    tenant_id text PRIMARY KEY REFERENCES tenants(id),
    daily_overtime_minutes integer NOT NULL DEFAULT 480 CHECK (daily_overtime_minutes BETWEEN 60 AND 1440),
    weekly_overtime_minutes integer NOT NULL DEFAULT 2700 CHECK (weekly_overtime_minutes BETWEEN 60 AND 10080),
    leave_weekdays integer NOT NULL DEFAULT 63 CHECK (leave_weekdays BETWEEN 1 AND 127),
    updated_by text REFERENCES users(id),
    updated_at timestamptz NOT NULL DEFAULT now()
);

-- ------------------------------------------------------------------ employees
CREATE TABLE employees (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    number text NOT NULL CHECK (number ~ '^[A-Z0-9][A-Z0-9-]{0,19}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    department text NOT NULL CHECK (length(btrim(department)) BETWEEN 1 AND 80),
    position text NOT NULL DEFAULT '' CHECK (length(position) <= 80),
    employment_type text NOT NULL CHECK (employment_type IN ('FULL_TIME', 'PART_TIME', 'CONTRACT', 'TEMPORARY')),
    grade text CHECK (grade IS NULL OR grade ~ '^[A-Z0-9][A-Z0-9-]{0,19}$'),
    hire_date date NOT NULL,
    end_date date,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ON_LEAVE', 'LEFT')),
    phone text CHECK (phone IS NULL OR phone ~ '^[0-9+() -]{6,30}$'),
    user_id text,
    created_by text NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text REFERENCES users(id),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users(tenant_id, id),
    CHECK (end_date IS NULL OR end_date >= hire_date),
    CHECK (status <> 'LEFT' OR end_date IS NOT NULL)
);
CREATE UNIQUE INDEX employees_one_per_user ON employees(tenant_id, user_id) WHERE user_id IS NOT NULL;
CREATE INDEX employees_tenant_name ON employees(tenant_id, lower(name), id);
CREATE INDEX employees_tenant_grade ON employees(tenant_id, grade) WHERE grade IS NOT NULL;

-- Skills of an employee (V10 skill catalogue). A linked user's own user_skills count too (the higher level wins).
CREATE TABLE employee_skills (
    tenant_id text NOT NULL REFERENCES tenants(id),
    employee_id text NOT NULL,
    skill_id text NOT NULL,
    level integer NOT NULL CHECK (level BETWEEN 1 AND 5),
    updated_by text NOT NULL REFERENCES users(id),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, employee_id, skill_id),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    FOREIGN KEY (tenant_id, skill_id) REFERENCES skills(tenant_id, id)
);

-- ------------------------------------------------------------------ rosters
-- One weekly assignment per employee: a shift pattern of a shift calendar (the work center's calendar when a work
-- center is given; membership is checked when the roster is saved, so later calendar edits never fail on rosters) on
-- the ISO weekdays of the mask, for the week starting on Monday week_start. A CLOSED date of the
-- calendar is a holiday (no rostered shift). Day exceptions override single days.
CREATE TABLE roster_assignments (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    employee_id text NOT NULL,
    week_start date NOT NULL CHECK (extract(isodow FROM week_start) = 1),
    machine_id text,
    calendar_id text NOT NULL,
    pattern_id text NOT NULL,
    weekdays integer NOT NULL CHECK (weekdays BETWEEN 1 AND 127),
    created_by text NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by text REFERENCES users(id),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, employee_id, week_start),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    FOREIGN KEY (tenant_id, machine_id) REFERENCES machines(tenant_id, id),
    FOREIGN KEY (tenant_id, calendar_id) REFERENCES shift_calendars(tenant_id, id),
    FOREIGN KEY (tenant_id, pattern_id) REFERENCES shift_patterns(tenant_id, id)
);
CREATE INDEX roster_assignments_week ON roster_assignments(tenant_id, week_start, machine_id);

-- OFF: no shift that day. SHIFT: works the given pattern (and work center) that day instead.
CREATE TABLE roster_exceptions (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    employee_id text NOT NULL,
    day date NOT NULL,
    kind text NOT NULL CHECK (kind IN ('OFF', 'SHIFT')),
    machine_id text,
    calendar_id text,
    pattern_id text,
    reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 200),
    created_by text NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, employee_id, day),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    FOREIGN KEY (tenant_id, machine_id) REFERENCES machines(tenant_id, id),
    FOREIGN KEY (tenant_id, calendar_id) REFERENCES shift_calendars(tenant_id, id),
    FOREIGN KEY (tenant_id, pattern_id) REFERENCES shift_patterns(tenant_id, id),
    CHECK ((kind = 'OFF' AND pattern_id IS NULL AND calendar_id IS NULL AND machine_id IS NULL)
        OR (kind = 'SHIFT' AND pattern_id IS NOT NULL AND calendar_id IS NOT NULL))
);
CREATE INDEX roster_exceptions_day ON roster_exceptions(tenant_id, day);

-- ------------------------------------------------------------------ attendance
-- One clock-in/clock-out interval. work_date is the Asia/Colombo date of the clock-in (a night shift belongs to the
-- date it starts on). Append-only: an open entry may only get its clock-out (and break); a correction is a new row
-- naming the entry it replaces (corrects_id, at most once each), optionally voiding it. The effective entries are those
-- no later row corrects, and that are not voids.
CREATE TABLE attendance_entries (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    employee_id text NOT NULL,
    work_date date NOT NULL,
    clock_in timestamptz NOT NULL,
    clock_out timestamptz,
    break_minutes integer NOT NULL DEFAULT 0 CHECK (break_minutes BETWEEN 0 AND 720),
    source text NOT NULL CHECK (source IN ('SELF', 'SUPERVISOR', 'CORRECTION')),
    corrects_id text,
    voided boolean NOT NULL DEFAULT false,
    note text NOT NULL DEFAULT '' CHECK (length(note) <= 400),
    created_by text NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    closed_by text REFERENCES users(id),
    closed_at timestamptz,
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    FOREIGN KEY (tenant_id, corrects_id) REFERENCES attendance_entries(tenant_id, id),
    CHECK (clock_out IS NULL OR clock_out > clock_in),
    CHECK (clock_out IS NULL OR clock_out - clock_in <= interval '24 hours'),
    CHECK ((source = 'CORRECTION') = (corrects_id IS NOT NULL)),
    CHECK (NOT voided OR (corrects_id IS NOT NULL AND clock_out IS NOT NULL)),
    CHECK (source <> 'CORRECTION' OR length(btrim(note)) > 0)
);
CREATE UNIQUE INDEX attendance_corrected_once ON attendance_entries(tenant_id, corrects_id) WHERE corrects_id IS NOT NULL;
CREATE UNIQUE INDEX attendance_one_open ON attendance_entries(tenant_id, employee_id) WHERE clock_out IS NULL;
CREATE INDEX attendance_employee_day ON attendance_entries(tenant_id, employee_id, work_date);
CREATE INDEX attendance_tenant_clock ON attendance_entries(tenant_id, clock_in DESC, id DESC);

CREATE FUNCTION protect_attendance_entry() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Attendance is never deleted; record a correction instead';
  END IF;
  IF OLD.clock_out IS NOT NULL THEN
    RAISE EXCEPTION 'A closed attendance entry cannot change; record a correction instead';
  END IF;
  IF NEW.id <> OLD.id OR NEW.tenant_id <> OLD.tenant_id OR NEW.employee_id <> OLD.employee_id
     OR NEW.work_date <> OLD.work_date OR NEW.clock_in <> OLD.clock_in OR NEW.source <> OLD.source
     OR NEW.corrects_id IS DISTINCT FROM OLD.corrects_id OR NEW.voided <> OLD.voided
     OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at THEN
    RAISE EXCEPTION 'An open attendance entry may only be clocked out';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER attendance_entry_guard BEFORE UPDATE OR DELETE ON attendance_entries
    FOR EACH ROW EXECUTE FUNCTION protect_attendance_entry();

-- ------------------------------------------------------------------ timesheets
-- Weekly approval per employee. The totals are a snapshot taken at submission and again at approval (minutes).
CREATE TABLE timesheets (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    employee_id text NOT NULL,
    week_start date NOT NULL CHECK (extract(isodow FROM week_start) = 1),
    status text NOT NULL CHECK (status IN ('SUBMITTED', 'APPROVED', 'RETURNED')),
    rostered_minutes numeric(20,6) NOT NULL DEFAULT 0,
    attended_minutes numeric(20,6) NOT NULL DEFAULT 0,
    productive_minutes numeric(20,6) NOT NULL DEFAULT 0,
    overtime_minutes numeric(20,6) NOT NULL DEFAULT 0,
    leave_days numeric(6,1) NOT NULL DEFAULT 0,
    submitted_by text NOT NULL REFERENCES users(id),
    submitted_at timestamptz NOT NULL DEFAULT now(),
    decided_by text REFERENCES users(id),
    decided_at timestamptz,
    decision_note text NOT NULL DEFAULT '' CHECK (length(decision_note) <= 400),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, employee_id, week_start),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    CHECK ((status = 'SUBMITTED') = (decided_by IS NULL))
);
CREATE INDEX timesheets_status ON timesheets(tenant_id, status, week_start);

CREATE FUNCTION protect_timesheet() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Timesheets are never deleted';
  END IF;
  IF OLD.status = 'APPROVED' THEN
    RAISE EXCEPTION 'An approved timesheet cannot change';
  END IF;
  IF NEW.employee_id <> OLD.employee_id OR NEW.week_start <> OLD.week_start THEN
    RAISE EXCEPTION 'A timesheet keeps its employee and week';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER timesheet_guard BEFORE UPDATE OR DELETE ON timesheets
    FOR EACH ROW EXECUTE FUNCTION protect_timesheet();

-- ------------------------------------------------------------------ leave
-- Leave types with a default yearly allowance in days (fictional defaults; no statutory entitlement is implied).
CREATE TABLE leave_types (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    code text NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9-]{0,19}$'),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 80),
    yearly_days numeric(6,1) NOT NULL CHECK (yearly_days >= 0 AND yearly_days <= 366 AND yearly_days * 2 = round(yearly_days * 2)),
    paid boolean NOT NULL DEFAULT true,
    active boolean NOT NULL DEFAULT true,
    created_by text REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, code)
);

CREATE FUNCTION seed_default_leave_types(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO leave_types(id,tenant_id,code,name,yearly_days,paid) VALUES
    (p_tenant || '-leave-annual', p_tenant, 'ANNUAL', 'Annual leave', 14, true),
    (p_tenant || '-leave-casual', p_tenant, 'CASUAL', 'Casual leave', 7, true),
    (p_tenant || '-leave-sick', p_tenant, 'SICK', 'Sick leave', 7, true),
    (p_tenant || '-leave-unpaid', p_tenant, 'UNPAID', 'Unpaid leave', 30, false)
  ON CONFLICT DO NOTHING;
END; $$;
CREATE FUNCTION seed_tenant_leave_types() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_default_leave_types(NEW.id);
  RETURN NULL;
END; $$;
CREATE TRIGGER tenant_default_leave_types AFTER INSERT ON tenants FOR EACH ROW EXECUTE FUNCTION seed_tenant_leave_types();
SELECT seed_default_leave_types(id) FROM tenants;

-- A different allowance for one employee and year (replaces the type's yearly_days for that year).
CREATE TABLE leave_allowances (
    tenant_id text NOT NULL REFERENCES tenants(id),
    employee_id text NOT NULL,
    leave_type_id text NOT NULL,
    year integer NOT NULL CHECK (year BETWEEN 2000 AND 2100),
    days numeric(6,1) NOT NULL CHECK (days >= 0 AND days <= 366 AND days * 2 = round(days * 2)),
    note text NOT NULL DEFAULT '' CHECK (length(note) <= 200),
    updated_by text NOT NULL REFERENCES users(id),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, employee_id, leave_type_id, year),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    FOREIGN KEY (tenant_id, leave_type_id) REFERENCES leave_types(tenant_id, id)
);

-- A leave request inside one calendar year. start_half = starts at midday (the first day counts half), end_half = ends
-- at midday (the last day counts half); a one-day request with either flag is half a day. days is computed at request
-- time from the workspace's leave weekdays.
CREATE TABLE leave_requests (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    number text NOT NULL,
    employee_id text NOT NULL,
    leave_type_id text NOT NULL,
    start_date date NOT NULL,
    end_date date NOT NULL,
    start_half boolean NOT NULL DEFAULT false,
    end_half boolean NOT NULL DEFAULT false,
    days numeric(6,1) NOT NULL CHECK (days > 0),
    reason text NOT NULL DEFAULT '' CHECK (length(reason) <= 400),
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    requested_by text NOT NULL REFERENCES users(id),
    requested_at timestamptz NOT NULL DEFAULT now(),
    decided_by text REFERENCES users(id),
    decided_at timestamptz,
    decision_note text NOT NULL DEFAULT '' CHECK (length(decision_note) <= 400),
    cancelled_by text REFERENCES users(id),
    cancelled_at timestamptz,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    FOREIGN KEY (tenant_id, leave_type_id) REFERENCES leave_types(tenant_id, id),
    CHECK (end_date >= start_date),
    CHECK (extract(year FROM start_date) = extract(year FROM end_date)),
    CHECK (decided_by IS NULL OR decided_by <> requested_by)
);
CREATE INDEX leave_requests_employee ON leave_requests(tenant_id, employee_id, start_date);
CREATE INDEX leave_requests_status ON leave_requests(tenant_id, status, requested_at DESC, id DESC);

CREATE FUNCTION protect_leave_request() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Leave requests are never deleted; cancel the request instead';
  END IF;
  IF OLD.status IN ('REJECTED', 'CANCELLED') THEN
    RAISE EXCEPTION 'A rejected or cancelled leave request cannot change';
  END IF;
  IF NEW.employee_id <> OLD.employee_id OR NEW.leave_type_id <> OLD.leave_type_id OR NEW.start_date <> OLD.start_date
     OR NEW.end_date <> OLD.end_date OR NEW.start_half <> OLD.start_half OR NEW.end_half <> OLD.end_half
     OR NEW.days <> OLD.days OR NEW.requested_by <> OLD.requested_by THEN
    RAISE EXCEPTION 'A leave request keeps its employee, type, dates and days';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER leave_request_guard BEFORE UPDATE OR DELETE ON leave_requests
    FOR EACH ROW EXECUTE FUNCTION protect_leave_request();

-- ------------------------------------------------------------------ labour cost rates
-- Hourly rates per employee or per grade from an effective date (the latest rate on or before a date applies; an
-- employee rate wins over the grade rate). Append-only: a change is a new rate from a later date.
CREATE TABLE labour_rates (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    employee_id text,
    grade text CHECK (grade IS NULL OR grade ~ '^[A-Z0-9][A-Z0-9-]{0,19}$'),
    hourly_rate numeric(20,6) NOT NULL CHECK (hourly_rate > 0),
    effective_from date NOT NULL,
    note text NOT NULL DEFAULT '' CHECK (length(note) <= 200),
    created_by text NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, employee_id) REFERENCES employees(tenant_id, id),
    CHECK ((employee_id IS NULL) <> (grade IS NULL))
);
CREATE UNIQUE INDEX labour_rates_employee_from ON labour_rates(tenant_id, employee_id, effective_from) WHERE employee_id IS NOT NULL;
CREATE UNIQUE INDEX labour_rates_grade_from ON labour_rates(tenant_id, grade, effective_from) WHERE grade IS NOT NULL;
CREATE INDEX labour_rates_tenant_created ON labour_rates(tenant_id, created_at DESC, id DESC);
CREATE TRIGGER labour_rates_immutable BEFORE UPDATE OR DELETE ON labour_rates
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
