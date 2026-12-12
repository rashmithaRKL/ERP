package lk.dexlanka.erp.workforce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * V82 employee records: minimal personal data, visible in full only to ADMIN/HR and the employee; everyone else sees
 * name, department, skills and availability. Linking, validation, idempotent retries and tenant isolation.
 */
class EmployeePrivacyTest extends WorkforceTestBase {
    @Test
    void personalFieldsOnlyForHrAndTheEmployee() throws Exception {
        String ebm = skill("EBM");
        grant(operator, ebm, 3, LocalDate.now().plusYears(1));
        String kasun = employee("E-010", "Kasun Test", operator);
        String other = employee("E-011", "Nimal Test", null);
        employees.setSkill(planner, other, new WorkforceCommands.EmployeeSkill(ebm, 2), id());

        // HR and ADMIN see everything; the employee sees their own record.
        for (var who : List.of(hr, admin, operator))
            query(who, "/api/workforce/employees/" + kasun)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.phone").value("077 555 0101"))
                    .andExpect(jsonPath("$.hire_date").exists())
                    .andExpect(jsonPath("$.personal").value(true));
        query(operator, "/api/workforce/employees/" + kasun)
                .andExpect(jsonPath("$.self").value(true));
        // Skills come from the user's V10 skills too.
        query(hr, "/api/workforce/employees/" + kasun)
                .andExpect(jsonPath("$.skills[0].code").value("EBM"))
                .andExpect(jsonPath("$.skills[0].level").value(3));

        // A planner, a colleague and a viewer see the public fields only.
        for (var who : List.of(planner, operator2, viewer, finance)) {
            query(who, "/api/workforce/employees/" + kasun)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.name").value("Kasun Test"))
                    .andExpect(jsonPath("$.department").value("Production"))
                    .andExpect(jsonPath("$.skills").isArray())
                    .andExpect(jsonPath("$.today").exists())
                    .andExpect(jsonPath("$.phone").doesNotExist())
                    .andExpect(jsonPath("$.hire_date").doesNotExist())
                    .andExpect(jsonPath("$.number").doesNotExist())
                    .andExpect(jsonPath("$.user_id").doesNotExist())
                    .andExpect(jsonPath("$.personal").value(false));
        }
        query(operator, "/api/workforce/employees/" + other)
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.skills[0].level").value(2));
        // Lists apply the same rule per row.
        query(viewer, "/api/workforce/employees?limit=10")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].phone").doesNotExist())
                .andExpect(jsonPath("$.items[1].phone").doesNotExist());
        query(hr, "/api/workforce/employees?limit=1")
                .andExpect(jsonPath("$.items[0].phone").value("077 555 0101"))
                .andExpect(jsonPath("$.next").isNotEmpty());

        // No column for national ID numbers, bank details, salary or date of birth exists.
        assertThat(
                        rows(
                                "SELECT column_name FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='employees'"))
                .extracting(r -> (String) r.get("column_name"))
                .noneMatch(c -> c.contains("nic")
                        || c.contains("national")
                        || c.contains("bank")
                        || c.contains("salary")
                        || c.contains("birth"));
    }

    @Test
    void onlyHrKeepsRecordsAndLinksAreOneToOne() throws Exception {
        command(planner, "/api/workforce/employees", employeeCommand("E-020", "Planner Made", null))
                .andExpect(status().isForbidden());
        command(operator, "/api/workforce/employees", employeeCommand("E-020", "Operator Made", null))
                .andExpect(status().isForbidden());
        employee("E-020", "First", operator);
        command(hr, "/api/workforce/employees", employeeCommand("E-020", "Duplicate number", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Employee number E-020 is already used"));
        command(hr, "/api/workforce/employees", employeeCommand("E-021", "Same user", operator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("That user account is already linked to another employee"));
        var left = new WorkforceCommands.Employee(
                "E-022", "Left", "Production", "", "FULL_TIME", null, "2020-01-01", null, "LEFT", null, null);
        command(hr, "/api/workforce/employees", left)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Record the end date of an employee who left"));
        // Linkable users exclude the linked operator.
        query(hr, "/api/workforce/linkable-users")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + operator.id() + "')]").isEmpty());
        query(planner, "/api/workforce/linkable-users").andExpect(status().isForbidden());
    }

    @Test
    void retriesAreIdempotentAndOtherWorkspacesCannotSeeOrChange() throws Exception {
        String key = id();
        var body = employeeCommand("E-030", "Retry", null);
        String first = str(json(command(hr, "/api/workforce/employees", body, key)), "id");
        String second = str(json(command(hr, "/api/workforce/employees", body, key)), "id");
        assertThat(second).isEqualTo(first);
        assertThat(count("SELECT COUNT(*) FROM employees WHERE tenant_id=?", t)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='EMPLOYEE_CREATED'", t))
                .isEqualTo(1);

        var other = createTenant("Other workspace");
        var otherHr = createUser(other.id(), "HR");
        query(otherHr, "/api/workforce/employees/" + first).andExpect(status().isNotFound());
        command(otherHr, "/api/workforce/employees/" + first, body).andExpect(status().isNotFound());
        query(otherHr, "/api/workforce/employees")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
        command(otherHr, "/api/workforce/employees", employeeCommand("E-031", "Link elsewhere", operator))
                .andExpect(status().isNotFound());
    }
}
