package lk.dexlanka.erp.workforce;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * Request bodies of the V52 workforce commands. Component names are the JSON field names and, serialized in declaration
 * order, the idempotency payload hash: never rename or reorder them; add new optional components at the end.
 */
public final class WorkforceCommands {
    private WorkforceCommands() {}

    static final String CODE = "^[A-Z0-9][A-Z0-9-]{0,19}$";
    static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    /** A local Asia/Colombo date and time ({@code yyyy-MM-ddTHH:mm}, optional seconds). */
    static final String LOCAL_TIME = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2})?";

    /**
     * {@code POST /api/workforce/employees} (ADMIN, HR). Personal data stays minimal: no national ID, bank details,
     * salary or date of birth. {@code userId} links the employee to a user account (one-to-one).
     */
    public record Employee(
            @NotBlank @Pattern(regexp = CODE) String number,
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 80) String department,
            @Size(max = 80) String position,

            @NotBlank @Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT|TEMPORARY")
            String employmentType,

            @Pattern(regexp = CODE) String grade,
            @NotBlank @Pattern(regexp = DATE) String hireDate,
            @Pattern(regexp = DATE) String endDate,
            @Pattern(regexp = "ACTIVE|ON_LEAVE|LEFT") String status,
            @Pattern(regexp = "^[0-9+() -]{6,30}$") String phone,
            @Size(max = 64) String userId) {}

    /** {@code POST /api/workforce/employees/{id}/skills} (ADMIN, HR, PLANNER): sets a V10 skill level 1–5. */
    public record EmployeeSkill(
            @NotBlank @Size(max = 64) String skillId,
            @NotNull @Min(1) @Max(5) Integer level) {}

    /** {@code POST /api/workforce/employees/{id}/skills/remove}. */
    public record RemoveSkill(@NotBlank @Size(max = 64) String skillId) {}

    /**
     * {@code POST /api/workforce/rosters} (ADMIN, HR, PLANNER): the employee's shift for the week starting Monday
     * {@code weekStart}. With a work center the calendar is the work center's; otherwise {@code calendarId} names it.
     * {@code weekdays} are ISO weekdays 1 (Monday) … 7 (Sunday); empty = the pattern's own days. Replaces an existing
     * assignment of that week.
     */
    public record Roster(
            @NotBlank @Size(max = 64) String employeeId,
            @NotBlank @Pattern(regexp = DATE) String weekStart,
            @Size(max = 64) String machineId,
            @Size(max = 64) String calendarId,
            @NotBlank @Size(max = 64) String patternId,
            @Size(max = 7) List<@NotNull @Min(1) @Max(7) Integer> weekdays) {}

    /** {@code POST /api/workforce/rosters/copy}: copies every assignment of one week into another (existing kept). */
    public record CopyWeek(
            @NotBlank @Pattern(regexp = DATE) String fromWeek,
            @NotBlank @Pattern(regexp = DATE) String toWeek) {}

    /**
     * {@code POST /api/workforce/roster-exceptions}: OFF (no shift that day) or SHIFT (works {@code patternId}, on
     * {@code machineId} or under {@code calendarId}, that day instead).
     */
    public record RosterException(
            @NotBlank @Size(max = 64) String employeeId,
            @NotBlank @Pattern(regexp = DATE) String day,
            @NotBlank @Pattern(regexp = "OFF|SHIFT") String kind,
            @Size(max = 64) String machineId,
            @Size(max = 64) String calendarId,
            @Size(max = 64) String patternId,
            @NotBlank @Size(max = 200) String reason) {}

    /**
     * {@code POST /api/workforce/attendance/clock-in}: the signed-in employee clocks in now; a supervisor may clock in
     * another employee ({@code employeeId}) at a past time {@code at}.
     */
    public record ClockIn(
            @Size(max = 64) String employeeId,
            @Pattern(regexp = LOCAL_TIME) String at,
            @Size(max = 400) String note) {}

    /** {@code POST /api/workforce/attendance/{id}/clock-out}: now, or a supervisor's {@code at}. */
    public record ClockOut(
            @Pattern(regexp = LOCAL_TIME) String at,
            @NotNull @Min(0) @Max(720) Integer breakMinutes) {}

    /** {@code POST /api/workforce/attendance} (supervisor): a complete entry with clock-in and clock-out. */
    public record Attendance(
            @NotBlank @Size(max = 64) String employeeId,
            @NotBlank @Pattern(regexp = LOCAL_TIME) String clockIn,
            @NotBlank @Pattern(regexp = LOCAL_TIME) String clockOut,
            @NotNull @Min(0) @Max(720) Integer breakMinutes,
            @Size(max = 400) String note) {}

    /**
     * {@code POST /api/workforce/attendance/{id}/correct} (supervisor): replaces a closed entry with corrected times, or
     * voids it ({@code voidEntry}). Append-only and audited; the reason is required.
     */
    public record Correction(
            @Pattern(regexp = LOCAL_TIME) String clockIn,
            @Pattern(regexp = LOCAL_TIME) String clockOut,
            @Min(0) @Max(720) Integer breakMinutes,
            @NotNull Boolean voidEntry,
            @NotBlank @Size(max = 400) String reason) {}

    /** {@code POST /api/workforce/timesheets/submit}: the employee's week (Monday) goes to a supervisor. */
    public record SubmitTimesheet(
            @NotBlank @Size(max = 64) String employeeId,
            @NotBlank @Pattern(regexp = DATE) String weekStart) {}

    /** {@code POST /api/workforce/timesheets/{id}/approve} and {@code /return}. */
    public record Decision(@Size(max = 400) String note) {}

    /** {@code POST /api/workforce/leave/types} (ADMIN, HR). */
    public record LeaveType(
            @NotBlank @Pattern(regexp = CODE) String code,
            @NotBlank @Size(max = 80) String name,

            @NotNull @DecimalMin("0") @DecimalMax("366") @Digits(integer = 3, fraction = 1)
            BigDecimal yearlyDays,

            @NotNull Boolean paid,
            Boolean active) {}

    /** {@code POST /api/workforce/leave/allowances} (ADMIN, HR): one employee's allowance of a type for a year. */
    public record Allowance(
            @NotBlank @Size(max = 64) String employeeId,
            @NotBlank @Size(max = 64) String leaveTypeId,
            @NotNull @Min(2000) @Max(2100) Integer year,

            @NotNull @DecimalMin("0") @DecimalMax("366") @Digits(integer = 3, fraction = 1)
            BigDecimal days,

            @Size(max = 200) String note) {}

    /**
     * {@code POST /api/workforce/leave/requests}: the signed-in employee's own leave, or a supervisor's request for an
     * employee. {@code startHalf}: starts at midday; {@code endHalf}: ends at midday.
     */
    public record LeaveRequest(
            @Size(max = 64) String employeeId,
            @NotBlank @Size(max = 64) String leaveTypeId,
            @NotBlank @Pattern(regexp = DATE) String startDate,
            @NotBlank @Pattern(regexp = DATE) String endDate,
            @NotNull Boolean startHalf,
            @NotNull Boolean endHalf,
            @Size(max = 400) String reason) {}

    /**
     * {@code POST /api/workforce/rates} (ADMIN, FINANCE): an hourly labour rate for one employee or a grade from
     * {@code effectiveFrom}.
     */
    public record Rate(
            @Size(max = 64) String employeeId,
            @Pattern(regexp = CODE) String grade,

            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 6)
            BigDecimal hourlyRate,

            @NotBlank @Pattern(regexp = DATE) String effectiveFrom,
            @Size(max = 200) String note) {}

    /** {@code POST /api/workforce/settings} (ADMIN, HR): overtime thresholds and the weekdays leave counts. */
    public record Settings(
            @NotNull @Min(60) @Max(1440) Integer dailyOvertimeMinutes,
            @NotNull @Min(60) @Max(10080) Integer weeklyOvertimeMinutes,
            @NotNull @Size(min = 1, max = 7) List<@NotNull @Min(1) @Max(7) Integer> leaveWeekdays) {}
}
