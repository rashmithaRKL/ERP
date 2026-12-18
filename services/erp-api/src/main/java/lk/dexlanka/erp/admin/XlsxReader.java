package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.platform.Store.require;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * V105: reads one sheet of an Excel workbook (.xlsx, Office Open XML) with the JDK only ({@code java.util.zip} and
 * StAX), as {@link CsvFile.Record}s.
 *
 * <ul>
 *   <li>Cells: shared strings (rich text runs joined, phonetic runs skipped), inline strings, numbers, booleans
 *       ({@code TRUE}/{@code FALSE}), ISO dates, error codes as their text. A formula is read as its cached value; one
 *       without a cached value is empty. Numbers keep at most 15 significant digits and no exponent ({@code 1E3} →
 *       {@code 1000}); a number cell formatted as a date becomes {@code yyyy-MM-dd} (1900 and 1904 date systems).
 *   <li>Text cells stay text, so SKUs and barcodes such as {@code 00123} keep their leading zeros. Number cells are
 *       flagged ({@link CsvFile.Record#numeric}) so a code column read from a number can be reported.
 *   <li>Limits: {@value #MAX_BYTES} bytes per file, {@value #MAX_ENTRIES} archive entries, {@value #MAX_UNCOMPRESSED}
 *       bytes after decompression in total (counted while inflating, so a zip bomb stops early), {@value
 *       #MAX_COLUMNS} columns, and at most {@code maxRows + 1} non-empty rows are kept.
 *   <li>XML: DTDs and external entities are disabled, and a document that declares a DTD is refused.
 * </ul>
 *
 * <p>File problems are a 409 with a message the person can act on.
 */
final class XlsxReader {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final long MAX_UNCOMPRESSED = 64L * 1024 * 1024;
    static final int MAX_ENTRIES = 2000;
    static final int MAX_COLUMNS = 200;
    private static final int MAX_SHEET_NAME = 100;

    private XlsxReader() {}

    /** The sheet names of the workbook, the chosen sheet and its non-empty rows. */
    record Workbook(List<String> sheets, String sheet, List<CsvFile.Record> records) {}

    static Workbook read(byte[] bytes, String sheetName, int maxRows) {
        require(bytes.length > 0, "The file is empty");
        require(bytes.length <= MAX_BYTES, "An XLSX file can be at most 5 MB; split the file or save it as CSV");
        if (bytes.length >= 4
                && (bytes[0] & 0xFF) == 0xD0
                && (bytes[1] & 0xFF) == 0xCF
                && (bytes[2] & 0xFF) == 0x11
                && (bytes[3] & 0xFF) == 0xE0)
            throw new ImportFileException(
                    "This is an old Excel 97-2003 (.xls) file or a password-protected workbook. Save it as Excel Workbook (.xlsx) or CSV UTF-8 and choose it again.");
        require(
                bytes.length >= 4 && bytes[0] == 'P' && bytes[1] == 'K',
                "This is not an Excel workbook (.xlsx). Save it as Excel Workbook or CSV UTF-8 and choose it again.");
        var parts = unzip(bytes);
        var workbookXml = parts.get("xl/workbook.xml");
        require(workbookXml != null, "The workbook has no xl/workbook.xml; save it again as Excel Workbook (.xlsx)");
        var book = workbook(workbookXml);
        require(!book.sheets().isEmpty(), "The workbook has no sheets");
        var rels = relationships(parts.get("xl/_rels/workbook.xml.rels"));
        Sheet chosen = null;
        if (sheetName == null || sheetName.isBlank()) chosen = book.sheets().getFirst();
        else for (var s : book.sheets()) if (s.name().equalsIgnoreCase(sheetName.strip())) chosen = s;
        require(
                chosen != null,
                "The workbook has no sheet named " + sheetName + "; choose one of: "
                        + String.join(
                                ", ", book.sheets().stream().map(Sheet::name).toList()));
        String target = rels.get(chosen.relationship());
        require(target != null, "Sheet " + chosen.name() + " has no worksheet part");
        String path = target.startsWith("/") ? target.substring(1) : "xl/" + target;
        path = normalizePath(path);
        var sheetXml = parts.get(path);
        require(sheetXml != null, "Sheet " + chosen.name() + " is not a worksheet (it may be a chart sheet)");
        var strings = sharedStrings(parts.get("xl/sharedStrings.xml"));
        var dates = dateStyles(parts.get("xl/styles.xml"));
        var records = sheet(sheetXml, strings, dates, book.date1904(), maxRows);
        return new Workbook(book.sheets().stream().map(Sheet::name).toList(), chosen.name(), records);
    }

    /** A file problem the person can fix (HTTP 409 like {@code require}). */
    static final class ImportFileException extends org.springframework.web.server.ResponseStatusException {
        ImportFileException(String message) {
            super(org.springframework.http.HttpStatus.CONFLICT, message);
        }
    }

    // ------------------------------------------------------------------ archive

    private static Map<String, byte[]> unzip(byte[] bytes) {
        var parts = new HashMap<String, byte[]>();
        long total = 0;
        int entries = 0;
        var buffer = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries++;
                require(entries <= MAX_ENTRIES, "The workbook has too many parts; save it again as a plain workbook");
                String name = normalizePath(entry.getName());
                boolean keep = !entry.isDirectory() && wanted(name);
                var out = keep ? new ByteArrayOutputStream() : null;
                int n;
                while ((n = zip.read(buffer)) > 0) {
                    total += n;
                    require(
                            total <= MAX_UNCOMPRESSED,
                            "The workbook is larger than 64 MB when unpacked; split it or save it as CSV");
                    if (out != null) out.write(buffer, 0, n);
                }
                if (out != null) {
                    require(!parts.containsKey(name), "The workbook contains the part " + name + " twice");
                    parts.put(name, out.toByteArray());
                }
            }
        } catch (ZipException e) {
            throw new ImportFileException(
                    "The workbook could not be opened (damaged, encrypted or not an .xlsx file). Save it again as Excel Workbook or CSV UTF-8.");
        } catch (IOException e) {
            throw new ImportFileException("The workbook could not be read; save it again and choose it again");
        }
        require(entries > 0, "This is not an Excel workbook (.xlsx)");
        return parts;
    }

    private static boolean wanted(String name) {
        return name.equals("xl/workbook.xml")
                || name.equals("xl/_rels/workbook.xml.rels")
                || name.equals("xl/sharedStrings.xml")
                || name.equals("xl/styles.xml")
                || (name.startsWith("xl/worksheets/") && name.endsWith(".xml"));
    }

    /** Lower-case-insensitive part names keep their case; {@code ./} and {@code a/../} segments are resolved. */
    private static String normalizePath(String raw) {
        var segments = new ArrayList<String>();
        for (String part : raw.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!segments.isEmpty()) segments.removeLast();
                continue;
            }
            segments.add(part);
        }
        return String.join("/", segments);
    }

    // ------------------------------------------------------------------ XML

    private static final XMLInputFactory XML = factory();

    private static XMLInputFactory factory() {
        var f = XMLInputFactory.newFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        return f;
    }

    private interface Visitor {
        void visit(XMLStreamReader x) throws XMLStreamException;
    }

    /** Streams a part; refuses DTDs and entity references. */
    private static void parse(byte[] xml, String part, Visitor visitor) {
        XMLStreamReader x = null;
        try (InputStream in = new ByteArrayInputStream(xml)) {
            x = XML.createXMLStreamReader(in);
            while (x.hasNext()) {
                int event = x.next();
                if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE)
                    throw new ImportFileException(
                            "The workbook part " + part + " declares a DTD or entity; such files are refused");
                visitor.visit(x);
            }
        } catch (XMLStreamException e) {
            throw new ImportFileException("The workbook part " + part + " is not valid XML; save the file again");
        } catch (IOException e) {
            throw new ImportFileException("The workbook could not be read");
        } finally {
            if (x != null)
                try {
                    x.close();
                } catch (XMLStreamException ignored) {
                    // nothing to release
                }
        }
    }

    private record Sheet(String name, String relationship) {}

    private record Book(List<Sheet> sheets, boolean date1904) {}

    private static Book workbook(byte[] xml) {
        var sheets = new ArrayList<Sheet>();
        boolean[] date1904 = {false};
        parse(xml, "xl/workbook.xml", x -> {
            if (x.getEventType() != XMLStreamConstants.START_ELEMENT) return;
            String local = x.getLocalName();
            if (local.equals("workbookPr")) {
                String v = attribute(x, "date1904");
                date1904[0] = "1".equals(v) || "true".equalsIgnoreCase(v);
            } else if (local.equals("sheet")) {
                String name = attribute(x, "name");
                String rel = null;
                for (int i = 0; i < x.getAttributeCount(); i++)
                    if (x.getAttributeLocalName(i).equals("id")
                            && x.getAttributeNamespace(i) != null
                            && x.getAttributeNamespace(i).contains("relationships")) rel = x.getAttributeValue(i);
                if (name != null && rel != null && name.length() <= MAX_SHEET_NAME) sheets.add(new Sheet(name, rel));
            }
        });
        return new Book(sheets, date1904[0]);
    }

    private static Map<String, String> relationships(byte[] xml) {
        var rels = new HashMap<String, String>();
        if (xml == null) return rels;
        parse(xml, "xl/_rels/workbook.xml.rels", x -> {
            if (x.getEventType() == XMLStreamConstants.START_ELEMENT
                    && x.getLocalName().equals("Relationship")
                    && !"External".equalsIgnoreCase(attribute(x, "TargetMode"))) {
                String id = attribute(x, "Id");
                String target = attribute(x, "Target");
                if (id != null && target != null) rels.put(id, target);
            }
        });
        return rels;
    }

    private static List<String> sharedStrings(byte[] xml) {
        var strings = new ArrayList<String>();
        if (xml == null) return strings;
        var current = new StringBuilder();
        boolean[] state = new boolean[3]; // in <si>, in <t>, in <rPh> (phonetic run, skipped)
        parse(xml, "xl/sharedStrings.xml", x -> {
            switch (x.getEventType()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    switch (x.getLocalName()) {
                        case "si" -> {
                            state[0] = true;
                            current.setLength(0);
                        }
                        case "t" -> state[1] = true;
                        case "rPh" -> state[2] = true;
                        default -> {}
                    }
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    if (state[0] && state[1] && !state[2]) current.append(x.getText());
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    switch (x.getLocalName()) {
                        case "si" -> {
                            state[0] = false;
                            strings.add(current.toString());
                        }
                        case "t" -> state[1] = false;
                        case "rPh" -> state[2] = false;
                        default -> {}
                    }
                }
                default -> {}
            }
        });
        return strings;
    }

    /** Built-in number formats that show a date (not times only). */
    private static final Set<Integer> DATE_FORMATS =
            Set.of(14, 15, 16, 17, 22, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 50, 51, 52, 53, 54, 55, 56, 57, 58);

    /** Per cell style index (the {@code s} attribute): whether it formats a number as a date. */
    private static List<Boolean> dateStyles(byte[] xml) {
        var styles = new ArrayList<Boolean>();
        if (xml == null) return styles;
        var custom = new HashMap<Integer, String>();
        var formatIds = new ArrayList<Integer>();
        boolean[] inCellXfs = {false};
        parse(xml, "xl/styles.xml", x -> {
            if (x.getEventType() == XMLStreamConstants.START_ELEMENT) {
                switch (x.getLocalName()) {
                    case "numFmt" -> {
                        Integer id = integer(attribute(x, "numFmtId"));
                        if (id != null) custom.put(id, String.valueOf(attribute(x, "formatCode")));
                    }
                    case "cellXfs" -> inCellXfs[0] = true;
                    case "xf" -> {
                        if (inCellXfs[0]) {
                            Integer id = integer(attribute(x, "numFmtId"));
                            formatIds.add(id == null ? 0 : id);
                        }
                    }
                    default -> {}
                }
            } else if (x.getEventType() == XMLStreamConstants.END_ELEMENT
                    && x.getLocalName().equals("cellXfs")) inCellXfs[0] = false;
        });
        for (int id : formatIds)
            styles.add(custom.containsKey(id) ? dateFormat(custom.get(id)) : DATE_FORMATS.contains(id));
        return styles;
    }

    /** A custom format shows a date when, outside quoted text and [...] sections, it has a day or year token. */
    static boolean dateFormat(String code) {
        String plain = code.replaceAll("\"[^\"]*\"", "")
                .replaceAll("\\[[^]]*]", "")
                .replaceAll("\\\\.", "")
                .toLowerCase(Locale.ROOT);
        if (plain.contains("general")) return false;
        return plain.indexOf('d') >= 0 || plain.indexOf('y') >= 0;
    }

    private static List<CsvFile.Record> sheet(
            byte[] xml, List<String> strings, List<Boolean> dates, boolean date1904, int maxRows) {
        var records = new ArrayList<CsvFile.Record>();
        var cells = new TreeMap<Integer, String>();
        var numeric = new HashSet<Integer>();
        var text = new StringBuilder();
        // Current row and cell; flags: in <v>, in <is>, in <t>, in <rPh>
        int[] row = {0, -1, 0};
        String[] cell = new String[2]; // type, style
        boolean[] in = new boolean[4];
        parse(xml, "worksheet", x -> {
            switch (x.getEventType()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    switch (x.getLocalName()) {
                        case "row" -> {
                            Integer r = integer(attribute(x, "r"));
                            row[0] = r == null ? row[0] + 1 : r;
                            row[1] = -1;
                            cells.clear();
                            numeric.clear();
                        }
                        case "c" -> {
                            String ref = attribute(x, "r");
                            row[1] = ref == null ? row[1] + 1 : columnIndex(ref);
                            cell[0] = attribute(x, "t");
                            cell[1] = attribute(x, "s");
                            text.setLength(0);
                        }
                        case "v" -> in[0] = true;
                        case "is" -> in[1] = true;
                        case "t" -> in[2] = true;
                        case "rPh" -> in[3] = true;
                        default -> {}
                    }
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    if (in[0] || (in[1] && in[2] && !in[3])) text.append(x.getText());
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    switch (x.getLocalName()) {
                        case "v" -> in[0] = false;
                        case "is" -> in[1] = false;
                        case "t" -> in[2] = false;
                        case "rPh" -> in[3] = false;
                        case "c" -> {
                            int column = row[1];
                            String type = cell[0] == null ? "n" : cell[0];
                            String raw = text.toString();
                            String value = value(type, raw, cell[1], strings, dates, date1904);
                            if (!value.isBlank()) {
                                require(
                                        column >= 0 && column < MAX_COLUMNS,
                                        "Row " + row[0] + " has a value beyond column " + MAX_COLUMNS
                                                + "; remove the extra columns");
                                cells.put(column, value);
                                if (type.equals("n") && !isDate(cell[1], dates)) numeric.add(column);
                            }
                        }
                        case "row" -> {
                            if (!cells.isEmpty()) {
                                require(
                                        records.size() <= maxRows,
                                        "A file can contain at most " + maxRows + " data rows; split the file");
                                int width = cells.lastKey() + 1;
                                var list = new ArrayList<String>(width);
                                for (int i = 0; i < width; i++) list.add(cells.getOrDefault(i, ""));
                                records.add(new CsvFile.Record(row[0], List.copyOf(list), Set.copyOf(numeric)));
                            }
                        }
                        default -> {}
                    }
                }
                default -> {}
            }
        });
        require(!records.isEmpty(), "The sheet is empty");
        return records;
    }

    private static String value(
            String type, String raw, String style, List<String> strings, List<Boolean> dates, boolean date1904) {
        switch (type) {
            case "s" -> {
                Integer index = integer(raw.strip());
                require(
                        index != null && index >= 0 && index < strings.size(),
                        "The workbook refers to a missing shared text; save it again");
                return strings.get(index);
            }
            case "inlineStr", "str", "e" -> {
                return raw;
            }
            case "b" -> {
                return raw.isBlank() ? "" : raw.strip().equals("1") ? "TRUE" : "FALSE";
            }
            case "d" -> {
                String v = raw.strip();
                return v.length() >= 10 ? v.substring(0, 10) : v;
            }
            default -> {
                String v = raw.strip();
                if (v.isEmpty()) return "";
                if (isDate(style, dates)) {
                    try {
                        double serial = Double.parseDouble(v);
                        return date(serial, date1904);
                    } catch (NumberFormatException | java.time.DateTimeException e) {
                        return v;
                    }
                }
                return number(v);
            }
        }
    }

    private static boolean isDate(String style, List<Boolean> dates) {
        Integer s = integer(style);
        return s != null && s >= 0 && s < dates.size() && dates.get(s);
    }

    /** A cell number as plain text: at most 15 significant digits (what Excel shows), no exponent. */
    static String number(String v) {
        try {
            var d = new BigDecimal(v);
            if (d.precision() > 15) d = d.round(new MathContext(15));
            d = d.stripTrailingZeros();
            if (d.signum() == 0) return "0";
            return d.toPlainString();
        } catch (NumberFormatException e) {
            return v;
        }
    }

    static String date(double serial, boolean date1904) {
        long days = (long) Math.floor(serial);
        var base = date1904 ? LocalDate.of(1904, 1, 1) : LocalDate.of(1899, 12, 30);
        return base.plusDays(days).toString();
    }

    /** {@code "AB12"} → 27 (zero-based column). */
    static int columnIndex(String ref) {
        int index = 0;
        int letters = 0;
        for (char ch : ref.toUpperCase(Locale.ROOT).toCharArray()) {
            if (ch < 'A' || ch > 'Z') break;
            index = index * 26 + (ch - 'A' + 1);
            letters++;
            if (letters > 3) return Integer.MAX_VALUE;
        }
        return index - 1;
    }

    private static String attribute(XMLStreamReader x, String local) {
        for (int i = 0; i < x.getAttributeCount(); i++)
            if (x.getAttributeLocalName(i).equals(local)) return x.getAttributeValue(i);
        return null;
    }

    private static Integer integer(String v) {
        if (v == null) return null;
        try {
            return Integer.parseInt(v.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
