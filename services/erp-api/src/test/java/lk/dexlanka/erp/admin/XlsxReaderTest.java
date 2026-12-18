package lk.dexlanka.erp.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/**
 * V105 XLSX reading with the JDK only: cell types, leading zeros, dates, cached formula values, sheet choice, the
 * template round trip and the limits that refuse malicious workbooks (zip bombs, too many parts, DTDs and external
 * entities, old .xls files, damaged archives). A plain unit test: no Spring context.
 */
class XlsxReaderTest {
    private static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    /** A workbook from its sheets (name → sheet XML body inside {@code <sheetData>}) and optional extra parts. */
    static byte[] workbook(Map<String, String> sheets, Map<String, String> extra) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            var book = new StringBuilder(
                    "<?xml version=\"1.0\"?><workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheets>");
            var rels = new StringBuilder(
                    "<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
            int i = 1;
            for (var e : sheets.entrySet()) {
                book.append("<sheet name=\"")
                        .append(e.getKey())
                        .append("\" sheetId=\"")
                        .append(i)
                        .append("\" r:id=\"rId")
                        .append(i)
                        .append("\"/>");
                rels.append("<Relationship Id=\"rId")
                        .append(i)
                        .append("\" Type=\"x\" Target=\"worksheets/sheet")
                        .append(i)
                        .append(".xml\"/>");
                put(
                        zip,
                        "xl/worksheets/sheet" + i + ".xml",
                        "<?xml version=\"1.0\"?><worksheet xmlns=\"" + MAIN + "\"><sheetData>" + e.getValue()
                                + "</sheetData></worksheet>");
                i++;
            }
            put(zip, "xl/workbook.xml", book + "</sheets></workbook>");
            put(zip, "xl/_rels/workbook.xml.rels", rels + "</Relationships>");
            for (var e : extra.entrySet()) put(zip, e.getKey(), e.getValue());
        }
        return out.toByteArray();
    }

    private static void put(ZipOutputStream zip, String name, String content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String message(Runnable r) {
        try {
            r.run();
        } catch (ResponseStatusException e) {
            return e.getReason();
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    void readsStringsNumbersBooleansDatesAndCachedFormulaValues() throws Exception {
        String shared = "<?xml version=\"1.0\"?><sst xmlns=\"" + MAIN + "\">"
                + "<si><t>sku</t></si><si><t>name</t></si><si><t>00123</t></si>"
                + "<si><r><t>Choc</t></r><r><t xml:space=\"preserve\">olate &amp; vanilla</t></r>"
                + "<rPh><t>phonetic</t></rPh></si></sst>";
        String styles = "<?xml version=\"1.0\"?><styleSheet xmlns=\"" + MAIN + "\">"
                + "<numFmts><numFmt numFmtId=\"164\" formatCode=\"dd/mm/yyyy\"/>"
                + "<numFmt numFmtId=\"165\" formatCode=\"&quot;Rs.&quot; #,##0.00\"/></numFmts>"
                + "<cellXfs><xf numFmtId=\"0\"/><xf numFmtId=\"164\"/><xf numFmtId=\"14\"/><xf numFmtId=\"165\"/>"
                + "</cellXfs></styleSheet>";
        String rows = "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c>"
                + "<c r=\"C1\" t=\"inlineStr\"><is><t>barcode</t></is></c><c r=\"D1\" t=\"inlineStr\"><is><t>price</t></is></c>"
                + "<c r=\"E1\" t=\"inlineStr\"><is><t>expiry</t></is></c><c r=\"F1\" t=\"inlineStr\"><is><t>active</t></is></c>"
                + "<c r=\"G1\" t=\"inlineStr\"><is><t>total</t></is></c></row>"
                // Row 3: row 2 is missing (blank) in the sheet.
                + "<row r=\"3\"><c r=\"A3\" t=\"s\"><v>2</v></c><c r=\"B3\" t=\"s\"><v>3</v></c>"
                + "<c r=\"C3\"><v>4791234567893</v></c><c r=\"D3\" s=\"3\"><v>3500.5</v></c>"
                + "<c r=\"E3\" s=\"1\"><v>46387</v></c><c r=\"F3\" t=\"b\"><v>1</v></c>"
                + "<c r=\"G3\"><f>D3*2</f><v>7001</v></c></row>"
                + "<row r=\"4\"><c r=\"A4\"><v>123</v></c><c r=\"B4\" t=\"str\"><f>A4&amp;\"x\"</f><v>123x</v></c>"
                + "<c r=\"D4\"><v>1.0E3</v></c><c r=\"E4\" s=\"2\"><v>45658.75</v></c><c r=\"F4\" t=\"b\"><v>0</v></c>"
                + "<c r=\"G4\"><f>SUM(D4)</f></c></row>";
        var book = XlsxReader.read(
                workbook(Map.of("Products", rows), Map.of("xl/sharedStrings.xml", shared, "xl/styles.xml", styles)),
                null,
                100);
        assertThat(book.sheets()).containsExactly("Products");
        assertThat(book.records()).hasSize(3);
        assertThat(book.records().get(0).cells())
                .containsExactly("sku", "name", "barcode", "price", "expiry", "active", "total");
        var first = book.records().get(1);
        assertThat(first.line()).isEqualTo(3);
        // Text keeps its leading zeros; rich text runs are joined without the phonetic run.
        assertThat(first.cells())
                .containsExactly(
                        "00123", "Chocolate & vanilla", "4791234567893", "3500.5", "2026-12-31", "TRUE", "7001");
        assertThat(first.numeric()).containsExactlyInAnyOrder(2, 3, 6);
        var second = book.records().get(2);
        assertThat(second.cells()).containsExactly("123", "123x", "", "1000", "2025-01-01", "FALSE");
        assertThat(second.numeric()).containsExactlyInAnyOrder(0, 3);

        // Through the table: a numeric code column is reported, a text one is not.
        var table = CsvFile.table(book.records(), 100, Map.of("barcode", "barcode"));
        assertThat(table.rows().getFirst().numeric())
                .contains("barcode", "price")
                .doesNotContain("sku");
        assertThat(table.rows().get(1).numeric()).contains("sku");
    }

    @Test
    void choosesASheetByNameAndConvertsDateCells() throws Exception {
        var sheets = new LinkedHashMap<String, String>();
        sheets.put("Notes", "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>ignore me</t></is></c></row>");
        sheets.put(
                "Stock",
                "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>when</t></is></c></row>"
                        + "<row r=\"2\"><c r=\"A2\" s=\"1\"><v>0</v></c></row>");
        String styles = "<?xml version=\"1.0\"?><styleSheet xmlns=\"" + MAIN + "\"><cellXfs><xf numFmtId=\"0\"/>"
                + "<xf numFmtId=\"14\"/></cellXfs></styleSheet>";
        byte[] bytes = workbook(sheets, Map.of("xl/styles.xml", styles));
        assertThat(XlsxReader.read(bytes, null, 10).sheet()).isEqualTo("Notes");
        var stock = XlsxReader.read(bytes, "stock", 10);
        assertThat(stock.sheet()).isEqualTo("Stock");
        assertThat(stock.records().get(1).cells()).containsExactly("1899-12-30");
        assertThat(message(() -> XlsxReader.read(bytes, "Prices", 10)))
                .isEqualTo("The workbook has no sheet named Prices; choose one of: Notes, Stock");
    }

    @Test
    void templateRoundTripKeepsCodesAsText() {
        byte[] bytes = XlsxWriter.workbook(
                "Products",
                List.of("sku", "name", "barcode", "standard_cost"),
                List.of(List.of("0012345", "Cake & tea", "04791234567893", "2400.00")),
                Set.of("sku", "barcode"));
        var book = XlsxReader.read(bytes, null, 10);
        assertThat(book.records().get(0).cells()).containsExactly("sku", "name", "barcode", "standard_cost");
        assertThat(book.records().get(1).cells()).containsExactly("0012345", "Cake & tea", "04791234567893", "2400");
        assertThat(book.records().get(1).numeric()).containsExactly(3);
    }

    @Test
    void refusesMaliciousOrDamagedWorkbooks() throws Exception {
        // A DTD with an external entity (XXE) or entity expansion is refused, never resolved.
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>" + "<sst xmlns=\""
                + MAIN + "\"><si><t>&e;</t></si></sst>";
        byte[] withXxe = workbook(
                Map.of("S", "<row r=\"1\"><c t=\"s\"><v>0</v></c></row>"), Map.of("xl/sharedStrings.xml", xxe));
        assertThat(message(() -> XlsxReader.read(withXxe, null, 10)))
                .isIn(
                        "The workbook part xl/sharedStrings.xml declares a DTD or entity; such files are refused",
                        "The workbook part xl/sharedStrings.xml is not valid XML; save the file again");
        String bomb = "<?xml version=\"1.0\"?><!DOCTYPE lolz [<!ENTITY lol \"lol\"><!ENTITY lol2 \"&lol;&lol;&lol;\">]>"
                + "<worksheet xmlns=\"" + MAIN
                + "\"><sheetData><row><c t=\"inlineStr\"><is><t>&lol2;</t></is></c></row>"
                + "</sheetData></worksheet>";
        byte[] billionLaughs = workbook(Map.of("S", ""), Map.of());
        byte[] replaced = replace(billionLaughs, "xl/worksheets/sheet1.xml", bomb);
        assertThat(message(() -> XlsxReader.read(replaced, null, 10))).containsAnyOf("declares a DTD", "not valid XML");

        // Zip bomb: a small upload that inflates beyond the limit stops while inflating.
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            var zeros = new byte[1024 * 1024];
            for (int i = 0; i < 70; i++) zip.write(zeros);
            zip.closeEntry();
        }
        assertThat(out.size()).isLessThan(XlsxReader.MAX_BYTES);
        assertThat(message(() -> XlsxReader.read(out.toByteArray(), null, 10)))
                .isEqualTo("The workbook is larger than 64 MB when unpacked; split it or save it as CSV");

        // Too many parts.
        var many = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(many)) {
            for (int i = 0; i <= XlsxReader.MAX_ENTRIES; i++) put(zip, "p" + i, "");
        }
        assertThat(message(() -> XlsxReader.read(many.toByteArray(), null, 10)))
                .isEqualTo("The workbook has too many parts; save it again as a plain workbook");

        // Too large, not a workbook, an old .xls (OLE2) file, a damaged archive.
        assertThat(message(() -> XlsxReader.read(new byte[XlsxReader.MAX_BYTES + 1], null, 10)))
                .isEqualTo("An XLSX file can be at most 5 MB; split the file or save it as CSV");
        assertThat(message(() -> XlsxReader.read("sku,name\n1,2".getBytes(StandardCharsets.UTF_8), null, 10)))
                .startsWith("This is not an Excel workbook (.xlsx)");
        assertThat(message(() -> XlsxReader.read(
                        new byte[] {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0, 0, 0, 0}, null, 10)))
                .startsWith("This is an old Excel 97-2003 (.xls) file");
        byte[] damaged = workbook(Map.of("S", "<row r=\"1\"><c t=\"inlineStr\"><is><t>a</t></is></c></row>"), Map.of());
        byte[] truncated = java.util.Arrays.copyOf(damaged, damaged.length / 2);
        assertThatThrownBy(() -> XlsxReader.read(truncated, null, 10)).isInstanceOf(ResponseStatusException.class);

        // Invalid XML, missing shared text, too many rows, a value beyond the column limit.
        byte[] invalid = workbook(Map.of("S", "<row><c><v>1</c></row>"), Map.of());
        assertThat(message(() -> XlsxReader.read(invalid, null, 10))).contains("is not valid XML");
        byte[] missing = workbook(Map.of("S", "<row r=\"1\"><c t=\"s\"><v>7</v></c></row>"), Map.of());
        assertThat(message(() -> XlsxReader.read(missing, null, 10)))
                .isEqualTo("The workbook refers to a missing shared text; save it again");
        var rows = new StringBuilder();
        for (int i = 1; i <= 5; i++)
            rows.append("<row r=\"").append(i).append("\"><c><v>").append(i).append("</v></c></row>");
        byte[] tooMany = workbook(Map.of("S", rows.toString()), Map.of());
        assertThat(message(() -> XlsxReader.read(tooMany, null, 3)))
                .isEqualTo("A file can contain at most 3 data rows; split the file");
        byte[] wide = workbook(Map.of("S", "<row r=\"1\"><c r=\"ZZ1\"><v>1</v></c></row>"), Map.of());
        assertThat(message(() -> XlsxReader.read(wide, null, 3))).contains("beyond column 200");
    }

    private static byte[] replace(byte[] workbook, String part, String content) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(workbook));
                var zip = new ZipOutputStream(out)) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                byte[] data = in.readAllBytes();
                zip.putNextEntry(new ZipEntry(e.getName()));
                zip.write(e.getName().equals(part) ? content.getBytes(StandardCharsets.UTF_8) : data);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test
    void numbersAndColumnsAreNormalized() {
        assertThat(XlsxReader.number("4.791234567893E12")).isEqualTo("4791234567893");
        assertThat(XlsxReader.number("0.30000000000000004")).isEqualTo("0.3");
        assertThat(XlsxReader.number("-0.0")).isEqualTo("0");
        assertThat(XlsxReader.columnIndex("A1")).isZero();
        assertThat(XlsxReader.columnIndex("AB12")).isEqualTo(27);
        assertThat(XlsxWriter.columnName(27)).isEqualTo("AB");
        assertThat(XlsxReader.dateFormat("[$-409]d-mmm-yy;@")).isTrue();
        assertThat(XlsxReader.dateFormat("\"Day\" 0")).isFalse();
        assertThat(XlsxReader.dateFormat("hh:mm")).isFalse();
    }
}
