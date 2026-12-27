package lk.dexlanka.erp.assistant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The language a question is written in, and a small map of Sinhala and Tamil business words (native script and the
 * common romanised forms) to English so the deterministic passes understand them. V134: the owner questions
 * ({@link AssistantIntents}) are answered in the question's language from the templates of {@link AssistantPhrases}
 * (English, Sinhala script and Singlish); other answers are written in English unless a model that may see the
 * question can phrase them in the user's language.
 */
enum AssistantLanguage {
    ENGLISH("English", "en"),
    SINHALA("Sinhala", "si"),
    TAMIL("Tamil", "ta"),
    /** Sinhala typed in Latin letters. */
    SINGLISH("Sinhala", "si-Latn"),
    /** Tamil typed in Latin letters. */
    TANGLISH("Tamil", "ta-Latn");

    final String label;
    /** BCP 47 tag of the language (the web sets it as the answer's {@code lang}). */
    final String code;

    AssistantLanguage(String label, String code) {
        this.label = label;
        this.code = code;
    }

    /** How a model is told which language to write: Singlish and Tanglish in Latin letters, as the user wrote. */
    String instruction() {
        return switch (this) {
            case ENGLISH -> "English";
            case SINHALA, TAMIL -> label + " (in " + label + " script)";
            case SINGLISH -> "Sinhala written in Latin letters (Singlish), the way the user wrote";
            case TANGLISH -> "Tamil written in Latin letters (Tanglish), the way the user wrote";
        };
    }

    private static final Pattern SINGLISH_WORDS = Pattern.compile(
            "\\b(?:mokakda|mokadda|mokada|kiyada|keeyada|kiyakda|thiyenawa|thiyenne|tiyenawa|thiyanawada|thiyenawada|thiyena|denna|pennanna|kohomada|kohenda|monawada|ithuru|thoga|wikunum|vikunum|vikinum|wikunuma|wikunuwa|wikunuwada|wikununa|wikunune|wikunapu|vikunuwa|vikunuwada|gabadawa|gabadawe|gabadawata|gabada|salli|mudal|badu|ganudenu|karanne|karanna|puluwan|ona|oney|onee|ayubowan|sthuthi|stuthi|istuti|ada|adha|iye|iyee|heta|hetata|sathiye|sathiya|kochchara|kochcharada|kochchrada|keeyak|kiyak|kiiyak|wenasa|wenasak|venasa|aduwa|aduda|aduyi|adui|adu|wadiyi|wadiyenma|wadiyema|wediyenma|hondatama|hodatama|hodama|hondama|iwara|iwarai|iwarayi|nasthiya|nasthi|naasthi|nasthiyak|apathe|labha|laabha|gewim|gewum|gevim|geweem|gewima|thahawuru|tahawuru|thahavuru|shakha|shaka|naya|naye|nayata|anawum|anavum|hadanna|hadanne|lachchuwe|lachchuwa|eka|eke|ekak|wala|walin|deka)\\b");
    private static final Pattern TANGLISH_WORDS = Pattern.compile(
            "\\b(?:evvalavu|evlo|enna|ennaku|eppadi|irukku|irukka|kaattu|kattungal|virpanai|vitpanai|panam|kadan|kidangu|saamaan|saman|seyya|sollunga|vanakkam|vanakam|nandri|nanri|inniku|indru|netru)\\b");

    /** Native-script and romanised words, longest first, mapped to the English words the keyword passes look for. */
    private static final Map<String, String> WORDS = words();

    static AssistantLanguage detect(String question) {
        if (question == null) return ENGLISH;
        int sinhala = 0, tamil = 0, letters = 0;
        for (int i = 0; i < question.length(); i++) {
            char c = question.charAt(i);
            if (c >= '\u0D80' && c <= '\u0DFF') sinhala++;
            else if (c >= '\u0B80' && c <= '\u0BFF') tamil++;
            if (Character.isLetter(c)) letters++;
        }
        if (sinhala > 0 && sinhala >= tamil && sinhala * 4 >= letters) return SINHALA;
        if (tamil > 0 && tamil * 4 >= letters) return TAMIL;
        String lower = question.toLowerCase(java.util.Locale.ROOT);
        if (SINGLISH_WORDS.matcher(lower).find()) return SINGLISH;
        if (TANGLISH_WORDS.matcher(lower).find()) return TANGLISH;
        return ENGLISH;
    }

    /** Whether the user wrote in Sinhala or Tamil script (the answer needs a translating model or a note). */
    boolean nativeScript() {
        return this == SINHALA || this == TAMIL;
    }

