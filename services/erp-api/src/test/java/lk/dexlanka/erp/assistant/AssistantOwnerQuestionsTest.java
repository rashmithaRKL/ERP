package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lk.dexlanka.erp.assistant.AssistantIntents.Intent;
import lk.dexlanka.erp.assistant.AssistantIntents.Type;
import org.junit.jupiter.api.Test;

/**
 * V134: the owner questions in Sinhala, Singlish and English, without a database or a model: the language is detected,
 * at least three phrasings per question and language are read as the right question, the tap-to-ask examples read
 * back as their question, and the three template files carry the same keys and slots.
 */
class AssistantOwnerQuestionsTest {
    private static Intent intent(String question) {
        return AssistantIntents.detect(AssistantScope.normalize(question)).orElse(null);
    }

    private static Type type(String question) {
        var intent = intent(question);
        return intent == null ? null : intent.type();
    }

    /** Sinhala script, Singlish and English phrasings of every owner question. */
    static final Map<Type, List<List<String>>> PHRASINGS = Map.ofEntries(
            Map.entry(
                    Type.SALES_TOTAL,
                    List.of(
                            List.of("අද විකුණුම් කීයද?", "ඊයේ කොච්චර විකුණුවාද?", "අද කොච්චර විකුණුවාද?"),
                            List.of("ada sales keeyada?", "iye wikunuma kochchara?", "ada kochchara wikunuwada?"),
                            List.of("What are today's sales?", "How much did we sell yesterday?", "Sales today"))),
            Map.entry(
                    Type.POS_TAKINGS,
                    List.of(
                            List.of("අද රිසිට් කීයක්ද?", "ඊයේ බිල් කීයක් ගැහුවද?", "අද රිසිට්පත් කීයක් තියෙනවද?"),
                            List.of(
                                    "ada bill keeyak gahuwada?",
                                    "iye receipts kiyak?",
                                    "ada bills keeyak thiyenawada?"),
                            List.of(
                                    "How many receipts today?",
                                    "What are today's takings?",
                                    "Till takings yesterday"))),
            Map.entry(
                    Type.CASH_DIFFERENCE,
                    List.of(
                            List.of("අද සල්ලි වෙනසක් තියෙනවද?", "අද ලාච්චුවේ මුදල් අඩුද?", "ඊයේ කැෂ් වෙනස කීයද?"),
                            List.of("ada salli wenasak thiyenawada?", "iye cash aduda?", "ada lachchuwe salli adu da?"),
                            List.of(
                                    "What is today's cash difference?",
                                    "Was the till short yesterday?",
                                    "Any cash variance this week?"))),
            Map.entry(
                    Type.TOP_SELLING,
                    List.of(
                            List.of(
                                    "මේ සතියේ වැඩියෙන්ම විකුණුණු බඩු මොනවද?",
                                    "අද හොඳටම යන බඩු මොනවද?",
                                    "මේ මාසේ වැඩියෙන්ම විකුණපු කේක් මොනවද?"),
                            List.of(
                                    "me sathiye hondatama yana badu monawada?",
                                    "ada wadiyenma wikunapu badu?",
                                    "me masaye best sellers monawada?"),
                            List.of(
                                    "What are the top sellers this week?",
                                    "Best selling items today",
                                    "What sold the most this month?"))),
            Map.entry(
                    Type.BELOW_REORDER,
                    List.of(
                            List.of("අඩු වෙලා තියෙන බඩු මොනවද?", "තොගය අඩු බඩු මොනවද?", "ඉවර වෙන්න යන බඩු මොනවද?"),
                            List.of(
                                    "adu wela thiyena badu monawada?",
                                    "stock adu badu mokakda?",
                                    "iwara wenna yana badu monawada?"),
                            List.of("Which items are low in stock?", "What's running low?", "Products running out"))),
            Map.entry(
                    Type.EXPIRING_LOTS,
                    List.of(
                            List.of(
                                    "මේ සතියේ කල් ඉකුත් වන බඩු මොනවද?",
                                    "හෙට එක්ස්පයර් වෙන බඩු තියෙනවද?",
                                    "මේ සතියේ කල් ඉකුත් වෙන කේක් මොනවද?"),
                            List.of(
                                    "me sathiye expire wena badu monawada?",
                                    "heta expire wena badu thiyenawada?",
                                    "me sathiye kal iwara wena badu?"),
                            List.of(
                                    "What expires this week?",
                                    "Stock expiring tomorrow",
                                    "Any stock about to expire?"))),
            Map.entry(
                    Type.BAKE_PLAN,
                    List.of(
                            List.of(
                                    "හෙට මොනවද බේක් කරන්න ඕන?",
                                    "හෙටට බේක් කරන්න තියෙන්නේ මොනවද?",
                                    "හෙට හදන්න ඕන කෑම මොනවද?"),
                            List.of(
                                    "heta mokakda bake karanna one?",
                                    "hetata bake plan eka mokakda?",
                                    "heta mokakda hadanna ona?"),
                            List.of(
                                    "What do we bake tomorrow?",
                                    "Tomorrow's bake plan",
                                    "What should we make tomorrow?"))),
            Map.entry(
                    Type.CAKE_ORDERS_DUE,
                    List.of(
                            List.of(
                                    "මේ සතියේ කේක් ඇණවුම් මොනවද?",
                                    "හෙට දෙන්න තියෙන කේක් ඕඩර් කීයද?",
                                    "අද කේක් ඕඩර් තියෙනවද?"),
                            List.of(
                                    "me sathiye cake orders monawada?",
                                    "heta cake order keeyak thiyenawada?",
                                    "ada ganna thiyena cake monawada?"),
                            List.of(
                                    "Which cake orders are due this week?",
                                    "Cake pickups tomorrow",
                                    "Any custom cakes due today?"))),
            Map.entry(
                    Type.WASTE,
                    List.of(
                            List.of(
                                    "මේ සතියේ නාස්තිය කීයද?",
                                    "ඊයේ නාස්ති වුණේ කොච්චරද?",
                                    "මේ සතියේ අපතේ ගිය බඩු මොනවද?"),
                            List.of(
                                    "me sathiye nasthiya kochchara?",
                                    "iye nasthi wechcha badu monawada?",
                                    "me sathiye apathe giya salli keeyada?"),
                            List.of(
                                    "How much did we waste this week?",
                                    "Waste last week",
                                    "What was thrown away yesterday?"))),
            Map.entry(
                    Type.MARGIN_ALERTS,
                    List.of(
                            List.of(
                                    "ලාභ ආන්තිකය අඩු බඩු මොනවද?",
                                    "මාජින් අඩු වෙච්ච කේක් මොනවද?",
                                    "ලාභය අඩු නිෂ්පාදන මොනවද?"),
                            List.of(
                                    "margin adu badu monawada?",
                                    "labha adu wela thiyena badu?",
                                    "margin alerts thiyenawada?"),
                            List.of(
                                    "Any margin alerts?",
                                    "Which products are below their margin target?",
                                    "Low margin items"))),
            Map.entry(
                    Type.PAYMENTS_TO_VERIFY,
                    List.of(
                            List.of(
                                    "තහවුරු කළ යුතු ගෙවීම් මොනවද?",
                                    "බැංකු මාරු තහවුරු කරන්න තියෙනවද?",
                                    "තහවුරු නොකළ ගෙවීම් කීයද?"),
                            List.of(
                                    "thahawuru karanna thiyena gewim monawada?",
                                    "bank transfer pending keeyak thiyenawada?",
                                    "gewim check karanna thiyenawada?"),
                            List.of(
                                    "Which payments need verifying?",
                                    "Pending bank transfers",
                                    "Any deposits waiting for confirmation?"))),
            Map.entry(
                    Type.BRANCH_COMPARISON,
                    List.of(
                            List.of("මේ සතියේ ශාඛා සංසන්දනය කරන්න", "හොඳම ශාඛාව මොකක්ද?", "ශාඛා අනුව අද විකුණුම්"),
                            List.of(
                                    "me sathiye shakha compare karanna",
                                    "hodama shakha eka mokakda?",
                                    "shakha wala sales keeyada?"),
                            List.of(
                                    "Compare the branches this week",
                                    "Which branch sold the most?",
                                    "Sales by branch last week"))),
            Map.entry(
                    Type.WHOLESALE_CREDIT,
                    List.of(
                            List.of(
                                    "තොග ගනුදෙනුකරුවන්ගෙන් ලැබිය යුතු ණය කීයද?",
                                    "හෝල්සේල් ණය කීයද?",
                                    "තොග වෙළඳ ණය කල් ඉකුත් වෙලාද?"),
                            List.of(
                                    "wholesale naya kochchara thiyenawada?",
                                    "holsale credit keeyada?",
                                    "wholesale customersla ganna thiyena salli keeyada?"),
                            List.of(
                                    "How much wholesale credit is due?",
                                    "Which wholesale customers are overdue?",
                                    "Wholesale balances outstanding"))));

