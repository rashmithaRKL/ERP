package lk.dexlanka.erp.assistant;

import java.util.LinkedHashMap;
import java.util.Map;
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
            "\\b(?:mokakda|mokadda|mokada|kiyada|keeyada|kiyakda|thiyenawa|thiyenne|tiyenawa|thiyanawada|denna|pennanna|kohomada|kohenda|monawada|ithuru|thoga|wikunum|vikunum|vikinum|gabadawa|gabada|salli|badu|ganudenu|karanne|karanna|puluwan|ona|oney|ayubowan|sthuthi|stuthi|istuti)\\b");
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
        words.put("evvalavu", "how much");
        words.put("evlo", "how much");
        return words;
    }
}
