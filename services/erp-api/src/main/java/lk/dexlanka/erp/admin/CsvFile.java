package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.platform.Store.require;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A small RFC 4180 reader for import files: comma (or, when the header has no comma, semicolon; V105: tab when the
 * header contains a tab, as in cells pasted from a spreadsheet) separated, optional UTF-8 byte-order mark,
 * double-quoted cells with {@code ""} escapes and line breaks, CRLF or LF. The first row is the header; header names are
 * matched case-insensitively with spaces and hyphens read as underscores ({@code Unit cost} = {@code unit_cost}). Blank
 * rows are skipped. V105: {@link XlsxReader} produces the same {@link Record}s from a workbook sheet, and an optional
 * column mapping renames or ignores source columns before the import type sees them.
 *
 * @param rows data rows; {@link Row#line} is the spreadsheet row number (the header is row 1)
 */
record CsvFile(List<String> headers, List<Row> rows) {
    /**
     * @param numeric columns whose workbook cell was a number (V105): a code column (SKU, barcode) read from a number
     *     cell may have lost leading zeros, which the import reports as a warning
     */
    record Row(int line, Map<String, String> values, Set<String> numeric) {
        Row(int line, Map<String, String> values) {
            this(line, values, Set.of());
        }

        /** The trimmed cell, or "" when the column is missing or empty. */
        String get(String column) {
            String v = values.get(column);
            return v == null ? "" : v.strip();
        }
    }

    /** One source row: its spreadsheet row number, its cells and (workbooks only) the positions of number cells. */
    record Record(int line, List<String> cells, Set<Integer> numeric) {
        Record(int line, List<String> cells) {
            this(line, cells, Set.of());
        }
    }

    /** The text that is hashed: without a byte-order mark, with LF line ends and without trailing blank lines. */
    static String normalize(String content) {
        String text = content.startsWith("﻿") ? content.substring(1) : content;
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        return text.stripTrailing();
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Parses normalized text; 409 for an empty file, a malformed quote or more than {@code maxRows} data rows. */
    static CsvFile parse(String normalized, int maxRows) {
        return parse(normalized, maxRows, Map.of());
    }

    /** {@link #parse(String, int)} with a column mapping (see {@link #table}). */
    static CsvFile parse(String normalized, int maxRows, Map<String, String> mapping) {
        require(!normalized.isBlank(), "The file is empty");
        return table(records(normalized), maxRows, mapping);
    }

    /** The records of normalized text, with the separator chosen from the header line. */
    static List<Record> records(String normalized) {
        int firstBreak = normalized.indexOf('\n');
        String headerLine = firstBreak < 0 ? normalized : normalized.substring(0, firstBreak);
        char separator = headerLine.indexOf('\t') >= 0
                ? '\t'
                : headerLine.indexOf(',') < 0 && headerLine.indexOf(';') >= 0 ? ';' : ',';
        return records(normalized, separator);
    }

    /**
     * The header and data rows of parsed records. {@code mapping} renames source columns: its keys and values are read
     * like headers ({@link #column}); a source column mapped to "" is ignored, an unmapped one keeps its own name. 409
     * when two columns end up with the same name.
     */
    static CsvFile table(List<Record> records, int maxRows, Map<String, String> mapping) {
        require(!records.isEmpty(), "The file is empty");
        var header = records.getFirst().cells();
        var source = new ArrayList<String>();
        for (String h : header) source.add(column(h));
        for (int i = 0; i < source.size(); i++) {
            require(!source.get(i).isEmpty(), "Header cell " + (i + 1) + " is empty; every column needs a name");
            require(
                    source.indexOf(source.get(i)) == i,
                    "Column '" + source.get(i) + "' appears more than once in the header");
        }
        var map = new LinkedHashMap<String, String>();
        if (mapping != null)
            for (var e : mapping.entrySet())
                if (e.getKey() != null) map.put(column(e.getKey()), e.getValue() == null ? "" : column(e.getValue()));
        // Target column name per source position; null = ignored.
        var targets = new ArrayList<String>();
        var headers = new ArrayList<String>();
        for (String name : source) {
            String target = map.getOrDefault(name, name);
            if (target.isEmpty()) {
                targets.add(null);
                continue;
            }
            require(!headers.contains(target), "Two columns are mapped to '" + target + "'; map each column once");
            targets.add(target);
            headers.add(target);
        }
        var rows = new ArrayList<Row>();
        for (int r = 1; r < records.size(); r++) {
            var rec = records.get(r);
            if (rec.cells().stream().allMatch(String::isBlank)) continue;
            require(
                    rec.cells().size() <= source.size(),
                    "Row " + rec.line() + " has " + rec.cells().size() + " cells but the header has " + source.size());
            var values = new LinkedHashMap<String, String>();
            var numeric = new HashSet<String>();
            for (int c = 0; c < source.size(); c++) {
                String target = targets.get(c);
                if (target == null) continue;
                values.put(target, c < rec.cells().size() ? rec.cells().get(c) : "");
                if (rec.numeric().contains(c)) numeric.add(target);
            }
            rows.add(new Row(rec.line(), values, numeric.isEmpty() ? Set.of() : Set.copyOf(numeric)));
            require(rows.size() <= maxRows, "A file can contain at most " + maxRows + " data rows; split the file");
        }
        require(!rows.isEmpty(), "The file has a header but no data rows");
        return new CsvFile(headers, rows);
    }

    /** The table as CSV text (header and rows, quoted where needed): the hashed form of a workbook or mapped file. */
    String canonical() {
        var out = new StringBuilder();
        out.append(String.join(",", headers.stream().map(CsvFile::quote).toList()));
        for (var row : rows) {
            out.append('\n');
            out.append(String.join(
                    ",", headers.stream().map(h -> quote(row.values().get(h))).toList()));
        }
        return out.toString();
    }

    /** One CSV cell: quoted when it holds a separator, quote, line break or surrounding spaces. */
    static String quote(String value) {
        String v = value == null ? "" : value;
        if (v.isEmpty()) return "";
        boolean plain = v.chars().noneMatch(ch -> ch == ',' || ch == '"' || ch == '\n' || ch == '\r' || ch == ';')
                && v.strip().equals(v);
        return plain ? v : "\"" + v.replace("\"", "\"\"") + "\"";
    }

    /** {@code " Unit cost "} → {@code unit_cost}. */
    static String column(String header) {
        return header.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
    }

    private static List<Record> records(String text, char separator) {
        var out = new ArrayList<Record>();
        var cells = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean quoted = false;
        boolean cellStarted = false;
        int line = 1;
        int recordLine = 1;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else quoted = false;
                } else {
                    if (ch == '\n') line++;
                    cell.append(ch);
                }
            } else if (ch == '"' && !cellStarted) {
                quoted = true;
                cellStarted = true;
            } else if (ch == separator) {
                cells.add(cell.toString());
                cell.setLength(0);
                cellStarted = false;
            } else if (ch == '\n') {
                cells.add(cell.toString());
                out.add(new Record(recordLine, List.copyOf(cells)));
                cells.clear();
                cell.setLength(0);
                cellStarted = false;
                line++;
                recordLine = line;
            } else {
                cell.append(ch);
                if (!Character.isWhitespace(ch)) cellStarted = true;
            }
        }
        require(!quoted, "Row " + recordLine + " has an opening quote without a closing quote");
        cells.add(cell.toString());
        out.add(new Record(recordLine, List.copyOf(cells)));
        return out;
    }
}