    /** Romanised words for "is there", "do we have". */
    private static final Set<String> HAVE = Set.of(
            "thiyenawa",
            "thiyenawada",
            "thiyenne",
            "thiyenneda",
            "thiyanawa",
            "thiyanawada",
            "thiyanne",
            "tiyenawa",
            "tiyenawada",
            "tiyenne",
            "irukku",
            "irukka",
            "irukkuthu",
            "irukkirathu");

    /** Romanised words that are never English: any one of them says the sentence is Singlish or Tanglish. */
    private static final Set<String> ROMANISED = Set.of(
            "mage",
            "mata",
            "apita",
            "apage",
            "oyage",
            "gawa",
            "langa",
            "eke",
            "eka",
            "ekak",
            "wala",
            "denna",
            "pennanna",
            "balanna",
            "kiyanna",
            "monawada",
            "mokakda",
            "mokadda",
            "mokada",
            "kohomada",
            "badu",
            "thiyena",
            "tiyena",
            "enga",
            "engal",
            "namma",
            "kitta",
            "enakku",
            "ennaku",
            "engalukku",
            "enna",
            "sollu",
            "sollunga",
            "kaattu",
            "kattu",
            "kattungal",
            "kohe",
            "koheda",
            "enge",
            "engey",
            "saamaan");

    /** Words dropped from a romanised question before looking for an item name. */
    private static final Set<String> FILLERS = Set.of(
            "api",
            "ape",
            "oya",
            "mama",
            "ekata",
            "karunakara",
            "pls",
            "please",
            "kohe",
            "koheda",
            "enge",
            "engey",
            "kohomada",
            "monawada",
            "mokakda",
            "mokadda",
            "mokada",
            "enna",
            "sollu",
            "sollunga",
            "kaattu",
            "kattu",
            "kattungal",
            "denna",
            "pennanna",
            "balanna",
            "kiyanna",
            "mage",
            "mata",
            "apita",
            "apage",
            "oyage",
            "gawa",
            "langa",
            "eke",
            "eka",
            "ekak",
            "wala",
            "thiyena",
            "tiyena",
            "enga",
            "engal",
            "namma",
            "kitta",
            "enakku",
            "ennaku",
            "engalukku",
            "how",
            "much",
            "many");

    /** "karanne kohomada", "eppadi seyya": how to do something, not a question about the records. */
    private static final Set<String> HOW_TO_DO = Set.of(
            "karanne",
            "karanna",
            "karannam",
            "hadanne",
            "hadanna",
            "seyya",
            "seiya",
            "pannanum",
            "pannuvathu",
            "panrathu",
            "pannurathu");

    /** "where", which for stock means "in which warehouse". */
    private static final Set<String> WHERE = Set.of("kohe", "koheda", "enge", "engey");

    /** Goods in general: the question is about stock, not about an item of that name. ("Saman" is also a person.) */
    private static final Set<String> STOCK_WORDS =
            Set.of("stock", "stocks", "inventory", "badu", "saamaan", "available");

    /** Words that make a romanised question about something other than a quantity of stock. */
    private static final Pattern OTHER_SUBJECT = Pattern.compile(
            "\\b(?:sales?|sold|sell|selling|takings|invoices?|orders?|customers?|suppliers?|owe|overdue|payables?|receivables?|reorder|expir\\w*|serial|imei|production|reports?|prices?|costs?|value|worth|users?|profit|count|counts|transfer\\w*|adjust\\w*|vat|tax\\w*|sscl|discounts?|leave|salar\\w*|payroll|limit|credit)\\b");

    /**
     * A normalized Singlish or Tanglish question as plain English for the keyword passes, without its filler words:
     * "mage stock how much?" is "stock on hand", "pet resin how much thiyenne?" is "how much pet resin do we have".
     * Other questions come back unchanged; a "how do I do it" question comes back empty, because it asks no figures.
     */
    static String plainQuestion(String normalized) {
        String text = normalized.replaceAll("[?!.]+$", "").strip();
        var words = AssistantScope.words(text);
        boolean romanised = words.stream().anyMatch(w -> ROMANISED.contains(w) || HAVE.contains(w))
                || text.endsWith("how much")
                || text.endsWith("how many");
        if (!romanised) return normalized;
        if (words.stream().anyMatch(HOW_TO_DO::contains)) return "";
        boolean quantity = text.contains("how much")
                || text.contains("how many")
                || words.stream().anyMatch(HAVE::contains);
        var content = new ArrayList<>(words);
        content.removeIf(w -> FILLERS.contains(w) || HAVE.contains(w));
        boolean stock = content.stream().anyMatch(STOCK_WORDS::contains) || text.contains("on hand");
        if (!quantity && !stock) return normalized;
        String rest = String.join(" ", content);
        if (OTHER_SUBJECT.matcher(rest).find()) return (quantity ? "how much " : "") + rest;
        content.removeIf(STOCK_WORDS::contains);
        rest = String.join(" ", content).replaceAll("\\bon hand\\b", "").strip();
        String where = words.stream().anyMatch(WHERE::contains) ? " by warehouse" : "";
        return (rest.isEmpty() ? "stock on hand" : "how much " + rest + " do we have") + where;
    }

