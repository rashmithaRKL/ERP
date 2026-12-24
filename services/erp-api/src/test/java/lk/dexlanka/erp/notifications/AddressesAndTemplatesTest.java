package lk.dexlanka.erp.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** V124: Sri Lankan phone numbers, e-mail addresses, masking, and the templates in English, Sinhala and Tamil. */
class AddressesAndTemplatesTest {
    @Test
    void sriLankanNumbersBecomeE164WhateverTheCashierTyped() {
        for (String typed : new String[] {
            "0771234567",
            "077 123 4567",
            "077-123-4567",
            "(077) 123 4567",
            "771234567",
            "94771234567",
            "+94771234567",
            "+94 77 123 4567",
            "0094771234567",
            "+94 (77) 123.4567"
        }) assertThat(Addresses.phone(typed)).as(typed).isEqualTo("+94771234567");
        assertThat(Addresses.messageable("+94771234567")).isTrue();
        // A Colombo landline is a valid number but cannot receive SMS or WhatsApp.
        assertThat(Addresses.phone("011 234 5678")).isEqualTo("+94112345678");
        assertThat(Addresses.messageable("+94112345678")).isFalse();
        assertThat(Addresses.forChannel(Channel.SMS, "011 234 5678")).isNull();
        // Foreign numbers keep their country code.
        assertThat(Addresses.phone("+44 7700 900123")).isEqualTo("+447700900123");
        assertThat(Addresses.messageable("+447700900123")).isTrue();
        for (String bad : new String[] {"", "  ", "12345", "07712345678", "+9477123456", "abc", "+0771234567", null})
            assertThat(Addresses.phone(bad)).as(String.valueOf(bad)).isNull();
        assertThatThrownBy(() -> Addresses.mobile("011 234 5678"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("mobile number");
        assertThat(Addresses.local("+94771234567")).isEqualTo("0771234567");
    }

    @Test
    void addressesAreMaskedAndHashedPerWorkspace() {
        assertThat(Addresses.mask("+94771234567")).isEqualTo("+9477•••567");
        assertThat(Addresses.mask("nethmi@example.lk")).isEqualTo("n•••@example.lk");
        assertThat(Addresses.mask(null)).isEqualTo("—");
        assertThat(Addresses.email(" Nethmi.P@Example.LK ")).isEqualTo("Nethmi.P@example.lk");
        assertThat(Addresses.email("not an address")).isNull();
        assertThat(Addresses.email("a@b")).isNull();
        assertThat(Addresses.hash("t1", "+94771234567")).isEqualTo(Addresses.hash("t1", "+94771234567"));
        assertThat(Addresses.hash("t1", "+94771234567")).isNotEqualTo(Addresses.hash("t2", "+94771234567"));
        assertThat(Addresses.hash("t1", "A@Example.lk")).isEqualTo(Addresses.hash("t1", "a@example.lk"));
    }

    @Test
    void everyBuiltInTemplateRendersInAllThreeLanguages() {
        for (NotificationEvent event : NotificationEvent.values())
            for (String format : event.formats())
                for (String language : Templates.LANGUAGES) {
                    var t = Templates.builtIn(event, format, language);
                    String body = Templates.render(t.body(), NotificationEvent.SAMPLES);
                    assertThat(body)
                            .as(event + " " + format + " " + language)
                            .doesNotContain("{{")
                            .isNotBlank();
                    for (String used : Templates.variables(t.body()))
                        assertThat(event.variables()).as(event + " " + language).contains(used);
                    if (format.equals("EMAIL"))
                        assertThat(Templates.render(t.subject(), NotificationEvent.SAMPLES))
                                .doesNotContain("{{");
                }
        var values = new HashMap<>(NotificationEvent.SAMPLES);
        values.put("order", "CK-000777");
        assertThat(Templates.render(
                        Templates.builtIn(NotificationEvent.CAKE_ORDER_READY, "TEXT", "en")
                                .body(),
                        values))
                .contains("your cake CK-000777 is ready for pickup")
                .contains("Rs. 5,500.00");
        assertThat(Templates.render(
                        Templates.builtIn(NotificationEvent.CAKE_ORDER_READY, "TEXT", "si")
                                .body(),
                        values))
                .contains("කේක් CK-000777")
                .contains("රු. 5,500.00");
        assertThat(Templates.render(
                        Templates.builtIn(NotificationEvent.CAKE_ORDER_READY, "TEXT", "ta")
                                .body(),
                        values))
                .contains("கேக் CK-000777")
                .contains("ரூ. 5,500.00");
    }

    @Test
    void renderingIsSinglePassAndValidationNamesUnknownVariables() {
        assertThat(Templates.render(
                        "Hi {{customer}}, {{ order }}!", Map.of("customer", "{{order}} $1 \\", "order", "X")))
                .isEqualTo("Hi {{order}} $1 \\, X!");
        assertThat(Templates.render("{{missing}}.", Map.of())).isEqualTo(".");
        assertThat(Templates.parameters("{{order}} {{customer}} {{order}}", Map.of("order", "A", "customer", "B")))
                .containsExactly("A", "B");
        assertThatThrownBy(() -> Templates.validate(NotificationEvent.CAKE_ORDER_READY, "TEXT", null, "Hi {{name}}"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("{{name}}");
        assertThatThrownBy(() -> Templates.validate(NotificationEvent.CAKE_ORDER_READY, "EMAIL", "S", "Body"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> Templates.validate(NotificationEvent.PASSWORD_RESET, "EMAIL", "Reset", "No link"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("{{link}}");
        assertThatThrownBy(() -> Templates.validate(
                        NotificationEvent.OWNER_DAILY_SUMMARY, "EMAIL", "Line one\nLine two", "Body {{date}}"))
                .isInstanceOf(ResponseStatusException.class);
        Templates.validate(NotificationEvent.CAKE_ORDER_READY, "TEXT", null, "{{shop}}: {{order}} ready");
    }

    @Test
    void smsSegmentsCountGsmAndUnicodeText() {
        assertThat(Templates.segments("a".repeat(160)))
                .containsEntry("segments", 1)
                .containsEntry("unicode", false);
        assertThat(Templates.segments("a".repeat(161))).containsEntry("segments", 2);
        assertThat(Templates.segments("ඔබගේ කේක්"))
                .containsEntry("unicode", true)
                .containsEntry("segments", 1);
        assertThat(Templates.segments("க".repeat(71))).containsEntry("segments", 2);
    }
}
