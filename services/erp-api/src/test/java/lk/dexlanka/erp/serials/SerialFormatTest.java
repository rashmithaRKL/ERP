package lk.dexlanka.erp.serials;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** V112 serial rules without a database: IMEI Luhn check, normalisation, repeated serials and warranty end dates. */
class SerialFormatTest {
    @Test
    void imeiNeedsFifteenDigitsWithALuhnCheckDigit() {
        assertThat(SerialFormat.validImei("358472110000147")).isTrue();
        assertThat(SerialFormat.validImei("490154203237518")).isTrue(); // the textbook example
        assertThat(SerialFormat.validImei("358472110000148")).isFalse(); // wrong check digit
        assertThat(SerialFormat.validImei("35847211000014")).isFalse(); // 14 digits
        assertThat(SerialFormat.validImei("3584721100001470")).isFalse(); // 16 digits
        assertThat(SerialFormat.validImei("35847211000014A")).isFalse();
        assertThat(SerialFormat.validImei(null)).isFalse();
        assertThatThrownBy(() -> SerialFormat.check("358472110000148", SerialFormat.IMEI, "PH-1"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("358472110000148 is not a valid IMEI (15 digits, Luhn check) for SKU PH-1");
    }

    @Test
    void serialsAreTrimmedUpperCasedAndCheckedOnce() {
        assertThat(SerialFormat.check("  sn-12/a.b_c ", SerialFormat.ANY, "LT-1"))
                .isEqualTo("SN-12/A.B_C");
        assertThatThrownBy(() -> SerialFormat.check("SN 12", SerialFormat.ANY, "LT-1"))
                .hasMessageContaining("may use only letters, digits and . _ / -");
        assertThatThrownBy(() -> SerialFormat.check("X".repeat(61), SerialFormat.ANY, "LT-1"))
                .hasMessageContaining("1 to 60 characters");
        assertThat(SerialFormat.checkAll(List.of("a1", "B2"), SerialFormat.ANY, "LT-1"))
                .containsExactly("A1", "B2");
        assertThatThrownBy(() -> SerialFormat.checkAll(List.of("a1", " A1"), SerialFormat.ANY, "LT-1"))
                .hasMessageContaining("Serial A1 of SKU LT-1 is entered more than once");
    }

    @Test
    void theWarrantyEndsTheDayBeforeTheSameDateMonthsLater() {
        assertThat(SerialHooks.warrantyEnd(LocalDate.parse("2026-12-22"), 12)).isEqualTo("2027-12-21");
        assertThat(SerialHooks.warrantyEnd(LocalDate.parse("2027-01-31"), 1)).isEqualTo("2027-02-27");
        assertThat(SerialHooks.warrantyEnd(LocalDate.parse("2028-02-29"), 12)).isEqualTo("2029-02-27");
    }
}
