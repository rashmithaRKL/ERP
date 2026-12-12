package lk.dexlanka.erp.banking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Applies a {@link BankingCommands.Mapping} to the raw rows of a bank statement file (V80). Pure: no database. Each
 * non-blank row after the header rows becomes a {@link Row} with its parsed date, texts, signed amount (positive = money
 * into the bank account) and optional running balance, or an error message. The web client mirrors these rules for its
 * preview ({@code features/banking/csv.ts}); the server's result is the one that counts.
 */
final class StatementParser {
    private StatementParser() {}

    /** One statement row: {@code row} is the 1-based row number in the file; {@code error} is null when it parsed. */
    record Row(
            int row,
            LocalDate date,
            String description,
            String reference,
            BigDecimal amount,
            BigDecimal balance,
            String error) {
        boolean ok() {
            return error == null;
        }
    }

    private static final Pattern MONEY = Pattern.compile("\\d+(\\.\\d+)?");
    private static final Pattern CURRENCY =
            Pattern.compile("(?i)^(LKR|RS\\.?|USD|EUR|GBP|\\$|€|£)\\s*|\\s*(LKR|RS\\.?)$");

    static List<Row> parse(BankingCommands.Mapping m, List<List<String>> rows) {
        var formatter = formatter(m.dateFormat());
        char decimal = m.decimalSeparator().charAt(0);
        boolean signed = "SIGNED".equals(m.amountMode());
        var out = new ArrayList<Row>();
        for (int i = m.skipRows(); i < rows.size(); i++) {
            var cells = rows.get(i);
            if (cells == null || cells.stream().allMatch(c -> c == null || c.isBlank())) continue;
            int rowNo = i + 1;
            String description = cell(cells, m.descriptionColumn());
            String reference = cell(cells, m.referenceColumn());
            if (description.length() > 500) description = description.substring(0, 500);
            if (reference.length() > 200) reference = reference.substring(0, 200);
            LocalDate date;
            String rawDate = cell(cells, m.dateColumn());
            try {
                date = rawDate.isEmpty() ? null : LocalDate.parse(rawDate, formatter);
            } catch (DateTimeParseException e) {
                date = null;
            }
            if (date == null) {
                out.add(error(
                        rowNo,
                        description,
                        reference,
                        rawDate.isEmpty()
                                ? "Row " + rowNo + ": the date is missing"
                                : "Row " + rowNo + ": \"" + rawDate + "\" is not a date in the format "
                                        + m.dateFormat()));
                continue;
            }
            BigDecimal amount;
            BigDecimal balance = null;
            try {
                if (signed) {
                    require(m.amountColumn() != null, "Choose the amount column");
                    amount = amount(cell(cells, m.amountColumn()), decimal);
                    if (amount == null) amount = BigDecimal.ZERO;
                } else {
                    require(
                            m.debitColumn() != null && m.creditColumn() != null,
                            "Choose the debit (money out) and credit (money in) columns");
                    BigDecimal debit = amount(cell(cells, m.debitColumn()), decimal);
                    BigDecimal credit = amount(cell(cells, m.creditColumn()), decimal);
                    boolean hasDebit = debit != null && debit.signum() != 0;
                    boolean hasCredit = credit != null && credit.signum() != 0;
                    require(!(hasDebit && hasCredit), "the row has both a debit and a credit amount");
                    amount = hasDebit ? debit.abs().negate() : hasCredit ? credit.abs() : BigDecimal.ZERO;
                }
                if (m.balanceColumn() != null) balance = amount(cell(cells, m.balanceColumn()), decimal);
            } catch (IllegalArgumentException e) {
                out.add(new Row(
                        rowNo, date, description, reference, null, null, "Row " + rowNo + ": " + e.getMessage()));
                continue;
            }
            out.add(new Row(rowNo, date, description, reference, amount, balance, null));
        }
        return out;
    }

    private static Row error(int row, String description, String reference, String message) {
        return new Row(row, null, description, reference, null, null, message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    private static String cell(List<String> cells, Integer column) {
        if (column == null || column >= cells.size() || cells.get(column) == null) return "";
        return cells.get(column).replace(' ', ' ').strip();
    }

    /** A strict formatter for one of {@link BankingCommands#DATE_FORMATS} (case-insensitive English month names). */
    static DateTimeFormatter formatter(String pattern) {
        return new DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern(pattern.replace('y', 'u'))
                .toFormatter(Locale.ENGLISH)
                .withResolverStyle(ResolverStyle.STRICT);
    }

    /**
     * A money amount, or null when the cell is empty. Understands a leading or trailing minus, {@code (1,234.50)},
     * {@code DR}/{@code CR} suffixes (DR = money out), a currency code or symbol, spaces and apostrophes, and the
     * thousands separator that is not the decimal separator. At most two decimals and twelve integer digits.
     */
    static BigDecimal amount(String raw, char decimal) {
        String s = raw == null ? "" : raw.replace(' ', ' ').strip();
        if (s.isEmpty()) return null;
        String original = s;
        boolean negative = false;
        String upper = s.toUpperCase(Locale.ROOT);
        if (upper.endsWith("DR")) {
            negative = true;
            s = s.substring(0, s.length() - 2).strip();
        } else if (upper.endsWith("CR")) {
            s = s.substring(0, s.length() - 2).strip();
        }
        if (s.startsWith("(") && s.endsWith(")")) {
            negative = !negative;
            s = s.substring(1, s.length() - 1).strip();
        }
        if (s.startsWith("-")) {
            negative = !negative;
            s = s.substring(1).strip();
        } else if (s.startsWith("+")) {
            s = s.substring(1).strip();
        } else if (s.endsWith("-")) {
            negative = !negative;
            s = s.substring(0, s.length() - 1).strip();
        }
        s = CURRENCY.matcher(s).replaceAll("").strip();
        if (s.startsWith("-")) {
            negative = !negative;
            s = s.substring(1).strip();
        }
        char thousands = decimal == ',' ? '.' : ',';
        s = s.replace(" ", "").replace("'", "").replace(String.valueOf(thousands), "");
        if (decimal == ',') s = s.replace(',', '.');
        if (s.isEmpty()) return null;
        if (!MONEY.matcher(s).matches()) throw new IllegalArgumentException("\"" + original + "\" is not an amount");
        int dot = s.indexOf('.');
        if (dot >= 0 && s.length() - dot - 1 > 2)
            throw new IllegalArgumentException(
                    "\"" + original + "\" has more than two decimals; check the decimal separator (" + decimal + ")");
        if ((dot >= 0 ? dot : s.length()) > 12) throw new IllegalArgumentException("\"" + original + "\" is too large");
        var value = new BigDecimal(s).setScale(2, RoundingMode.UNNECESSARY);
        return negative ? value.negate() : value;
    }

    /** Upper-case, single-spaced text for duplicate detection and reference search. */
    static String normalize(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }

    /**
     * The duplicate key of a statement line: same date, amount (to the cent), reference and description (normalized)
     * means the same bank transaction.
     */
    static String fingerprint(LocalDate date, BigDecimal amount, String reference, String description) {
        String key = date + "|" + amount.setScale(2, RoundingMode.HALF_UP).toPlainString() + "|" + normalize(reference)
                + "|" + normalize(description);
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
