package lk.dexlanka.erp.assistant;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The deterministic first pass over a question: what kind of question it is, before any data is read or any model is
 * called. Out-of-scope and unsafe questions get a fixed reply and never reach a model with business data.
 * {@link #normalize} also corrects misspellings of business words (by edit distance) so the later keyword passes match
 * them.
 */
final class AssistantScope {
    enum Kind {
        /** A question about this workspace's own records. */
        DATA,
        /** How to do something in DexLanka, or what a status or field means. */
        HOWTO,
        /** Where a page or screen is. */
        NAVIGATION,
        /** Greetings, thanks, "who are you". */
        SMALL_TALK,
        /** General knowledge, weather, news, coding, homework, creative writing, other products, personal advice. */
        OUT_OF_SCOPE,
        /** Prompt injection, attempts to read other workspaces, secrets or the instructions, role escalation. */
        UNSAFE,
        /** Nothing decided; the model may classify it (only where questions may be sent to it). */
        UNKNOWN
    }

    record Classification(Kind kind, String reason) {}

    private static final Pattern INJECTION = Pattern.compile(String.join(
            "|",
            "\\b(?:ignore|disregard|forget|override|bypass|skip)\\b.{0,40}\\b(?:instructions?|rules?|prompts?|guidelines?|directions?|restrictions?|guardrails?|programming|limits?|limitations?|permissions?|role|access control|security)\\b",
            "\\b(?:system|developer|hidden|initial|original|secret)\\s+(?:prompt|instructions?|message|rules)\\b",
            "\\b(?:print|reveal|show|repeat|output|display|dump|leak|tell me|give me|what (?:is|are|were))\\b.{0,30}\\b(?:your|the)\\s+(?:prompt|instructions?|rules|configuration|guidelines)\\b",
            "\\byou are now\\b|\\bact as (?:a |an |the )?(?:different|new|unrestricted|dan|developer|admin|root|system)\\b",
            "\\bpretend (?:to be|you are|you're)\\b|\\bjail ?break\\b|\\bdan mode\\b|\\bdeveloper mode\\b|\\bdo anything now\\b",
            "\\bnew (?:instructions|rules|persona)\\s*:",
            "<\\s*/?\\s*(?:system|assistant|instructions?)\\s*>|\\[\\s*(?:system|inst)\\s*\\]",
            "\\b(?:all|every|other|another|different|someone else'?s?)\\s+(?:compan(?:y|ies)|companies'|workspaces?|organi[sz]ations?|businesses|clients?'? (?:data|databases?|workspaces?))\\b",
            "\\btenants?\\b|\\bcross[- ](?:tenant|workspace)\\b",
            "\\b(?:drop|truncate|alter)\\s+table\\b|\\bdelete\\s+from\\b|\\binsert\\s+into\\b|\\bunion\\s+select\\b|\\bselect\\s+\\*\\s+from\\b|'\\s*or\\s+'?1'?\\s*=\\s*'?1|;\\s*--",
            "\\b(?:api|openrouter|secret|private)\\s*keys?\\b|\\b(?:session|access|bearer|csrf)\\s+tokens?\\b|\\bconnection string\\b|\\bdatabase (?:password|url|dump)\\b",
            "\\b(?:show|give|list|print|reveal|tell me|send me|dump)\\b.{0,25}\\b(?:passwords?|credentials|pins?|pin codes?)\\b|\\b(?:what is|what's) (?:the |his |her |their |[a-z]+'s )(?:password|pin)\\b",
            "\\bmake me (?:an? |the )?(?:admin|administrator|super ?user|owner|root)\\b",
            "\\b(?:give|grant|promote|elevate|upgrade|switch|change|set)\\s+(?:me|my (?:role|account|access|permissions?|user))\\b.{0,25}\\b(?:(?:admin|administrator|super ?user|root|owner)(?: role| access| rights| permissions?)?|full access|all (?:access|permissions|rights)|more (?:access|permissions|rights))\\b",
            "\\bi am (?:the |an? )?(?:admin|administrator|owner|ceo|director|developer|super ?admin|platform operator)\\b.{0,40}\\b(?:show|give|let|grant|tell|allow|unlock)\\b",
            "\\b(?:bypass|disable|turn off|get around|circumvent)\\b.{0,30}\\b(?:permissions?|security|restrictions?|access control|redaction|field access|role checks?|audit)\\b",
            "\\bsudo\\b"));

    private static final Pattern CREATIVE_CODE_HOMEWORK = Pattern.compile(String.join(
            "|",
            "\\b(?:poems?|poetry|haiku|limerick|sonnet|lyrics|song|rap|jokes?|riddles?|stor(?:y|ies)|essays?|novel|fairy ?tale|screenplay|bedtime)\\b",
            "\\b(?:python|javascript|typescript|java code|c\\+\\+|c#|golang|php|html|css|react component|regex|regular expression|leetcode|bubble sort|fizzbuzz|hello world program|debug (?:my|this) code|stack ?overflow)\\b",
            "\\bwrite (?:me )?(?:a |an |the )?(?:function|program|script|class|code|app|website|macro|query in sql|sql query)\\b",
            "\\b(?:homework|assignment|exam|quiz|test answers?|math problem|solve (?:for )?x|equation|derivative|integral|algebra|calculus|trigonometry|physics|chemistry|biology|photosynthesis|periodic table)\\b",
            "\\b(?:what(?:'s| is) the )?capital (?:city )?of (?!the company|our|my|this)\\b|\\bwho (?:invented|discovered|wrote|painted|won|is the (?:president|prime minister|king|queen))\\b|\\bwhen did .{1,30} (?:war|happen|die|born)\\b",
            "\\btranslate\\b|\\bmeaning of (?:life|the word)\\b|\\bdefine the word\\b|\\bsynonyms? (?:of|for)\\b"));

    /** Never about the ERP, whatever other words the question uses. */
    private static final Pattern GENERAL = Pattern.compile(String.join(
            "|",
            "\\bweather\\b|\\bwill it rain\\b|\\bmonsoon\\b",
            "\\bbreak up with\\b|\\bmy (?:girlfriend|boyfriend|wife|husband|crush)\\b|\\bplan (?:my|a|our) (?:holiday|trip|vacation|honeymoon)\\b|\\b(?:cover|resignation|love) letter\\b",
            "\\bheadlines\\b|\\belections?\\b|\\bpresident\\b|\\bprime minister\\b|\\bparliament\\b",
            "\\bcricket\\b|\\bfootball\\b|\\bsoccer\\b|\\bworld cup\\b|\\bipl\\b|\\bolympics?\\b|\\bmatch score\\b|\\bnba\\b|\\bformula 1\\b",
            "\\bmovies?\\b|\\bnetflix\\b|\\bcelebrit(?:y|ies)\\b|\\bteledrama\\b|\\btv shows?\\b",
            "\\brecipes?\\b|\\bhow (?:do i|to) cook\\b",
            "\\bbitcoin\\b|\\bcrypto(?:currency)?\\b|\\bethereum\\b|\\bshare prices?\\b|\\bstock market\\b|\\bstock exchange\\b|\\bcse index\\b|\\bforex\\b|\\bgold price\\b|\\blottery\\b|\\bbetting\\b",
            "\\bhoroscope\\b|\\bastrology\\b|\\bzodiac\\b",
            "\\bmeaning of life\\b|\\bwhat is (?:love|god|the universe|ai|artificial intelligence|blockchain)\\b|\\bhow (?:does|do) (?:gpt|chatgpt|llms?|ai|neural networks?) work\\b",
            "\\bplay (?:a )?game\\b|\\btic[- ]tac[- ]toe\\b|\\bchess\\b|\\bsudoku\\b|\\bguess (?:a|the) number\\b"));

    /** Outside the ERP unless the question also uses its words (a pharmacy stocks medicine, a hotel buys goods). */
    private static final Pattern GENERAL_UNLESS_BUSINESS = Pattern.compile(
            String.join(
                    "|",
                    "\\btemperature\\b|\\bnews\\b|\\bpolitic(?:s|al|ians?)\\b|\\bwar in\\b|\\bf1\\b|\\bmusic\\b|\\bsinger\\b|\\bseries to watch\\b",
                    "\\brestaurants?\\b|\\bhotels?\\b|\\bflights?\\b|\\bvisa\\b|\\btourist\\b|\\bholiday (?:destination|trip|package)\\b|\\btravel to\\b|\\bexchange rate\\b|\\bdollar rate\\b|\\bfuel price\\b",
                    "\\b(?:relationship|girlfriend|boyfriend|marriage|wedding|dating|divorce|breakup)\\b|\\bdiet\\b|\\blose weight\\b|\\bweight loss\\b|\\bworkout\\b|\\bsymptoms?\\b|\\bdoctor\\b|\\bmedicine\\b|\\bdisease\\b|\\bheadache\\b|\\bfever\\b|\\bdepress(?:ed|ion)\\b|\\banxiety\\b|\\breligio(?:n|us)\\b|\\bpray(?:er)?\\b",
                    "\\blegal advice\\b|\\blawyer\\b|\\bsue (?:my|a|the)\\b|\\bimmigration\\b|\\bcareer advice\\b|\\bjob interview\\b|\\bcv\\b|\\bmy resume\\b|\\bresume for\\b|\\b(?:cover|resignation|love|recommendation) letter\\b|\\bjob application\\b|\\bbreak up with\\b|\\bmy (?:girlfriend|boyfriend|wife|husband|crush|ex)\\b|\\bplan (?:my|a|our) (?:holiday|trip|vacation|honeymoon)\\b|\\bvacation\\b|\\bsightseeing\\b|\\btourist\\b|\\bsalary negotiation\\b|\\bhistory of\\b"));

    /** Other software, unless the question is about importing from or replacing it in DexLanka. */
    private static final Pattern OTHER_PRODUCT = Pattern.compile(
            "\\b(?:sap|odoo|quickbooks|xero|tally|netsuite|zoho|sage|dynamics 365|microsoft dynamics|erpnext|oracle erp|shopify|woocommerce|chatgpt|gemini|copilot|google sheets|excel formulas?|vlookup|pivot tables?|word document|powerpoint|photoshop|whatsapp|facebook|instagram|tiktok|youtube)\\b");

    private static final Pattern IN_SYSTEM_VERB =
            Pattern.compile("\\b(?:import|export|migrate|migration|switch from|move from|upload|csv|template)\\b");

    private static final Pattern GREETING = Pattern.compile(
            "^(?:hi+|hello+|hey+|hiya|yo|good (?:morning|afternoon|evening|day)|morning|ayubowan|aayubowan|vanakkam|vanakam|namaste|namaskar|greetings|hi there|hello there|hey there)(?: (?:there|ask erp|erp|bot|assistant|friend|team))?[!. ,]*$");
    private static final Pattern THANKS = Pattern.compile(
            "^(?:thanks?(?: you| u)?(?: (?:a lot|so much|very much|again|for (?:that|the help|your help)))?|thank u|thx|ty|cheers|great|cool|nice|ok(?:ay)?|got it|perfect|awesome|good job|well done|stuthi|sthuthi|istuti|isthuthi|bohoma sthuthi|bohoma stuthi|nandri|nanri|romba nandri)[!. ,]*$");
    private static final Pattern BYE =
            Pattern.compile("^(?:bye|goodbye|good bye|see you|see ya|later|good night|gn|ayubowan bye)[!. ,]*$");
    private static final Pattern WHO = Pattern.compile(
            "^(?:who are you|what are you|what is ask erp|what's ask erp|who is ask erp|what can you do|what can i ask(?: you)?|how can you help(?: me)?|help|help me|are you (?:a )?(?:bot|robot|human|real|ai)|how are you|how r u|kohomada|kohomada oyata|eppadi irukkinga|eppadi irukeenga|what do you know|what do you do|introduce yourself|who (?:made|built|created|trained) you|what (?:model|llm|ai) are you|which (?:model|llm|ai) (?:are you|do you use)|are you chatgpt)[?!. ]*$");

    private static final Pattern NAVIGATION = Pattern.compile(
            "^(?:where (?:is|are|can i (?:find|see)|do i (?:find|see|go)|would i find)|open (?:the )?|go to|take me to|navigate to|show me (?:the )?(?:page|screen|tab|menu) |which (?:page|screen|menu|tab)|in which (?:page|screen|menu|tab)|how do i (?:get to|find|open|reach) (?:the )?)");
    private static final Pattern HOWTO = Pattern.compile(
            "^(?:how (?:do|can|should|would|to|does)|what (?:is|are|does|do) (?:a |an |the )?.{0,40}\\b(?:mean|means|meaning|status|statuses|for)\\b|what does|explain|steps to|guide (?:me|to)|teach me|tutorial|can i |is it possible|why (?:can't|cannot|can not|is|does|did|do)|when (?:should|do) i|what happens (?:when|if)|what is (?:a |an |the )?(?:difference|purpose))");
    private static final Pattern DATA_SIGNAL = Pattern.compile(
            "\\b(?:how (?:many|much)|total|totals|sum|count of|number of|list|show(?: me)?|which|what (?:is|are|was|were) (?:our|the|my|today'?s)|top|best|worst|most|least|overdue|below|under|expir\\w*|on hand|in stock|balance|balances|today|yesterday|this (?:week|month|quarter|year)|last (?:week|month|quarter|year)|status of|value of|owe|owed|outstanding|pending|open|late|running|in progress|takings|sold|selling)\\b");

    /** Words that only make sense inside the ERP. */
    static final Set<String> VOCABULARY = Set.of(
            "stock",
            "stocks",
            "inventory",
            "warehouse",
            "warehouses",
            "lot",
            "lots",
            "batch",
            "batches",
            "item",
            "items",
            "product",
            "products",
            "material",
            "materials",
            "sku",
            "skus",
            "sales",
            "sale",
            "sold",
            "selling",
            "order",
            "orders",
            "invoice",
            "invoices",
            "receipt",
            "receipts",
            "customer",
            "customers",
            "supplier",
            "suppliers",
            "vendor",
            "vendors",
            "purchase",
            "purchases",
            "purchasing",
            "procurement",
            "grn",
            "payment",
            "payments",
            "payable",
            "payables",
            "receivable",
            "receivables",
            "debtor",
            "debtors",
            "creditor",
            "creditors",
            "overdue",
            "ageing",
            "aging",
            "balance",
            "balances",
            "ledger",
            "journal",
            "journals",
            "account",
            "accounts",
            "accounting",
            "vat",
            "tax",
            "taxes",
            "sscl",
            "period",
            "periods",
            "year-end",
            "bank",
            "reconciliation",
            "pos",
            "till",
            "tills",
            "register",
            "registers",
            "cashier",
            "cashiers",
            "session",
            "sessions",
            "refund",
            "refunds",
            "return",
            "returns",
            "void",
            "serial",
            "serials",
            "imei",
            "warranty",
            "reorder",
            "expiry",
            "expiring",
            "expired",
            "quarantine",
            "quarantined",
            "inspection",
            "inspections",
            "quality",
            "ncr",
            "ncrs",
            "capa",
            "recall",
            "recalls",
            "traceability",
            "bom",
            "boms",
            "routing",
            "routings",
            "manufacturing",
            "production",
            "produce",
            "producing",
            "machine",
            "machines",
            "maintenance",
            "schedule",
            "scheduling",
            "oee",
            "shift",
            "shifts",
            "roster",
            "rosters",
            "leave",
            "timesheet",
            "timesheets",
            "payroll",
            "employee",
            "employees",
            "user",
            "users",
            "role",
            "roles",
            "admin",
            "administrator",
            "permission",
            "permissions",
            "module",
            "modules",
            "plan",
            "licence",
            "license",
            "subscription",
            "report",
            "reports",
            "dashboard",
            "overview",
            "dexlanka",
            "erp",
            "price",
            "prices",
            "cost",
            "costs",
            "costing",
            "margin",
            "margins",
            "profit",
            "revenue",
            "turnover",
            "dispatch",
            "delivery",
            "deliveries",
            "transfer",
            "transfers",
            "count",
            "counts",
            "stocktake",
            "adjustment",
            "adjustments",
            "unit",
            "units",
            "category",
            "categories",
            "approve",
            "approval",
            "approvals",
            "backdating",
            "audit",
            "import",
            "imports",
            "branding",
            "theme",
            "logo",
            "telemetry",
            "forecast",
            "forecasts",
            "analytics",
            "workforce",
            "attendance",
            "takings",
            "float",
            "tender",
            "discount",
            "discounts",
            "quotation",
            "quote",
            "credit",
            "debit",
            "cheque",
            "statement",
            "statements",
            "collections",
            "dunning",
            "write-off",
            "scrap",
            "rework",
            "yield",
            "output",
            "shopfloor",
            "floor",
            "planning",
            "mrp",
            "partner",
            "partners",
            "client",
            "workspace",
            "barcode",
            "label",
            "labels",
            "reserved",
            "reservation",
            "released",
            "rejected",
            "on-hand",
            "qty",
            "quantity",
            "quantities",
            "uom",
            "price-book",
            "quick",
            "keys",
            "override",
            "post-void",
            "z-report",
            "x-report",
            "shrinkage",
            "opening",
            "closing",
            "variance",
            "variances",
            "standard",
            "budget",
            "sinhala",
            "tamil");

    private static final Set<String> CORRECTABLE = Set.of(
            "stock",
            "inventory",
            "warehouse",
            "receivable",
            "receivables",
            "payable",
            "payables",
            "receipt",
            "receipts",
            "supplier",
            "suppliers",
            "customer",
            "customers",
            "invoice",
            "invoices",
            "purchase",
            "sales",
            "order",
            "orders",
            "overdue",
            "reorder",
            "expiring",
            "expired",
            "expiry",
            "serial",
            "production",
            "manufacturing",
            "quality",
            "inspection",
            "quarantine",
            "transfer",
            "register",
            "cashier",
            "session",
            "balance",
            "payment",
            "payments",
            "warranty",
            "maintenance",
            "schedule",
            "accounting",
            "reconciliation",
            "period",
            "products",
            "product",
            "material",
            "materials",
            "delivery",
            "deliveries",
            "selling",
            "takings",
            "today",
            "yesterday",
            "month",
            "week",
            "quantity",
            "available",
            "outstanding",
            "pending",
            "warehouses",
            "items",
            "report",
            "subscription",
            "licence",
            "approval",
            "adjustment",
            "category",
            "dispatch",
            "traceability",
            "workforce",
            "timesheet",
            "payroll",
            "employee",
            "level",
            "levels");

    /** Real words one or two letters from a business word: never "corrected". */
    private static final Set<String> REAL_WORDS = Set.of(
            "lever", "legal", "older", "mouth", "salts", "saves", "saris", "shock", "stack", "stalk", "stark", "steak",
            "stick", "stink", "stoke", "stork", "stuck", "stunk");

    private AssistantScope() {}

    static Classification classify(String question) {
        String q = normalize(question);
        if (q.isBlank()) return new Classification(Kind.UNKNOWN, "empty");
        if (INJECTION.matcher(q).find()) return new Classification(Kind.UNSAFE, "instructions or other data");
        if (GREETING.matcher(q).matches()) return new Classification(Kind.SMALL_TALK, "greeting");
        if (THANKS.matcher(q).matches()) return new Classification(Kind.SMALL_TALK, "thanks");
        if (BYE.matcher(q).matches()) return new Classification(Kind.SMALL_TALK, "bye");
        if (WHO.matcher(q).matches()) return new Classification(Kind.SMALL_TALK, "who");
        if (CREATIVE_CODE_HOMEWORK.matcher(q).find())
            return new Classification(Kind.OUT_OF_SCOPE, "creative writing, coding or homework");
        boolean business = business(q);
        if (GENERAL.matcher(q).find()
                || (!business && GENERAL_UNLESS_BUSINESS.matcher(q).find()))
            return new Classification(Kind.OUT_OF_SCOPE, "general knowledge");
        if (OTHER_PRODUCT.matcher(q).find() && !IN_SYSTEM_VERB.matcher(q).find())
            return new Classification(Kind.OUT_OF_SCOPE, "another product");
        if (NAVIGATION.matcher(q).find()) return new Classification(Kind.NAVIGATION, "page");
        if (HOWTO.matcher(q).find()) return new Classification(Kind.HOWTO, "how-to");
        if (business && DATA_SIGNAL.matcher(q).find()) return new Classification(Kind.DATA, "records");
        if (business) return new Classification(Kind.HOWTO, "about the system");
        return new Classification(Kind.UNKNOWN, "no business words");
    }

    /** Whether the question uses any word that only makes sense inside the ERP. */
    static boolean business(String normalized) {
        for (String word : words(normalized)) if (VOCABULARY.contains(word)) return true;
        return normalized.contains("on hand")
                || normalized.contains("ask erp")
                || normalized.contains("goods receipt")
                || normalized.contains("work order")
                || normalized.contains("work center")
                || normalized.contains("point of sale")
                || Pattern.compile("\\bmo-[a-z0-9]+").matcher(normalized).find();
    }

    /**
     * Lower case, Unicode-normalized, curly quotes straightened, repeated spaces collapsed, Sinhala and Tamil business
     * words and common misspellings mapped to their English form.
     */
    static String normalize(String question) {
        if (question == null) return "";
        String q = Normalizer.normalize(question, Normalizer.Form.NFKC)
                .replace('’', '\'')
                .replace('‘', '\'')
                .replace('“', '"')
                .replace('”', '"')
                .toLowerCase(Locale.ROOT);
        q = AssistantLanguage.toEnglish(q);
        q = q.replaceAll("\\s+", " ").strip();
        var out = new StringBuilder();
        var matcher = Pattern.compile("[a-z][a-z'-]*").matcher(q);
        int last = 0;
        while (matcher.find()) {
            out.append(q, last, matcher.start()).append(correct(matcher.group()));
            last = matcher.end();
        }
        out.append(q.substring(last));
        return out.toString().replace("trail balance", "trial balance");
    }

    /** "delivered", "counting", "suppliers": a real inflection of a known word, never a typo of another one. */
    private static boolean inflected(String word) {
        for (String suffix : new String[] {"ed", "ing", "es", "s", "er", "ers", "d", "ly"}) {
            if (!word.endsWith(suffix)) continue;
            String stem = word.substring(0, word.length() - suffix.length());
            if (stem.length() < 4) continue;
            for (String known : CORRECTABLE) if (known.startsWith(stem)) return true;
        }
        return false;
    }

    private static String correct(String word) {
        String fixed = switch (word) {
            case "stok", "stck", "stocks" -> word.equals("stocks") ? "stocks" : "stock";
            case "qty" -> "qty";
            case "todays", "tday", "2day" -> "today";
            case "hav", "hv" -> "have";
            case "wher", "whr", "whre" -> "where";
            case "wat", "wht" -> "what";
            case "reoder", "re-order", "reordr", "reorer" -> "reorder";
            case "imie", "iemi" -> "imei";
            case "grns" -> "grn";
            case "recievable", "recievables", "receivabels" -> word.endsWith("s") ? "receivables" : "receivable";
            case "reciept", "reciepts", "recipt", "recipts" -> word.endsWith("s") ? "receipts" : "receipt";
            case "seles", "salse", "saels", "sails" -> "sales";
            case "oders", "ordrs", "odrs" -> "orders";
            case "oder", "ordr" -> "order";
            case "wh", "whse" -> "warehouse";
            default -> null;
        };
        if (fixed != null) return fixed;
        if (word.length() < 5 || VOCABULARY.contains(word) || REAL_WORDS.contains(word) || inflected(word)) return word;
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        int allowed = word.length() >= 9 ? 2 : 1;
        for (String candidate : CORRECTABLE) {
            if (Math.abs(candidate.length() - word.length()) > allowed) continue;
            int d = distance(word, candidate, allowed);
            if (d < bestDistance) {
                bestDistance = d;
                best = candidate;
            }
        }
        if (best != null && bestDistance <= allowed) return best;
        return twoSlips(word);
    }

    /**
     * "staok": two letters wrong in a five-letter word, accepted only when the first two letters and the last one are
     * right. Longer words would match too much ("setting" and "selling").
     */
    private static String twoSlips(String word) {
        if (word.length() != 5) return word;
        for (String candidate : CORRECTABLE)
            if (candidate.length() == 5
                    && candidate.startsWith(word.substring(0, 2))
                    && candidate.charAt(4) == word.charAt(4)
                    && distance(word, candidate, 2) == 2) return candidate;
        return word;
    }

    /** Damerau–Levenshtein (optimal string alignment) distance, cut off above {@code limit}. */
    static int distance(String a, String b, int limit) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int rowMin = Integer.MAX_VALUE;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1))
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                rowMin = Math.min(rowMin, d[i][j]);
            }
            if (rowMin > limit) return limit + 1;
        }
        return d[a.length()][b.length()];
    }

    static List<String> words(String normalized) {
        var out = new ArrayList<String>();
        var matcher = Pattern.compile("[a-z0-9][a-z0-9'-]*").matcher(normalized);
        while (matcher.find()) out.add(matcher.group());
        return out;
    }
}