    @Test
    void detectsTheLanguageOfTheQuestion() {
        for (var entry : PHRASINGS.entrySet()) {
            for (String q : entry.getValue().get(0))
                assertThat(AssistantLanguage.detect(q)).as(q).isEqualTo(AssistantLanguage.SINHALA);
            for (String q : entry.getValue().get(1))
                assertThat(AssistantLanguage.detect(q)).as(q).isEqualTo(AssistantLanguage.SINGLISH);
            for (String q : entry.getValue().get(2))
                assertThat(AssistantLanguage.detect(q)).as(q).isEqualTo(AssistantLanguage.ENGLISH);
        }
        assertThat(AssistantLanguage.detect("இன்று விற்பனை எவ்வளவு?")).isEqualTo(AssistantLanguage.TAMIL);
        assertThat(AssistantLanguage.SINHALA.code).isEqualTo("si");
        assertThat(AssistantLanguage.SINGLISH.code).isEqualTo("si-Latn");
        assertThat(AssistantLanguage.SINGLISH.instruction()).contains("Latin letters");
        assertThat(AssistantLanguage.SINHALA.instruction()).contains("Sinhala script");
    }

    @Test
    void readsAtLeastThreePhrasingsPerQuestionInEachLanguage() {
        assertThat(PHRASINGS).hasSize(13);
        for (var entry : PHRASINGS.entrySet())
            for (var language : entry.getValue()) {
                assertThat(language).hasSizeGreaterThanOrEqualTo(3);
                for (String q : language) {
                    assertThat(type(q)).as(q).isEqualTo(entry.getKey());
                    assertThat(AssistantScope.classify(q).kind())
                            .as(q)
                            .isNotIn(
                                    AssistantScope.Kind.OUT_OF_SCOPE,
                                    AssistantScope.Kind.UNSAFE,
                                    AssistantScope.Kind.SMALL_TALK);
                }
            }
    }

