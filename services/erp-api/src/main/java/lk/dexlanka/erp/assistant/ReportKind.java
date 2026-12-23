package lk.dexlanka.erp.assistant;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lk.dexlanka.erp.assistant.AssistantEvidence.Source;
import lk.dexlanka.erp.platform.ReadAccess;

/**
 * The reports Ask ERP can build, in matching order (a "sales tax report" is a tax report). Roles mirror the screens
 * the figures come from and the EP-1 cost and price field audiences; ADMIN may run every report and an empty set
 * means every role. {@code module} is
 * the licensed module the figures need, or null for the core.
 */
enum ReportKind {
    TAX(
            "Tax report",
            "tax|taxes|taxation|vat|sscl|levy|levies|withholding|wht|statutory",
            Set.of("FINANCE"),
            null,
            new Source("Taxes", "/accounting?tab=taxes", null),
            "VAT and levies for the period, tax by code and rate, monthly trend and withholding"),
    PROFIT_AND_LOSS(
            "Profit and loss report",
            "profit|profits|loss|losses|p&l|p ?and ?l|pnl|income statement|earnings|margins?|expenses|profitability",
            Set.of("FINANCE"),
            "FINANCE",
            new Source("Profit and loss", "/accounting?tab=profit-and-loss", null),
            "revenue, cost of sales, margins and expenses against the previous period"),
    BALANCE_SHEET(
            "Balance sheet report",
            "balance sheet|assets|liabilities|equity|net worth|financial position",
            Set.of("FINANCE"),
            "FINANCE",
            new Source("Balance sheet", "/accounting?tab=balance-sheet", null),
            "assets, liabilities and equity with the movement over the period"),
    PAYABLES(
            "Payables report",
            "payables?|creditors|we owe|supplier balances?|supplier ageing|supplier aging|bills to pay|accounts payable",
            Set.of("FINANCE", "PLANNER", "WAREHOUSE"),
            "FINANCE",
            new Source("Payables", "/payables", null),
            "what is owed to suppliers, by age"),
    RECEIVABLES(
            "Receivables report",
            "receivables?|debtors|ageing|aging|owe us|owed to us|outstanding (?:customer )?invoices|collections?|customer balances?|credit control|accounts receivable|overdue (?:invoices|customers)",
            Set.of("FINANCE", "SALES"),
            "FINANCE",
            new Source("Receivables", "/receivables", null),
            "what customers owe, by age, overdue and over-limit customers"),
    INVENTORY(
            "Inventory report",
            "inventory|stock|stocks|warehouses?|lots|valuation|reorder|stock value",
            Set.of("PLANNER", "WAREHOUSE"),
            "INVENTORY",
            new Source("Inventory", "/inventory", null),
            "stock value by warehouse and quality status, and items below their reorder level"),
    PURCHASING(
            "Purchasing report",
            "purchases?|purchasing|procurement|buying|supplier invoices?|suppliers|spend",
            Set.of("FINANCE", "PLANNER", "WAREHOUSE"),
            "SALES_PROCUREMENT",
            new Source("Purchasing", "/purchasing", null),
            "purchase orders by status and supplier invoices by supplier"),
    SALES(
            "Sales report",
            "sales|sale|revenue|turnover|customers|invoiced|invoicing|selling",
            Set.of("FINANCE", "PLANNER", "SALES", "WAREHOUSE"),
            null,
            new Source("Sales orders", "/sales", null),
            "invoiced sales by customer and sales orders by status"),
    PRODUCTION(
            "Production report",
            "production|manufacturing|output|scrap|yield|factory|shop floor|work orders|late orders",
            Set.of(),
            "MANUFACTURING",
            new Source("Manufacturing orders", "/manufacturing", null),
            "output and scrap by product, open orders by status and late orders"),
    QUALITY(
            "Quality report",
            "quality|ncrs?|nonconformances?|non-conformances?|defects?|rework|capa|concessions?",
            Set.of(),
            "QUALITY",
            new Source("Traceability & recalls", "/traceability", null),
            "nonconformances by severity, top defects, scrap and rework"),
    OPERATIONS(
            "Operations activity report",
            "operations|activity|throughput|deliveries|inspections",
            Set.of("PLANNER"),
            "ANALYTICS",
            new Source("Operations analytics", "/analytics", null),
            "daily sales orders, production postings, deliveries and inspections"),
    OVERVIEW(
            "Business overview report",
            "overview|business|management|executive|company|overall|everything|full|complete|monthly|kpis?|dashboard|performance|summary",
            Set.of(),
            null,
            new Source("Workspace overview", "/", null),
            "key figures from every area you can open");

    private static final Pattern REQUEST = Pattern.compile(
            "\\b(reports?|pdf|analy[sz]e|analysis|overview|summary|summari[sz]e|p&l|balance sheet|income statement|profit and loss)\\b");
    private static final Pattern HELP = Pattern.compile("^(how (do|can|should)|where|what does|what is a) ");

    final String title;
    final Pattern keywords;
    final Set<String> roles;
    final String module;
    final Source source;
    final String contents;

    ReportKind(String title, String keywords, Set<String> roles, String module, Source source, String contents) {
        this.title = title;
        this.keywords = Pattern.compile("\\b(?:" + keywords + ")\\b");
        this.roles = roles;
        this.module = module;
        this.source = source;
        this.contents = contents;
    }

    /** Whether the question asks for a report rather than help on how to find one. */
    static boolean requested(String question) {
        String lower = question.toLowerCase(Locale.ROOT).strip();
        return !HELP.matcher(lower).find() && REQUEST.matcher(lower).find();
    }

    /** The first report whose words the question uses; a report request naming no area is a business overview. */
    static ReportKind match(String question) {
        return find(question).orElse(OVERVIEW);
    }

    static Optional<ReportKind> find(String question) {
        String lower = question.toLowerCase(Locale.ROOT);
        for (ReportKind kind : values()) if (kind.keywords.matcher(lower).find()) return Optional.of(kind);
        return Optional.empty();
    }

    /** Role check only; the module is checked against the workspace's plan. */
    boolean allows(String role) {
        // V84: a report for every role means every back-office role, never the till-only CASHIER.
        return "ADMIN".equals(role) || (roles.isEmpty() ? ReadAccess.EVERY_ROLE.contains(role) : roles.contains(role));
    }

    static List<ReportKind> areas() {
        return List.of(
                TAX,
                PROFIT_AND_LOSS,
                BALANCE_SHEET,
                RECEIVABLES,
                PAYABLES,
                INVENTORY,
                SALES,
                PURCHASING,
                PRODUCTION,
                QUALITY,
                OPERATIONS);
    }
}
