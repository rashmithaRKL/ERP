package lk.dexlanka.erp.assistant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The language a question is written in, and a small map of Sinhala and Tamil business words (native script and the
 * common romanised forms) to English so the deterministic passes understand them. Answers are written in English
 * unless a model that may see the question can phrase them in the user's language.
 */
enum AssistantLanguage {
    ENGLISH("English"),
    SINHALA("Sinhala"),
    TAMIL("Tamil"),
    /** Sinhala typed in Latin letters. */
    SINGLISH("Sinhala"),
    /** Tamil typed in Latin letters. */
    TANGLISH("Tamil");

    final String label;

    AssistantLanguage(String label) {
        this.label = label;
    }

    private static final Pattern SINGLISH_WORDS = Pattern.compile(
            "\\b(?:mokakda|mokadda|mokada|kiyada|keeyada|kiyakda|thiyenawa|thiyenne|tiyenawa|thiyanawada|denna|pennanna|kohomada|kohenda|monawada|ithuru|thoga|wikunum|vikunum|vikinum|gabadawa|gabadawe|gabadawata|gabada|salli|badu|ganudenu|karanne|karanna|puluwan|ona|oney|ayubowan|sthuthi|stuthi|istuti)\\b");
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
