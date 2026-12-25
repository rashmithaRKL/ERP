package lk.dexlanka.erp.edge;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * V126: the shop server's calls to its cloud workspace ({@code /edge-api/v1}). Every call but {@link #pair} carries the
 * device credential. A call that gets no answer, or a gateway failure (502/503/504), throws {@link CloudException} with
 * {@code status} 0 ({@link CloudException#unreachable()}); a refusal carries the HTTP status and the problem's code.
 */
public interface CloudLink {
    JsonNode pair(JsonNode body);

    JsonNode heartbeat(String credential, JsonNode body);

    JsonNode pack(String credential, String registerId);

    JsonNode block(String credential, String registerId);

    JsonNode forward(String credential, JsonNode body);

    JsonNode finish(String credential, JsonNode body);

    /** A failed call: {@code status} 0 when the cloud could not be reached. Never carries the credential. */
    final class CloudException extends RuntimeException {
        private final int status;
        private final String code;

        public CloudException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }

        public boolean unreachable() {
            return status == 0;
        }

        /** The credential is unknown or revoked: stop calling until the shop server is paired again. */
        public boolean unauthorized() {
            return status == 401;
        }
    }
}
