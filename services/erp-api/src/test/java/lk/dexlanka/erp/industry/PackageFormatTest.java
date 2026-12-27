package lk.dexlanka.erp.industry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * V83: the package file format check (no Spring context). The shipped packages load and validate; unknown fields,
 * broken references inside a package, prefix and naming mistakes are rejected with readable messages.
 */
class PackageFormatTest {
    private static String shipped(String path) throws IOException {
        try (var in = new ClassPathResource("industry-packages/" + path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static PackageFormat.PackageFormatException rejected(String json) {
        try {
            PackageFormat.parse("test.json", json, "test-package", "1.0.0");
        } catch (PackageFormat.PackageFormatException e) {
            return e;
        }
        throw new AssertionError("The package was accepted");
    }

    /** A small valid package; {@code extra} is spliced in before the closing brace. */
    private static String pkg(String extra) {
        return """
                {
                  "formatVersion": 1, "code": "test-package", "name": "Test", "version": "1.0.0",
                  "description": "A test package", "codePrefix": "PKG-TS-",
                  "categories": [ { "name": "Test parts" } ],
                  "items": [
                    { "code": "PKG-TS-RM", "name": "Resin", "type": "RAW_MATERIAL", "unit": "kg", "category": "Test parts", "standardCost": 10 },
                    { "code": "PKG-TS-FG", "name": "Bottle", "type": "FINISHED_GOOD", "unit": "pcs", "standardCost": 20 }
                  ],
                  "workCenterTypes": [ { "type": "MOULDING", "kind": "Moulding", "name": "Moulder", "code": "PKG-TS-WC", "hourlyRate": 100 } ],
                  "reasonCodes": [ { "code": "PKG-TS-SHORT", "name": "Short shot" } ]%s
                }""".formatted(extra);
    }

    @Test
    void shippedPackagesLoadAndValidate() throws IOException {
        var catalog = new PackageCatalog();
        assertThat(catalog.codes())
                .containsExactly(
                        "plastics-packaging",
                        "food-beverage",
                        "bakery-shop",
                        "grocery-shop",
                        "pharmacy",
                        "phone-electronics");
        assertThat(catalog.versions("plastics-packaging"))
                .extracting(v -> v.definition().version())
                .containsExactly("1.1.0", "1.0.0");
        assertThat(catalog.latest("food-beverage").orElseThrow().definition().disclaimer())
                .contains("not a certified HACCP plan");
        var plastics =
                PackageFormat.parse("p", shipped("plastics-packaging/1.0.0.json"), "plastics-packaging", "1.0.0");
        assertThat(plastics.items()).allMatch(i -> i.code().startsWith("PKG-PL-"));
        assertThat(plastics.boms()).hasSize(4);
        assertThat(catalog.get("plastics-packaging", "1.0.0").sha256()).hasSize(64);
        assertThat(PackageFormat.parse("ok", pkg(""), "test-package", "1.0.0").items())
                .hasSize(2);
    }

    @Test
    void unknownFieldsAreRejected() {
        assertThat(rejected(pkg(", \"colour\": \"red\"")).errors).containsExactly("unknown field 'colour' at colour");
        assertThat(rejected(pkg("").replace("\"hourlyRate\": 100", "\"hourlyRate\": 100, \"speed\": 3")).errors)
                .singleElement()
                .asString()
                .contains("unknown field 'speed'")
                .contains("workCenterTypes[0]");
        assertThat(rejected("{ \"formatVersion\": 1, ").errors).hasSize(1);
    }

    @Test
    void brokenReferencesInsideThePackageAreRejected() {
        var e = rejected(pkg("""
                ,
                "boms": [ { "product": "PKG-TS-FG", "revision": "R01", "outputQuantity": 1, "yieldFactor": 1,
                            "lines": [ { "item": "PKG-TS-NONE", "quantity": 1 } ] },
                          { "product": "PKG-TS-RM", "revision": "R01", "outputQuantity": 1.5, "yieldFactor": 1.2,
                            "lines": [ { "item": "PKG-TS-FG", "quantity": 1 } ] } ],
                "routings": [ { "product": "PKG-TS-FG", "revision": "R01",
                                "operations": [ { "seq": 10, "name": "Mould", "workCenterType": "PRINTING",
                                                  "setupMinutes": 1, "runMinutesPerUnit": 1, "crewSize": 1 } ] } ],
                "qualityPlans": [ { "code": "PKG-TS-QP", "name": "Final", "item": "PKG-TS-FG", "inspectionType": "FINAL",
                                    "characteristics": [ { "name": "Weight", "kind": "VARIABLE", "sampleSize": 3,
                                                           "critical": false, "defectCode": "PKG-TS-NOPE" } ] } ],
                "maintenancePlans": [ { "code": "PKG-TS-PM", "workCenterType": "OVEN", "title": "Weekly",
                                        "checklist": [], "intervalDays": 7, "firstDueInDays": 1 } ]"""));
        assertThat(e.errors)
                .contains(
                        "boms[0].lines[0].item: must be a package item",
                        "boms[1].product: must be a finished or semi-finished package item",
                        "boms[1].outputQuantity: must be a whole number",
                        "boms[1].yieldFactor: must be above 0 and at most 1",
                        "boms[1].lines[0].item: finished goods and spare parts cannot be BOM components",
                        "routings[0].operations[0].workCenterType: must be a package work-center type",
                        "qualityPlans[0].characteristics[0].defectCode: must be a reason code of the package",
                        "qualityPlans[0].characteristics[0]: a measured characteristic needs a lower or upper limit",
                        "maintenancePlans[0].workCenterType: must be a package work-center type");
    }

    @Test
    void codesPrefixesNamesAndValuesAreChecked() {
        var e = rejected(pkg("""
                        ,
                        "units": [ { "code": "kg", "name": "Kilo", "kind": "MASS", "decimals": 3 } ],
                        "accounts": [ { "code": "PKG-TS-ENERGY", "name": "Energy", "type": "EXPENSE", "parent": "PKG-TS-X" },
                                      { "code": "ENERGY", "name": "Energy", "type": "COST", "parent": "EXPENSES" } ],
                        "approvalPolicies": [ { "documentType": "MANUAL_JOURNAL", "approvalRequired": true, "approverRoles": ["FINANCE"] } ]""").replace("\"code\": \"PKG-TS-FG\"", "\"code\": \"PKG-TS-RM\""));
        assertThat(e.errors)
                .contains(
                        "units[0].code: kg is a standard unit; do not redefine it",
                        "items[1].code: PKG-TS-RM appears twice",
                        "accounts[0].parent: accounts go under existing classes of the chart, not under package accounts",
                        "accounts[1].code: ENERGY must start with the package prefix PKG-TS-",
                        "accounts[1].type: must be one of ASSET, EQUITY, EXPENSE, INCOME, LIABILITY",
                        "approvalPolicies[0].documentType: must be one of MANUFACTURING_ORDER, PURCHASE_ORDER, STOCK_ADJUSTMENT",
                        "approvalPolicies[0].approverRoles: must be up to six of OPERATOR, PLANNER, QUALITY, SALES, WAREHOUSE");
        // The file location must match the content.
        assertThatThrownBy(() -> PackageFormat.parse("x", pkg(""), "other-package", "2.0.0"))
                .hasMessageContaining("code: must match the folder name other-package")
                .hasMessageContaining("version: must match the file name 2.0.0.json");
        assertThat(PackageFormat.compareVersions("1.10.0", "1.9.3")).isPositive();
    }
}
