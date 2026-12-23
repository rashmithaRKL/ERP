package lk.dexlanka.erp.deploy;

import static lk.dexlanka.erp.TestDatabase.MIGRATION_ROLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.function.Function;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-1b review finding 1: outside the demo and the tests the API refuses to start on a superuser, BYPASSRLS, owner or
 * owner-member connection ({@link RuntimeRoleCheck}), and the shipped defaults are the runtime role with Flyway off.
 */
class RuntimeRoleCheckTest extends IntegrationTestBase {
    @Autowired
    ApplicationContext context;

    @Test
    void theRuntimeRolePasses() {
        assertThat(RuntimeRoleCheck.problems(s.db())).isEmpty();
        RuntimeRoleCheck.refuseUnsafe(s.db());
    }

    @Test
    void theMigrationRoleIsRefusedAsTheOwner() {
        assertThat(RuntimeRoleCheck.problems(owner()))
                .anySatisfy(p -> assertThat(p).contains("owns relations in schema public"))
                .anySatisfy(p -> assertThat(p).contains("the owner of the schema"))
                .anySatisfy(p -> assertThat(p).contains("the owner of the database"))
                .noneSatisfy(p -> assertThat(p).contains("superuser"));
        assertThatThrownBy(() -> RuntimeRoleCheck.refuseUnsafe(owner()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Refusing to start: the database connection is not a least-privilege")
                .hasMessageContaining("role " + MIGRATION_ROLE + " owns relations")
                .hasMessageContaining("DATABASE_USER=dexlanka_app");
    }

    @Test
    void theSuperuserIsRefused() {
        assertThat(RuntimeRoleCheck.problems(superuser())).contains("role postgres is a superuser");
        assertThatThrownBy(() -> RuntimeRoleCheck.refuseUnsafe(superuser()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is a superuser");
    }

    @Test
    void aBypassRlsRoleAndAMemberOfTheOwnerAreRefused() {
        var superuser = superuser();
        try {
            superuser.execute("CREATE ROLE mb1b_check_bypass NOLOGIN BYPASSRLS");
            superuser.execute("CREATE ROLE mb1b_check_member NOLOGIN IN ROLE " + MIGRATION_ROLE);
            assertThat(asRole("mb1b_check_bypass", RuntimeRoleCheck::problems))
                    .containsExactly("role mb1b_check_bypass has BYPASSRLS");
            assertThat(asRole("mb1b_check_member", RuntimeRoleCheck::problems))
                    .contains("role mb1b_check_member owns relations in schema public (as or through " + MIGRATION_ROLE
                            + ")")
                    .anySatisfy(
                            p -> assertThat(p).contains("belongs to " + MIGRATION_ROLE + ", the owner of the schema"));
        } finally {
            superuser.execute("DROP ROLE IF EXISTS mb1b_check_bypass");
            superuser.execute("DROP ROLE IF EXISTS mb1b_check_member");
        }
    }

    @Test
    void theCheckRunsOutsideTheDemoAndTheTestsOnly() {
        assertThat(RuntimeRoleCheck.class.getAnnotation(Profile.class).value()).containsExactly("!demo & !test");
        assertThat(context.getBeansOfType(RuntimeRoleCheck.class)).isEmpty();
    }

    @Test
    void theDefaultsAreTheRuntimeRoleWithFlywayOffAndTheDemoMigratesItself() throws Exception {
        var loader = new YamlPropertySourceLoader();
        var application = loader.load("application", new ClassPathResource("application.yml"))
                .getFirst();
        assertThat(application.getProperty("spring.datasource.username")).hasToString("${DATABASE_USER:dexlanka_app}");
        assertThat(application.getProperty("spring.flyway.enabled")).hasToString("false");
        var demo = loader.load("demo", new ClassPathResource("application-demo.yml"))
                .getFirst();
        assertThat(demo.getProperty("spring.flyway.enabled")).hasToString("true");
    }

    /** {@code check} on the superuser's connection switched to {@code role} for one rolled-back transaction. */
    private List<String> asRole(String role, Function<JdbcTemplate, List<String>> check) {
        var dataSource = testDatabase().superuser();
        var db = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource)).execute(tx -> {
            tx.setRollbackOnly();
            db.execute("SET LOCAL ROLE " + role);
            return check.apply(db);
        });
    }
}
