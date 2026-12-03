package lk.dexlanka.erp.licensing;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;

/**
 * Strict parsing and the canonical form of signed licence JSON.
 *
 * <p><b>Parsing</b> (untrusted input): at most {@link #MAX_CHARS} characters, standard JSON only (no comments, single
 * quotes, NaN or trailing commas), duplicate keys rejected, nothing after the document, nesting at most {@link
 * #MAX_DEPTH} levels, strings at most 4,096 characters.
 *
 * <p><b>Canonical form</b> (what is signed): the RFC 8785 (JCS) serialization restricted to the values licences use —
 * objects with members sorted by key (UTF-16 code units), arrays in order, no insignificant whitespace, strings with only
 * {@code "}, {@code \}, and control characters escaped ({@code \b \t \n \f \r} or {@code \}{@code u00xx}), {@code
 * true}/{@code false}/{@code null}, and whole numbers in plain decimal. Fractional numbers and unpaired surrogates are
 * rejected, so the canonical bytes are unambiguous. Whitespace, member order or escaping differences in a file therefore
 * never change its signature.
 */
final class Canonical {
    static final int MAX_CHARS = 65_536;
    static final int MAX_DEPTH = 8;

    private static final ObjectMapper STRICT = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder()
                            .maxNestingDepth(MAX_DEPTH + 2)
                            .maxStringLength(4_096)
                            .maxNumberLength(40)
                            .build())
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
            .disable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .disable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
            .disable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private Canonical() {}

    /** Parses untrusted JSON strictly; {@link LicenceException#MALFORMED} or {@link LicenceException#TOO_LARGE}. */
    static JsonNode parse(String text) {
        if (text == null || text.isBlank()) throw LicenceException.malformed("the file is empty");
        if (text.length() > MAX_CHARS)
            throw new LicenceException(
                    LicenceException.TOO_LARGE,
                    "The licence file is larger than 64 KB. Choose the .json licence file you received from DexLanka.");
        String json = text.startsWith("﻿") ? text.substring(1) : text;
        JsonNode node;
        try {
            node = STRICT.readTree(json);
        } catch (Exception e) {
            throw LicenceException.malformed("it is not well-formed JSON");
        }
        if (node == null || !node.isObject()) throw LicenceException.malformed("it is not a JSON object");
        return node;
    }

    /** The canonical UTF-8 bytes of {@code node}. */
    static byte[] bytes(JsonNode node) {
        var out = new StringBuilder(512);
        write(node, out, 0);
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    static String string(JsonNode node) {
        return new String(bytes(node), StandardCharsets.UTF_8);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void write(JsonNode node, StringBuilder out, int depth) {
        if (depth > MAX_DEPTH) throw LicenceException.malformed("it is nested too deeply");
        switch (node.getNodeType()) {
            case OBJECT -> {
                var names = new ArrayList<String>();
                node.fieldNames().forEachRemaining(names::add);
                names.sort(String::compareTo);
                out.append('{');
                for (int i = 0; i < names.size(); i++) {
                    if (i > 0) out.append(',');
                    string(names.get(i), out);
                    out.append(':');
                    write(node.get(names.get(i)), out, depth + 1);
                }
                out.append('}');
            }
            case ARRAY -> {
                out.append('[');
                for (int i = 0; i < node.size(); i++) {
                    if (i > 0) out.append(',');
                    write(node.get(i), out, depth + 1);
                }
                out.append(']');
            }
            case STRING -> string(node.textValue(), out);
            case BOOLEAN -> out.append(node.booleanValue() ? "true" : "false");
            case NULL -> out.append("null");
            case NUMBER -> {
                if (!node.isIntegralNumber()) throw LicenceException.malformed("numbers must be whole numbers");
                BigInteger value = node.bigIntegerValue();
                if (value.bitLength() > 53) throw LicenceException.malformed("a number is out of range");
                out.append(value);
            }
            default -> throw LicenceException.malformed("it contains an unsupported value");
        }
    }

    private static void string(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1)))
                    throw LicenceException.malformed("a text value contains an invalid character");
                out.append(c).append(value.charAt(++i));
                continue;
            }
            if (Character.isLowSurrogate(c))
                throw LicenceException.malformed("a text value contains an invalid character");
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        out.append('"');
    }
}
