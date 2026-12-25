package lk.dexlanka.erp.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** V127 LankaQR payload: the EMVCo merchant-presented layout and its CRC-16/CCITT-FALSE. */
class LankaQrTest {
    private static final LankaQr.Merchant MERCHANT =
            new LankaQr.Merchant("26", "LK.LANKAQR.TEST", "MID0001234", "CakeRBakers Nugegoda", "Nugegoda", "5462");

    /** Top-level ID → value of a payload (ID, two-digit length, value). */
    static Map<String, String> parse(String payload) {
        var out = new LinkedHashMap<String, String>();
        int i = 0;
        while (i < payload.length()) {
            String id = payload.substring(i, i + 2);
            int length = Integer.parseInt(payload.substring(i + 2, i + 4));
            out.put(id, payload.substring(i + 4, i + 4 + length));
            i += 4 + length;
        }
        return out;
    }

    @Test
    void theCrcMatchesTheCheckValueAndTheEmvcoSpecificationExample() {
        assertThat(LankaQr.crc16("123456789")).isEqualTo("29B1");
        // EMVCo QR Code Specification for Payment Systems (merchant-presented mode), its worked example (CRC A13A).
        String example = "00020101021229300012D156000000000510A93FO3230Q31280012D15600000001030812345678520441115802CN"
                + "5914BEST TRANSPORT6007BEIJING64200002ZH0104最佳运输0202北京540523.7253031565502016233030412340603***"
                + "0708A60086670902ME91320016A0112233449988770708123456786304A13A";
        assertThat(LankaQr.valid(example)).isTrue();
        assertThat(LankaQr.crc16(example.substring(0, example.length() - 4))).isEqualTo("A13A");
        assertThat(LankaQr.valid(example.replace("23.72", "23.73"))).isFalse();
    }

    @Test
    void aDynamicCodeCarriesTheAmountReferenceAndTerminal() {
        String payload = LankaQr.payload(MERCHANT, new BigDecimal("1250.5"), "fc-261225-003", "FRONT");
        assertThat(LankaQr.valid(payload)).isTrue();
        var fields = parse(payload);
        assertThat(fields.keySet()).containsExactly("00", "01", "26", "52", "53", "54", "58", "59", "60", "62", "63");
        assertThat(fields)
                .containsEntry("00", "01")
                .containsEntry("01", "12")
                .containsEntry("52", "5462")
                .containsEntry("53", "144")
                .containsEntry("54", "1250.50")
                .containsEntry("58", "LK")
                .containsEntry("59", "CakeRBakers Nugegoda")
                .containsEntry("60", "Nugegoda");
        assertThat(parse(fields.get("26")))
                .containsEntry("00", "LK.LANKAQR.TEST")
                .containsEntry("01", "MID0001234");
        assertThat(parse(fields.get("62"))).containsEntry("05", "FC-261225-003").containsEntry("07", "FRONT");
        assertThat(fields.get("63")).isEqualTo(LankaQr.crc16(payload.substring(0, payload.length() - 4)));
    }

    @Test
    void aStaticCodeHasNoAmountAndLongValuesAreCut() {
        var merchant = new LankaQr.Merchant(
                "29", "LK.BANK", "M1", "A very long bakery name that goes on", "Sri Jayawardenepura Kotte", "5812");
        String payload = LankaQr.payload(merchant, null, null, null);
        var fields = parse(payload);
        assertThat(fields).containsEntry("01", "11").doesNotContainKey("54").doesNotContainKey("62");
        assertThat(fields.get("59")).hasSize(25);
        assertThat(fields.get("60")).hasSize(15);
        assertThat(fields).containsKey("29");
        assertThat(LankaQr.valid(payload)).isTrue();
    }

    @Test
    void badInputIsRefused() {
        assertThatThrownBy(() -> LankaQr.payload(MERCHANT, BigDecimal.ZERO, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LankaQr.payload(
                        new LankaQr.Merchant("26", "G", "M", "  ", "City", "5462"), BigDecimal.ONE, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LankaQr.payload(MERCHANT, new BigDecimal("99999999999999"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(LankaQr.valid("0002016304ABCD")).isFalse();
        assertThat(LankaQr.valid(null)).isFalse();
    }
}
