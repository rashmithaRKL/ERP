package lk.dexlanka.erp.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import org.junit.jupiter.api.Test;

/** V127 payment link tokens: 256-bit HMAC, base64url, derived again on demand, retired by a new version. */
class PaymentLinksTest {
    private static final String MFA = "wvsQ/FZxy1sI83sLd8ZoPkhndb/a3U6Wr15qBCdKCrk=";

    @Test
    void tokensAreUnguessableStableAndRetiredByANewVersion() {
        var links = new PaymentLinks("", MFA, "https://erp.example.lk/");
        String token = links.token("intent-1", 1);
        assertThat(token).matches("^[A-Za-z0-9_-]{43}$");
        assertThat(Base64.getUrlDecoder().decode(token)).hasSize(32);
        assertThat(links.token("intent-1", 1)).isEqualTo(token);
        assertThat(links.token("intent-1", 2)).isNotEqualTo(token);
        assertThat(links.token("intent-2", 1)).isNotEqualTo(token);
        assertThat(PaymentLinks.hash(token)).matches("^[0-9a-f]{64}$").doesNotContain(token);
        assertThat(links.url(token)).isEqualTo("https://erp.example.lk/pay#" + token);
        assertThat(links.notifyUrl()).isEqualTo("https://erp.example.lk/api/public/payments/payhere/notify");
    }

    @Test
    void anOwnKeyOrAnotherServerGivesOtherTokens() {
        var derived = new PaymentLinks("", MFA, "");
        var own = new PaymentLinks(Base64.getEncoder().encodeToString(new byte[32]), MFA, "");
        assertThat(own.token("intent-1", 1)).isNotEqualTo(derived.token("intent-1", 1));
        assertThatThrownBy(() -> new PaymentLinks("", "", "").token("intent-1", 1))
                .isInstanceOf(IllegalStateException.class);
    }
}
