package lk.dexlanka.erp.assistant;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder.FontStyle;
import com.openhtmltopdf.outputdevice.helper.ExternalResourceControlPriority;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Renders a {@link Report} as an A4 PDF. Every value is escaped into a fixed XHTML template and the renderer may not
 * load any external resource. It embeds an installed system font when it finds one (Sinhala and Tamil need Nirmala UI
 * on Windows), and otherwise uses the PDF's built-in Helvetica.
 */
@Component
class ReportPdf {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH).withZone(ZoneId.of("Asia/Colombo"));

    private record Font(String path, String family, int weight) {}

    private static final List<Font> CANDIDATES = List.of(
            new Font("C:/Windows/Fonts/arial.ttf", "ReportSans", 400),
            new Font("C:/Windows/Fonts/arialbd.ttf", "ReportSans", 700),
            new Font("C:/Windows/Fonts/Nirmala.ttf", "ReportScripts", 400),
            new Font("C:/Windows/Fonts/NirmalaB.ttf", "ReportScripts", 700),
            new Font("/System/Library/Fonts/Supplemental/Arial.ttf", "ReportSans", 400),
            new Font("/System/Library/Fonts/Supplemental/Arial Bold.ttf", "ReportSans", 700),
            new Font("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "ReportSans", 400),
            new Font("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "ReportSans", 700),
            new Font("/usr/share/fonts/truetype/noto/NotoSansSinhala-Regular.ttf", "ReportScripts", 400),
            new Font("/usr/share/fonts/truetype/noto/NotoSansTamil-Regular.ttf", "ReportScripts", 400));

    private final List<Font> fonts;

    ReportPdf() {
        var found = new ArrayList<Font>();
        for (var font : CANDIDATES) if (new File(font.path()).isFile()) found.add(font);
        this.fonts = List.copyOf(found);
    }

    byte[] render(Report report) {
        var out = new ByteArrayOutputStream();
        try {
            var builder = new PdfRendererBuilder();
            builder.useFastMode();
            builder.useExternalResourceAccessControl(
                    (uri, type) -> false, ExternalResourceControlPriority.RUN_BEFORE_RESOLVING_URI);
            builder.useExternalResourceAccessControl(
                    (uri, type) -> false, ExternalResourceControlPriority.RUN_AFTER_RESOLVING_URI);
            for (var font : fonts)
                builder.useFont(new File(font.path()), font.family(), font.weight(), FontStyle.NORMAL, true);
            builder.withHtmlContent(html(report), null);
            builder.toStream(out);
            builder.run();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    String html(Report r) {
        var h = new StringBuilder(16_384);
        h.append("<html><head><meta charset=\"utf-8\"/><title>")
                .append(esc(r.title()))
                .append("</title><style>")
                .append(css(r))
                .append("</style></head><body>");
        h.append("<div class=\"head\"><div class=\"company\">")
                .append(esc(r.company()))
                .append("</div><h1>")
                .append(esc(r.title()))
                .append("</h1><div class=\"period\">")
                .append(esc(r.periodText()))
                .append("</div><div class=\"meta\">Prepared by Ask ERP for ")
                .append(esc(r.preparedBy()))
                .append(" on ")
                .append(esc(STAMP.format(r.generatedAt())))
                .append(" (Colombo time)")
                .append(r.currency().isBlank() ? "" : " · Amounts in " + esc(r.currency()))
                .append("</div></div>");

        if (!r.highlights().isEmpty()) {
            h.append("<h2>Key figures</h2><table class=\"kpis\">");
            var facts = r.highlights();
            for (int i = 0; i < facts.size(); i += 3) {
                h.append("<tr>");
                for (int j = i; j < i + 3; j++) {
                    if (j < facts.size())
                        h.append("<td class=\"kpi\"><div class=\"label\">")
                                .append(esc(facts.get(j).label()))
                                .append("</div><div class=\"value\">")
                                .append(esc(facts.get(j).value()))
                                .append("</div></td>");
                    else h.append("<td class=\"blank\"></td>");
                }
                h.append("</tr>");
            }
            h.append("</table>");
        }
        if (!r.findings().isEmpty()) {
            h.append("<h2>Findings</h2><ul class=\"findings\">");
            for (String f : r.findings()) h.append("<li>").append(esc(f)).append("</li>");
            h.append("</ul>");
        }
        if (r.analysis() != null && !r.analysis().isBlank()) {
            h.append("<h2>AI analysis</h2><div class=\"analysis\">");
            for (String paragraph : r.analysis().split("\\n\\s*\\n|\\n"))
                if (!paragraph.isBlank())
                    h.append("<p>").append(esc(paragraph.strip())).append("</p>");
            h.append("<p class=\"caveat\">Written by ")
                    .append(esc(r.model() == null ? "an AI model" : r.model()))
                    .append(" from the figures in this report only. Check it against the tables before acting on it.")
                    .append("</p></div>");
        }
        for (var t : r.tables()) {
            h.append("<h2>").append(esc(t.title())).append("</h2>");
            if (t.rows().isEmpty() && t.total() == null) {
                h.append("<p class=\"empty\">No records in this period.</p>");
                continue;
            }
            h.append("<table class=\"data\"><thead><tr>");
            for (int c = 0; c < t.columns().size(); c++)
                h.append("<th")
                        .append(cls(t, c))
                        .append(">")
                        .append(esc(t.columns().get(c)))
                        .append("</th>");
            h.append("</tr></thead><tbody>");
            if (t.rows().isEmpty())
                h.append("<tr><td colspan=\"")
                        .append(t.columns().size())
                        .append("\" class=\"empty\">No records.</td></tr>");
            for (var row : t.rows()) cells(h, t, row, "");
            if (t.total() != null) cells(h, t, t.total(), " class=\"total\"");
            h.append("</tbody></table>");
        }
        if (!r.notes().isEmpty()) {
            h.append("<h2>Notes</h2><ul class=\"notes\">");
            for (String n : r.notes()) h.append("<li>").append(esc(n)).append("</li>");
            h.append("</ul>");
        }
        h.append("</body></html>");
        return h.toString();
    }

    private static void cells(StringBuilder h, Report.Table t, List<String> row, String rowClass) {
        h.append("<tr").append(rowClass).append(">");
        for (int c = 0; c < t.columns().size(); c++)
            h.append("<td")
                    .append(cls(t, c))
                    .append(">")
                    .append(esc(c < row.size() ? row.get(c) : ""))
                    .append("</td>");
        h.append("</tr>");
    }

    private static String cls(Report.Table t, int column) {
        return Boolean.TRUE.equals(t.numeric().get(column)) ? " class=\"num\"" : "";
    }

    private String css(Report r) {
        String family = fonts.stream().anyMatch(f -> f.family().equals("ReportSans")) ? "'ReportSans', " : "";
        String scripts = fonts.stream().anyMatch(f -> f.family().equals("ReportScripts")) ? "'ReportScripts', " : "";
        boolean wide = r.tables().stream().anyMatch(t -> t.columns().size() > 7);
        return """
                @page { size: A4 %s; margin: 16mm 13mm 18mm 13mm;
                  @bottom-left { content: "%s"; font-family: %s%ssans-serif; font-size: 8pt; color: #555f6d; }
                  @bottom-right { content: "Page " counter(page) " of " counter(pages); font-family: %s%ssans-serif; font-size: 8pt; color: #555f6d; } }
                body { font-family: %s%ssans-serif; font-size: 9.5pt; line-height: 1.4; color: #182333; }
                .head { border-bottom: 2px solid #182333; padding-bottom: 8px; margin-bottom: 6px; }
                .company { font-size: 10pt; font-weight: bold; color: #414d5d; }
                h1 { font-size: 20pt; margin: 2px 0 2px 0; }
                .period { font-size: 11pt; font-weight: bold; }
                .meta { font-size: 8pt; color: #555f6d; margin-top: 3px; }
                h2 { font-size: 11.5pt; margin: 14px 0 5px 0; page-break-after: avoid; }
                table { border-collapse: collapse; width: 100%%; }
                table.kpis td { width: 33.3%%; padding: 6px 7px; border: 1px solid #d3d9e1; vertical-align: top; }
                table.kpis td.blank { border: none; }
                .kpi .label { font-size: 8pt; color: #555f6d; }
                .kpi .value { font-size: 10.5pt; font-weight: bold; margin-top: 2px; }
                ul { margin: 0; padding-left: 16px; }
                li { margin-bottom: 3px; }
                .analysis p { margin: 0 0 6px 0; }
                .analysis .caveat, .empty { font-size: 8pt; color: #555f6d; }
                table.data { -fs-table-paginate: paginate; font-size: %s; }
                table.data th { text-align: left; border-bottom: 1.5px solid #182333; padding: 4px 4px; font-size: 8pt; }
                table.data td { border-bottom: 0.5px solid #c4ccd6; padding: 3px 4px; vertical-align: top; word-wrap: break-word; }
                table.data tr { page-break-inside: avoid; }
                table.data .num { text-align: right; }
                table.data tr.total td { font-weight: bold; border-top: 1.5px solid #182333; border-bottom: none; }
                .notes { font-size: 8pt; color: #414d5d; }
                """.formatted(
                        wide ? "landscape" : "portrait",
                        css(r.title() + " · " + r.periodText()),
                        family,
                        scripts,
                        family,
                        scripts,
                        family,
                        scripts,
                        wide ? "7.5pt" : "8.5pt");
    }

    /** Escapes text for a CSS string inside a style element. */
    private static String css(String text) {
        var out = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == ' ' || c == '·' || c == '-' || c == '(' || c == ')' || c == ',')
                out.append(c);
            else out.append('\\').append(Integer.toHexString(c)).append(' ');
        }
        return out.toString();
    }

    static String esc(String text) {
        if (text == null) return "";
        var out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> {
                    // XML 1.0 forbids most control characters.
                    if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') out.append(' ');
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }
}