    /** Romanised words that stay in a normalized question (particles and verbs no English word reads as). */
    private static final Set<String> MARKERS = Set.of(
            "gahuwada",
            "gahuwa",
            "gahapu",
            "aawe",
            "awe",
            "aawa",
            "wela",
            "wena",
            "wenna",
            "wenawa",
            "yana",
            "giya",
            "thibba",
            "thibuna",
            "tibba",
            "una",
            "unada",
            "unna",
            "neda",
            "nadda",
            "nehe",
            "naththe",
            "ganna",
            "dunna",
            "danna",
            "ape",
            "api",
            "oya",
            "mama",
            "ona",
            "oney",
            "onee",
            "mokakda",
            "monawada",
            "kohomada");

    /**
     * Whether a normalized question still shows it was written in Singlish or in Sinhala or Tamil script: English rules
     * that would misread an English question ("bills" are supplier bills) apply only then.
     */
    static boolean romanisedOrNative(String normalized) {
        for (int i = 0; i < normalized.length(); i++)
            if (normalized.charAt(i) >= '\u0B80' && normalized.charAt(i) <= '\u0DFF') return true;
        return AssistantScope.words(normalized).stream()
                .anyMatch(
                        w -> ROMANISED.contains(w) || HAVE.contains(w) || HOW_TO_DO.contains(w) || MARKERS.contains(w));
    }

    private static final Pattern HOW = Pattern.compile("\\bhow\\b(?! much| many)");

    /** "cake eka hadanne kohomada": how to do something (a doing word and "how"), not a question about the records. */
    static boolean howToDo(String normalized) {
        var words = AssistantScope.words(normalized);
        return words.stream().anyMatch(HOW_TO_DO::contains)
                && (words.contains("kohomada")
                        || words.contains("eppadi")
                        || HOW.matcher(normalized).find());
    }

    static String toEnglish(String lower) {
        String out = lower;
        for (var entry : WORDS.entrySet()) {
            if (!out.contains(entry.getKey())) continue;
            out = entry.getKey().chars().allMatch(c -> c < 128)
                    ? out.replaceAll("\\b" + Pattern.quote(entry.getKey()) + "\\b", " " + entry.getValue() + " ")
                    : out.replace(entry.getKey(), " " + entry.getValue() + " ");
        }
        return out;
    }