    @Test
    void readsThePeriodOrTheDaysAheadInEveryLanguage() {
        var today = LocalDate.of(2026, 12, 27);
        assertThat(intent("ada sales keeyada?").period(today).from()).isEqualTo(today);
        assertThat(intent("ඊයේ කොච්චර විකුණුවාද?").period(today).from()).isEqualTo(today.minusDays(1));
        assertThat(intent("iye cash aduda?").period(today).to()).isEqualTo(today.minusDays(1));
        assertThat(intent("What is today's cash difference?").period(today).from())
                .isEqualTo(today);
        assertThat(intent("me sathiye nasthiya kochchara?").period(today).from())
                .isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(intent("Waste").period(today).from())
                .as("waste defaults to the last 7 days")
                .isEqualTo(today.minusDays(6));
        assertThat(intent("මේ සතියේ කල් ඉකුත් වන බඩු මොනවද?").periodPhrase()).isEqualTo("this week");
        assertThat(intent("heta expire wena badu thiyenawada?").periodPhrase()).isEqualTo("tomorrow");
        assertThat(intent("heta cake order keeyak thiyenawada?").periodPhrase()).isEqualTo("tomorrow");
        assertThat(intent("Which cake orders are due this week?").periodPhrase())
                .isEqualTo("this week");
        assertThat(intent("What do we bake tomorrow?").periodPhrase()).isNull();
        assertThat(AssistantPhrases.Window.of("tomorrow", AssistantPhrases.Window.WEEK)
                        .end(today))
                .isEqualTo(today.plusDays(1));
        assertThat(AssistantPhrases.Window.of(null, AssistantPhrases.Window.WEEK)
                        .end(today))
                .isEqualTo(today.plusDays(7));
    }

