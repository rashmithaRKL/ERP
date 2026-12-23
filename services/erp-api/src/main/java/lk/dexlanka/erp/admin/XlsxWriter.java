package lk.dexlanka.erp.admin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * V105: writes a one-sheet Excel workbook (.xlsx) with the JDK only, for the import templates. The header row is bold
 * and frozen; code columns (SKU, barcode, lot) are formatted as Text for the whole column, so values typed later such
 * as {@code 00123} keep their leading zeros; other cells that look like plain numbers are written as numbers.
 */
final class XlsxWriter {
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9]\\d{0,14})(\\.\\d{1,6})?");

    private XlsxWriter() {}

    static byte[] workbook(String sheetName, List<String> headers, List<List<String>> rows, Set<String> textColumns) {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            entry(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">\
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>\
                    <Default Extension="xml" ContentType="application/xml"/>\
                    <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>\
                    <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>\
                    <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>\
                    </Types>""");
            entry(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>\
                    </Relationships>""");
            entry(zip, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" \
                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">\
                    <sheets><sheet name="%s" sheetId="1" r:id="rId1"/></sheets></workbook>""".formatted(escape(sheetName)));
            entry(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>\
                    <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>\
                    </Relationships>""");
            // Cell styles: 0 default, 1 bold header, 2 Text (number format 49) for code columns.
            entry(zip, "xl/styles.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">\
                    <fonts count="2"><font><sz val="11"/><name val="Calibri"/></font>\
                    <font><b/><sz val="11"/><name val="Calibri"/></font></fonts>\
                    <fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>\
                    <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>\
                    <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>\
                    <cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>\
                    <xf numFmtId="49" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyNumberFormat="1"/>\
                    <xf numFmtId="49" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs>\
                    <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>\
                    </styleSheet>""");
            entry(zip, "xl/worksheets/sheet1.xml", sheet(headers, rows, textColumns));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private static String sheet(List<String> headers, List<List<String>> rows, Set<String> textColumns) {
        var x = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">\
                <sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>\
                <cols>""");
        for (int c = 0; c < headers.size(); c++) {
            boolean text = textColumns.contains(headers.get(c));
            x.append("<col min=\"")
                    .append(c + 1)
                    .append("\" max=\"")
                    .append(c + 1)
                    .append("\" width=\"")
                    .append(Math.max(12, Math.min(40, headers.get(c).length() + 4)))
                    .append("\" customWidth=\"1\"")
                    .append(text ? " style=\"2\"" : "")
                    .append("/>");
        }
        x.append("</cols><sheetData>");
        x.append("<row r=\"1\">");
        for (int c = 0; c < headers.size(); c++) cell(x, c, 1, headers.get(c), 1, true);
        x.append("</row>");
        for (int r = 0; r < rows.size(); r++) {
            int line = r + 2;
            x.append("<row r=\"").append(line).append("\">");
            var row = rows.get(r);
            for (int c = 0; c < headers.size() && c < row.size(); c++) {
                String value = row.get(c);
                if (value == null || value.isEmpty()) continue;
                boolean text = textColumns.contains(headers.get(c));
                cell(
                        x,
                        c,
                        line,
                        value,
                        text ? 2 : 0,
                        text || !NUMBER.matcher(value).matches());
            }
            x.append("</row>");
        }
        x.append("</sheetData></worksheet>");
        return x.toString();
    }

    private static void cell(StringBuilder x, int column, int line, String value, int style, boolean text) {
        x.append("<c r=\"").append(columnName(column)).append(line).append('"');
        if (style != 0) x.append(" s=\"").append(style).append('"');
        if (text)
            x.append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                    .append(escape(value))
                    .append("</t></is></c>");
        else x.append("><v>").append(value).append("</v></c>");
    }

    /** Zero-based column index → {@code A}, {@code B}, … {@code AA}. */
    static String columnName(int index) {
        var name = new StringBuilder();
        for (int n = index + 1; n > 0; n = (n - 1) / 26) name.insert(0, (char) ('A' + (n - 1) % 26));
        return name.toString();
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /** XML text: escapes markup and drops characters XML 1.0 cannot hold. */
    static String escape(String value) {
        var out = new StringBuilder(value.length());
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> {
                    if (ch >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') out.append(ch);
                }
            }
        }
        return out.toString();
    }
}
