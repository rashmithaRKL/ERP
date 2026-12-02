package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Canonical JSON and strict parsing of untrusted licence files (plain unit test, no Spring context). */
class CanonicalTest {
    @Test
    void sortsKeysRemovesWhitespaceAndEscapesMinimally() {
        var node = Canonical.parse("""
                {
                  "b": [3, 1, {"z": true, "a": null}],
                  "a": "line\\nbreak \\"quoted\\" \\\\ tab\\t é \\u0001 \\u00e9",
                  "c": -42
                }
                """);
        assertThat(Canonical.string(node))
                .isEqualTo(
                        "{\"a\":\"line\\nbreak \\\"quoted\\\" \\\\ tab\\t é \\u0001 é\",\"b\":[3,1,{\"a\":null,\"z\":true}],\"c\":-42}");
    }

    @Test
    void differentFormattingOfTheSameDocumentHasTheSameCanonicalBytes() {
        var compact = Canonical.parse("{\"x\":1,\"y\":{\"b\":\"\\u0041\",\"a\":[]}}");
        var pretty = Canonical.parse("\uFEFF{\n  \"y\" : { \"a\" : [ ], \"b\" : \"A\" },\r\n  \"x\" : 1\n}\n");
        assertThat(Canonical.bytes(pretty)).isEqualTo(Canonical.bytes(compact));
    }

    @Test
    void keysSortByUtf16CodeUnits() {
        var node = Canonical.parse("{\"é\":1,\"z\":2,\"A\":3,\"a\":4,\"\uD83D\uDE00\":5}");
        assertThat(Canonical.string(node)).isEqualTo("{\"A\":3,\"a\":4,\"z\":2,\"é\":1,\"\uD83D\uDE00\":5}");
    }

    @Test
    void rejectsAmbiguousOrNonStandardJson() {
        for (String bad : new String[] {
            "{\"a\":1,\"a\":2}", // duplicate key
            "{\"a\":1} {\"b\":2}", // trailing content
            "{\"a\":1,}", // trailing comma
            "{/* c */\"a\":1}", // comment
            "{'a':1}", // single quotes
            "{\"a\":NaN}",
            "{\"a\":1.5}", // fractions are not allowed in signed payloads
            "{\"a\":1e3}",
            "[1,2]", // not an object
            "",
            "not json"
        }) {
            assertThatThrownBy(() -> Canonical.bytes(Canonical.parse(bad)))
                    .as(bad)
                    .isInstanceOf(LicenceException.class)
                    .extracting(e -> ((LicenceException) e).code())
                    .isEqualTo(LicenceException.MALFORMED);
        }
    }

    @Test
    void rejectsDeepNestingAndOversizedFiles() {
        String deep = "{\"a\":".repeat(20) + "1" + "}".repeat(20);
        assertThatThrownBy(() -> Canonical.parse(deep))
                .isInstanceOf(LicenceException.class)
                .extracting(e -> ((LicenceException) e).code())
                .isEqualTo(LicenceException.MALFORMED);
        String huge = "{\"a\":\"" + "x".repeat(Canonical.MAX_CHARS) + "\"}";
        assertThatThrownBy(() -> Canonical.parse(huge))
                .isInstanceOf(LicenceException.class)
                .extracting(e -> ((LicenceException) e).code())
                .isEqualTo(LicenceException.TOO_LARGE);
    }

    @Test
    void rejectsNumbersOutsideTheExactIntegerRange() {
        assertThatThrownBy(() -> Canonical.bytes(Canonical.parse("{\"a\":9007199254740993}")))
                .isInstanceOf(LicenceException.class);
        assertThat(Canonical.string(Canonical.parse("{\"a\":9007199254740991}")))
                .isEqualTo("{\"a\":9007199254740991}");
    }
}