    @Test
    void leavesHowToQuestionsAndOtherQuestionsAlone() {
        for (String q : List.of(
                "cake eka hadanne kohomada?",
                "How do I record waste?",
                "How do I verify a bank transfer?",
                "What does over and short mean when closing a till?",
                "What is the difference between on hand and available stock?",
                "How do I open a branch?")) assertThat(type(q)).as(q).isNull();
        // English questions of the earlier intents keep their reading.
        assertThat(type("Which supplier bills are unpaid?")).isEqualTo(Type.OVERDUE_PAYABLES);
        assertThat(type("How much did the tills take this week?")).isEqualTo(Type.POS_TAKINGS);
        assertThat(type("Till takings over the past week")).isEqualTo(Type.POS_TAKINGS);
        assertThat(type("What's the stock of finished goods?")).isEqualTo(Type.STOCK_ON_HAND);
        assertThat(type("mage stock keeyada?")).isEqualTo(Type.STOCK_ON_HAND);
        assertThat(type("Which customers are overdue?")).isEqualTo(Type.OVERDUE_RECEIVABLES);
        assertThat(type("Show cash flow this month")).isNotEqualTo(Type.CASH_DIFFERENCE);
        // "Pending payments" alone may be supplier payments; baked goods sales are sales, not the bake plan.
        assertThat(type("Which payments are pending?")).isNotEqualTo(Type.PAYMENTS_TO_VERIFY);
        assertThat(type("What were baked goods sales this week?")).isNotEqualTo(Type.BAKE_PLAN);
    }

    @Test
    void followUpsMoveTheOwnerQuestionsToAnotherDay() {
        assertThat(AssistantIntents.followUp("and yesterday?", "Cash difference for today", List.of()))
                .contains("Cash difference for yesterday");
        assertThat(AssistantIntents.followUp("and tomorrow?", "Cake orders due this week", List.of()))
                .contains("Cake orders due tomorrow");
        assertThat(AssistantIntents.followUp("and last week?", "Waste", List.of()))
                .contains("Waste for last week");
        for (var type : List.of(
                Type.CASH_DIFFERENCE,
                Type.BAKE_PLAN,
                Type.CAKE_ORDERS_DUE,
                Type.WASTE,
                Type.MARGIN_ALERTS,
                Type.PAYMENTS_TO_VERIFY,
                Type.BRANCH_COMPARISON,
                Type.WHOLESALE_CREDIT)) {
            String canonical = Intent.of(type).canonical();
            assertThat(type(canonical)).as(canonical).isEqualTo(type);
        }
    }

    @Test
    void everyExampleChipReadsBackAsItsQuestion() {
        var expected = Map.ofEntries(
                Map.entry("example.sales_today", Type.SALES_TOTAL),
                Map.entry("example.sales_yesterday", Type.SALES_TOTAL),
                Map.entry("example.cash", Type.CASH_DIFFERENCE),
                Map.entry("example.top", Type.TOP_SELLING),
                Map.entry("example.low", Type.BELOW_REORDER),
                Map.entry("example.expiring", Type.EXPIRING_LOTS),
                Map.entry("example.bake", Type.BAKE_PLAN),
                Map.entry("example.cakes", Type.CAKE_ORDERS_DUE),
                Map.entry("example.waste", Type.WASTE),
                Map.entry("example.margin", Type.MARGIN_ALERTS),
                Map.entry("example.verify", Type.PAYMENTS_TO_VERIFY),
                Map.entry("example.branches", Type.BRANCH_COMPARISON),
                Map.entry("example.wholesale", Type.WHOLESALE_CREDIT));
        for (var language : List.of(AssistantLanguage.ENGLISH, AssistantLanguage.SINHALA, AssistantLanguage.SINGLISH)) {
            var p = AssistantPhrases.of(language);
            for (var e : expected.entrySet()) {
                String q = p.t(e.getKey());
                assertThat(type(q)).as(language + " " + q).isEqualTo(e.getValue());
                assertThat(AssistantLanguage.detect(q)).as(q).isEqualTo(language);
            }
        }
    }

