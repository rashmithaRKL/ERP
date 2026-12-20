package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.platform.Store.require;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * V105: turns an upload (CSV text, cells pasted from a spreadsheet, or a base64 .xlsx workbook) and an optional column
 * mapping into a {@link CsvFile} table, its content hash and the cell warnings.
 *
 * <p>The hash identifies the content for "already imported" checks: an unmapped CSV keeps the V8 hash of its normalized
 * text; a workbook or mapped file hashes its table as CSV ({@link CsvFile#canonical}).
 */
final class ImportSource {
    static final int MAX_WARNINGS = 500;

    private ImportSource() {}

    /**
     * @param format CSV, PASTE or XLSX
     * @param sheets the workbook's sheet names (empty for text)
     * @param sourceHeaders the header cells as written in the file (before mapping)
     * @param warnings the first {@value #MAX_WARNINGS} cell warnings
     * @param warningCount all cell warnings
     */
    record Decoded(
            String format,
            List<String> sheets,
            String sheet,
            List<String> sourceHeaders,
            CsvFile table,
            String hash,
            List<Map<String, Object>> warnings,
            int warningCount) {}

    /** The upload format: the given one, else {@code XLSX} for an .xlsx file name, else {@code CSV}. */
    static String format(String fileName, String format) {
        if (format != null && !format.isBlank()) return format.strip().toUpperCase(Locale.ROOT);
        return fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx") ? "XLSX" : "CSV";
    }

    /** The source records (header first) without mapping; for the inspect step. */
    static Decoded decode(
            String fileName,
            String content,
            String format,
            String sheet,
            Map<String, String> mapping,
            int maxRows,
            Set<String> codeColumns) {
        String f = format(fileName, format);
        require(Set.of("CSV", "PASTE", "XLSX").contains(f), "Choose CSV, PASTE or XLSX as the file format");
        List<CsvFile.Record> records;
        List<String> sheets = List.of();
        String chosen = null;
        String hash;
        CsvFile table;
        boolean mapped = mapping != null && !mapping.isEmpty();
        if (f.equals("XLSX")) {
            var book = XlsxReader.read(base64(content), sheet, maxRows);
            records = book.records();
            sheets = book.sheets();
            chosen = book.sheet();
            table = CsvFile.table(records, maxRows, mapping);
            hash = CsvFile.sha256(table.canonical());
        } else {
            String text = CsvFile.normalize(content);
            require(!text.isBlank(), "The file is empty");
            records = CsvFile.records(text);
            table = CsvFile.table(records, maxRows, mapping);
            hash = CsvFile.sha256(mapped ? table.canonical() : text);
        }
        var warnings = new ArrayList<Map<String, Object>>();
        int count = 0;
        for (var row : table.rows())
            for (String column : table.headers())
                if (row.numeric().contains(column)
                        && codeColumns.contains(column)
                        && !row.get(column).isEmpty()) {
                    count++;
                    if (warnings.size() < MAX_WARNINGS)
                        warnings.add(warning(
                                row.line(),
                                column,
                                "Read from a number cell: leading zeros may have been lost. Format the column as Text in"
                                        + " the spreadsheet and type the code again if it should start with 0."));
                }
        return new Decoded(f, sheets, chosen, records.getFirst().cells(), table, hash, List.copyOf(warnings), count);
    }

    static Map<String, Object> warning(Integer row, String column, String message) {
        var w = new LinkedHashMap<String, Object>();
        w.put("row", row);
        w.put("column", column);
        w.put("message", message);
        return w;
    }

    /** Standard base64, optionally with a {@code data:...;base64,} prefix and line breaks. */
    static byte[] base64(String content) {
        String v = content == null ? "" : content.strip();
        int comma = v.startsWith("data:") ? v.indexOf(',') : -1;
        if (comma >= 0) v = v.substring(comma + 1);
        try {
            return Base64.getMimeDecoder().decode(v);
        } catch (IllegalArgumentException e) {
            throw new XlsxReader.ImportFileException(
                    "The workbook upload is damaged (invalid base64); choose it again");
        }
    }
}