    private static Map<String, String> words() {
        var words = new LinkedHashMap<String, String>();
        // V134 owner questions, Sinhala script: longer phrases before the words they contain ("තොග" is both
        // wholesale and stock, "වැඩියෙන්ම" is "most" and "වැඩියි" is "over"). Needs a native speaker's review.
        words.put("තොග ගනුදෙනුකරුවන්", "wholesale customers");
        words.put("තොග වෙළඳ", "wholesale");
        words.put("හෝල්සේල්", "wholesale");
        words.put("ගනුදෙනුකරුවන්", "customers");
        words.put("ණය සීමාව", "credit limit");
        words.put("මේ සතියේ", "this week");
        words.put("මෙම සතියේ", "this week");
        words.put("පසුගිය සතියේ", "last week");
        words.put("සතියේ", "week");
        words.put("හෙටට", "tomorrow");
        words.put("හෙට", "tomorrow");
        words.put("අද දවසේ", "today");
        words.put("විකුණුණේ", "sold");
        words.put("විකිණුණේ", "sold");
        words.put("විකුණුනු", "sold");
        words.put("විකුණුණු", "sold");
        words.put("විකුණපු", "sold");
        words.put("විකුණුවා", "sold");
        words.put("වැඩියෙන්ම", "most");
        words.put("හොඳටම යන", "best selling");
        words.put("හොඳම", "best");
        words.put("මුදල් වෙනස", "cash difference");
        words.put("සල්ලි වෙනස", "cash difference");
        words.put("මුදල්", "cash");
        words.put("සල්ලි", "cash");
        words.put("කෑෂ්", "cash");
        words.put("කැෂ්", "cash");
        words.put("ලාච්චුවේ", "drawer");
        words.put("ලාච්චුව", "drawer");
        words.put("වෙනසක්", "difference");
        words.put("වෙනස", "difference");
        words.put("අඩුවක්", "short");
        words.put("අඩුව", "short");
        words.put("වැඩියි", "over");
        words.put("බිල්පත්", "receipts");
        words.put("බිල්", "receipts");
        words.put("රිසිට්පත්", "receipts");
        words.put("රිසිට්", "receipts");
        words.put("ඉවර වෙන්න යන", "running out");
        words.put("ඉවර වෙමින්", "running out");
        words.put("ඉවරයි", "out of stock");
        words.put("කල් ඉකුත් වෙන", "expiring");
        words.put("කල් ඉකුත් වන", "expiring");
        words.put("කල් ඉකුත්", "expiring");
        words.put("එක්ස්පයර්", "expire");
        words.put("බේක්", "bake");
        words.put("පුළුස්සන්න", "bake");
        words.put("හදන්න", "make");
        words.put("කේක්", "cake");
        words.put("ඕඩර්", "orders");
        words.put("ඇණවුම්", "orders");
        words.put("ඇණවුම", "order");
        words.put("නාස්තිය", "waste");
        words.put("නාස්ති", "waste");
        words.put("අපතේ ගිය", "wasted");
        words.put("විසි කළ", "thrown away");
        words.put("ලාභ ආන්තිකය", "margin");
        words.put("මාජින්", "margin");
        words.put("තහවුරු කළ යුතු", "to verify");
        words.put("තහවුරු කරන්න", "verify");
        words.put("තහවුරු", "verify");
        words.put("බැංකු මාරු", "bank transfers");
        words.put("ගෙවීම්", "payments");
        words.put("ගෙවීම", "payment");
        words.put("ගෙවිය යුතු", "owe");
        words.put("ශාඛාවල", "branches");
        words.put("ශාඛාව", "branch");
        words.put("ශාඛා", "branches");
        words.put("සංසන්දනය", "compare");
        words.put("සසඳන්න", "compare");
        words.put("අඩුයි", "low");
        words.put("අඩු", "low");
        words.put("මොනවද", "what");
        words.put("කොච්චරද", "how much");
        words.put("කීයක්ද", "how many");
        words.put("තියෙනවද", "are there");
        words.put("ඕනේ", "need");
        words.put("ඕනෙ", "need");
        words.put("ඕන", "need");
        // V134 owner questions, Singlish (whole words). Not the words plainQuestion reads ("thiyenne", "badu",
        // "karanna", "hadanna", …): those stay as typed.
        words.put("me sathiye", "this week");
        words.put("me sathiya", "this week");
        words.put("mee sathiye", "this week");
        words.put("giya sathiye", "last week");
        words.put("giya sathiya", "last week");
        words.put("me masaye", "this month");
        words.put("me maase", "this month");
        words.put("giya masaye", "last month");
        words.put("hetata", "tomorrow");
        words.put("heta", "tomorrow");
        words.put("iyee", "yesterday");
        words.put("adha", "today");
        words.put("wikunuma", "sales");
        words.put("wikunuwada", "sold");
        words.put("wikunuwa", "sold");
        words.put("wikununa", "sold");
        words.put("wikunune", "sold");
        words.put("wikunapu", "sold");
        words.put("vikunuwada", "sold");
        words.put("vikunuwa", "sold");
        words.put("kochcharada", "how much");
        words.put("kochchrada", "how much");
        words.put("kochchara", "how much");
        words.put("keeyak", "how many");
        words.put("kiiyak", "how many");
        words.put("hondatama yana", "best selling");
        words.put("hodatama yana", "best selling");
        words.put("honda yana", "best selling");
        words.put("hodata yana", "best selling");
        words.put("wadiyenma", "most");
        words.put("wadiyema", "most");
        words.put("wediyenma", "most");
        words.put("hondatama", "best");
        words.put("hodatama", "best");
        words.put("wikunena", "selling");
        words.put("wikunana", "selling");
        words.put("hodama", "best");
        words.put("hondama", "best");
        words.put("salli wenasa", "cash difference");
        words.put("wenasak", "difference");
        words.put("wenasa", "difference");
        words.put("venasa", "difference");
        words.put("aduwak", "short");
        words.put("aduwa", "short");
        words.put("aduda", "short");
        words.put("aduyi", "low");
        words.put("adui", "low");
        words.put("adu", "low");
        words.put("wadiyi", "over");
        words.put("salli", "cash");
        words.put("mudal", "cash");
        words.put("lachchuwe", "drawer");
        words.put("lachchuwa", "drawer");
        words.put("kal iwara wenna yana", "expiring");
        words.put("kal iwara wena", "expiring");
        words.put("kal iwara wenawa", "expiring");
        words.put("iwara wenna yana", "running out");
        words.put("iwara wena", "running out");
        words.put("iwarayi", "out of stock");
        words.put("iwarai", "out of stock");
        words.put("iwara", "running out");
        words.put("kal ikuth", "expiring");
        words.put("expire wena", "expiring");
        words.put("expire wenna", "expiring");
        words.put("nasthiyak", "waste");
        words.put("nasthiya", "waste");
        words.put("naasthi", "waste");
        words.put("nasthi", "waste");
        words.put("apathe giya", "wasted");
        words.put("apathe", "wasted");
        words.put("visi karapu", "thrown away");
        words.put("laabha", "profit");
        words.put("labha", "profit");
        words.put("gewima", "payment");
        words.put("geweem", "payments");
        words.put("gewim", "payments");
        words.put("gewum", "payments");
        words.put("gevim", "payments");
        words.put("thahawuru", "verify");
        words.put("tahawuru", "verify");
        words.put("thahavuru", "verify");
        words.put("shakha", "branches");
        words.put("shaka", "branches");
        words.put("sansandanaya", "compare");
        words.put("holsale", "wholesale");
        words.put("wholsale", "wholesale");
        words.put("nayata", "credit");
        words.put("naye", "credit");
        words.put("naya", "credit");
        words.put("ganna thiyena", "to collect");
        words.put("anawum", "orders");
        words.put("anavum", "orders");
        // Sinhala script
        words.put("මේ මාසේ", "this month");
        words.put("මෙම මාසය", "this month");
        words.put("පසුගිය මාසය", "last month");
        words.put("මේ සතිය", "this week");
        words.put("විකුණුම්", "sales");
        words.put("විකිණුම්", "sales");
        words.put("ගබඩාවේ", "warehouse");
        words.put("ගබඩාව", "warehouse");
        words.put("ගබඩා", "warehouse");
        words.put("තොගය", "stock");
        words.put("තොග", "stock");
        words.put("ඉතිරි", "on hand");
        words.put("ඉන්වොයිසි", "invoices");
        words.put("ඉන්වොයිස්", "invoice");
        words.put("පාරිභෝගිකයින්", "customers");
        words.put("පාරිභෝගික", "customer");
        words.put("සැපයුම්කරුවන්", "suppliers");
        words.put("සැපයුම්කරු", "supplier");
        words.put("කීයද", "how much");
        words.put("කොපමණද", "how much");
        words.put("කීයක්", "how many");
        words.put("බඩු", "items");
        words.put("අයිතම", "items");
        words.put("ණය", "owe");
        words.put("ලාභය", "profit");
        words.put("ලාභ", "profit");
        words.put("අද", "today");
        words.put("ඊයේ", "yesterday");
        // Tamil script
        words.put("இந்த மாதம்", "this month");
        words.put("கடந்த மாதம்", "last month");
        words.put("இந்த வாரம்", "this week");
        words.put("விற்பனை", "sales");
        words.put("கிடங்கில்", "warehouse");
        words.put("கிடங்கு", "warehouse");
        words.put("இருப்பு", "stock");
        words.put("விலைப்பட்டியல்", "invoice");
        words.put("வாடிக்கையாளர்கள்", "customers");
        words.put("வாடிக்கையாளர்", "customer");
        words.put("சப்ளையர்", "supplier");
        words.put("வழங்குநர்", "supplier");
        words.put("எவ்வளவு", "how much");
        words.put("எத்தனை", "how many");
        words.put("பொருட்கள்", "items");
        words.put("கடன்", "owe");
        words.put("லாபம்", "profit");
        words.put("இன்று", "today");
        words.put("நேற்று", "yesterday");
        // Romanised Sinhala and Tamil
        words.put("wikunum", "sales");
        words.put("vikunum", "sales");
        words.put("vikinum", "sales");
        words.put("gabadawa", "warehouse");
        words.put("gabadawe", "warehouse");
        words.put("gabadawata", "warehouse");
        words.put("thoga", "stock");
        words.put("ithuru", "on hand");
        words.put("virpanai", "sales");
        words.put("vitpanai", "sales");
        words.put("kidangu", "warehouse");
        words.put("inniku", "today");
        words.put("indru", "today");
        words.put("netru", "yesterday");
        words.put("ada", "today");
        words.put("iye", "yesterday");
        words.put("keeyada", "how much");
        words.put("kiyada", "how much");
        words.put("kiyakda", "how much");
        words.put("kiyak", "how many");
        words.put("evvalavu", "how much");
        words.put("evlo", "how much");
        return words;
    }
}
