package lk.dexlanka.erp.licensing;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The payload of a format 1 licence file ({@code payload.type = "DEXLANKA_LICENCE"}), parsed strictly: unknown fields,
 * wrong types and out-of-range values are rejected with {@link LicenceException#MALFORMED}.
 *
 * <pre>{@code
 * {
 *   "formatVersion": 1,
 *   "type": "DEXLANKA_LICENCE",
 *   "licenceId": "LIC-2026-0001",
 *   "licensee": "Lanka Precision Packaging (Pvt) Ltd",
 *   "tenantId": "company",                                 // optional: the company (tenant) id
 *   "site": { "id": "company-plant", "name": "Homagama factory" },  // the site: today a factory id
 *   "installationId": "3f0c…",                             // optional: bind to one installation
 *   "edition": "STANDARD",                                 // optional, reserved
 *   "features": [],                                        // optional, reserved
 *   "maxActiveUsers": 10,
 *   "issuedAt": "2026-11-01T00:00:00Z",
 *   "validFrom": "2026-11-01T00:00:00Z",
 *   "expiresAt": "2027-11-01T00:00:00Z",
 *   "graceDays": 14,                                       // optional, default 14, 0–90
 *   "onlineCheckUrl": "https://licensing.example/v1/check" // optional: enables online validation
 * }
 * }</pre>
 */
record Licence(
        String licenceId,
        String licensee,
        String tenantId,
        String siteId,
        String siteName,
        String installationId,
        String edition,
        List<String> features,
        int maxActiveUsers,
        Instant issuedAt,
        Instant validFrom,
        Instant expiresAt,
        int graceDays,
        String onlineCheckUrl) {
    static final String TYPE = "DEXLANKA_LICENCE";
    static final int DEFAULT_GRACE_DAYS = 14;

    private static final Set<String> FIELDS = Set.of(
            "formatVersion",
            "type",
            "licenceId",
            "licensee",
            "tenantId",
            "site",
            "installationId",
            "edition",
            "features",
            "maxActiveUsers",
            "issuedAt",
            "validFrom",
            "expiresAt",
            "graceDays",
            "onlineCheckUrl");
    private static final Pattern LICENCE_ID = Pattern.compile("[A-Za-z0-9._-]{3,64}");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9._:-]{1,120}");
    private static final Pattern EDITION = Pattern.compile("[A-Z0-9_]{1,40}");
    private static final Pattern FEATURE = Pattern.compile("[a-z0-9._-]{1,60}");

    /** End of the grace period: the moment the workspace becomes read-only. */
    Instant graceEndsAt() {
        return expiresAt.plus(Duration.ofDays(graceDays));
    }

    static Licence parse(JsonNode p) {
        SignedDocument.onlyFields(p, FIELDS, "the licence");
        JsonNode site = p.get("site");
        if (site == null || !site.isObject()) throw LicenceException.malformed("the site is missing");
        SignedDocument.onlyFields(site, Set.of("id", "name"), "the site");
        var features = new ArrayList<String>();
        JsonNode list = p.get("features");
        if (list != null && !list.isNull()) {
            if (!list.isArray() || list.size() > 50) throw LicenceException.malformed("features must be a list");
            for (JsonNode f : list) {
                if (!f.isTextual() || !FEATURE.matcher(f.textValue()).matches())
                    throw LicenceException.malformed("a feature name is invalid");
                features.add(f.textValue());
            }
            if (new LinkedHashSet<>(features).size() != features.size())
                throw LicenceException.malformed("a feature is listed twice");
        }
        var licence = new Licence(
                text(p, "licenceId", LICENCE_ID, true),
                name(p, "licensee", true),
                text(p, "tenantId", IDENTIFIER, false),
                text(site, "id", IDENTIFIER, true),
                name(site, "name", false),
                text(p, "installationId", IDENTIFIER, false),
                orDefault(text(p, "edition", EDITION, false), "STANDARD"),
                List.copyOf(features),
                integer(p, "maxActiveUsers", 1, 100_000, null),
                instant(p, "issuedAt"),
                instant(p, "validFrom"),
                instant(p, "expiresAt"),
                integer(p, "graceDays", 0, 90, DEFAULT_GRACE_DAYS),
                url(p));
        if (!licence.expiresAt().isAfter(licence.validFrom()))
            throw LicenceException.malformed("the expiry date is not after the start date");
        if (licence.issuedAt().isAfter(licence.expiresAt()))
            throw LicenceException.malformed("the issue date is after the expiry date");
        return licence;
    }

    private static String text(JsonNode node, String field, Pattern format, boolean required) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            if (required) throw LicenceException.malformed(field + " is missing");
            return null;
        }
        if (!value.isTextual() || !format.matcher(value.textValue()).matches())
            throw LicenceException.malformed(field + " is invalid");
        return value.textValue();
    }

    /** A display name: 1–200 characters without control characters. */
    private static String name(JsonNode node, String field, boolean required) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            if (required) throw LicenceException.malformed(field + " is missing");
            return null;
        }
        String s = value.isTextual() ? value.textValue().strip() : "";
        if (s.isEmpty() || s.length() > 200 || s.chars().anyMatch(Character::isISOControl))
            throw LicenceException.malformed(field + " is invalid");
        return s;
    }

    private static int integer(JsonNode node, String field, int min, int max, Integer fallback) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            if (fallback == null) throw LicenceException.malformed(field + " is missing");
            return fallback;
        }
        if (!value.isIntegralNumber() || value.bigIntegerValue().bitLength() > 31)
            throw LicenceException.malformed(field + " must be a whole number");
        int v = value.bigIntegerValue().intValue();
        if (v < min || v > max) throw LicenceException.malformed(field + " must be between " + min + " and " + max);
        return v;
    }

    private static Instant instant(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) throw LicenceException.malformed(field + " is missing");
        try {
            return OffsetDateTime.parse(value.textValue()).toInstant();
        } catch (DateTimeParseException e) {
            throw LicenceException.malformed(field + " is not an ISO-8601 date and time");
        }
    }

    private static String url(JsonNode node) {
        JsonNode value = node.get("onlineCheckUrl");
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() || value.textValue().length() > 500 || !allowedUrl(value.textValue()))
            throw LicenceException.malformed("onlineCheckUrl must be an https address");
        return value.textValue();
    }

    /** {@code https://…}, or {@code http://} to a loopback address (development and tests only). */
    static boolean allowedUrl(String value) {
        try {
            var uri = new URI(value);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null) return false;
            if ("https".equals(uri.getScheme())) return true;
            return "http".equals(uri.getScheme())
                    && Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost());
        } catch (Exception e) {
            return false;
        }
    }

    private static String orDefault(String value, String fallback) {
        return value == null ? fallback : value;
    }

    /** {@code value} without control characters, at most {@code max} characters (untrusted text in messages). */
    static String clip(String value, int max) {
        if (value == null) return "";
        String clean = value.replaceAll("\\p{Cntrl}", "").strip();
        return clean.length() <= max ? clean : clean.substring(0, max) + "…";
    }
}