    // ------------------------------------------------------------------ templates

    private static final Pattern SLOT = Pattern.compile("\\{([a-z_]+)}");

    private static Set<String> slots(String template) {
        var out = new TreeSet<String>();
        var m = SLOT.matcher(template);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    @Test
    void theThreeTemplateFilesCarryTheSameKeysAndSlots() {
        var english = AssistantPhrases.file("en");
        assertThat(english.stringPropertyNames()).hasSizeGreaterThan(150);
        for (String tag : List.of("si", "si-Latn")) {
            var file = AssistantPhrases.file(tag);
            assertThat(file.stringPropertyNames()).as(tag).isEqualTo(english.stringPropertyNames());
            for (String key : english.stringPropertyNames())
                assertThat(slots(file.getProperty(key))).as(tag + " " + key).isEqualTo(slots(english.getProperty(key)));
        }
        // UTF-8: the Sinhala file keeps its script, the joiner of "ප්‍ර" included.
        assertThat(AssistantPhrases.file("si").getProperty("language.label")).isEqualTo("සිංහල");
        assertThat(AssistantPhrases.file("si").getProperty("notice.english")).contains("ප්\u200dර");
        assertThat(AssistantPhrases.of(AssistantLanguage.TAMIL).english()).isTrue();
    }

    @Test
    void fillsSlotsAndWritesRupeesTheShopWay() {
        assertThat(AssistantPhrases.money("LKR", 12450)).isEqualTo("Rs. 12,450");
        assertThat(AssistantPhrases.money("LKR", "12450.5")).isEqualTo("Rs. 12,450.50");
        assertThat(AssistantPhrases.money("", "-1200.00")).isEqualTo("-Rs. 1,200");
        assertThat(AssistantPhrases.money("USD", 10)).isEqualTo("USD 10");
        var si = AssistantPhrases.of(AssistantLanguage.SINHALA);
        assertThat(si.t("cash.short", "amount", "Rs. 200")).isEqualTo("Rs. 200 ක් අඩුයි");
        assertThatThrownBy(() -> si.t("cash.short")).hasMessageContaining("amount");
        assertThatThrownBy(() -> si.t("no.such.key")).hasMessageContaining("no.such.key");
        var today = LocalDate.of(2026, 12, 27);
        assertThat(si.period(ReportPeriod.parse("this week", today), today))
                .isEqualTo("මේ සතිය (2026-12-21 සිට 2026-12-27 දක්වා)");
        assertThat(AssistantPhrases.of(AssistantLanguage.SINGLISH)
                        .during(ReportPeriod.parse("yesterday", today), today))
                .isEqualTo("iye");
    }

    @Test
    void theNumberCheckStillHoldsForSinhalaAnswers() {
        var si = AssistantPhrases.of(AssistantLanguage.SINHALA);
        String draft = si.t(
                "sales.pos",
                "period",
                si.t("period.today"),
                "amount",
                AssistantPhrases.money("LKR", 12450),
                "receipts",
                "37");
        assertThat(draft)
                .isEqualTo("අද කවුන්ටර විකුණුම්: රිසිට්පත් 37 කින් Rs. 12,450 (බදු රහිතව, ආපසු ලැබීම් අඩු කර).");
        // A model's wording that keeps the figures passes; one that invents or rounds a figure fails.
        assertThat(NumberCheck.supported("අද විකුණුම් Rs. 12,450 යි, රිසිට්පත් 37 යි.", draft, "අද විකුණුම් කීයද?"))
                .isTrue();
        assertThat(NumberCheck.supported("අද විකුණුම් Rs. 12,500 පමණ යි.", draft, "අද විකුණුම් කීයද?"))
                .isFalse();
        assertThat(NumberCheck.supported("ada sales Rs. 12,450, receipts 38.", draft, "ada sales keeyada?"))
                .isFalse();
        assertThat(NumberCheck.supported("අද Rs. 12,450.00 යි.", "LKR 12,450.00", null))
                .isTrue();
    }
}
