package lk.dexlanka.erp.tax;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The contract every {@link TaxRegime} keeps (checked when the application starts and by the adapters' tests): versions
 * have unique ids and strictly ascending effective dates; every code is well formed; a later version keeps every code
 * of the version before it with the same shape (kind, category, side, components, levy codes and withholding base) and
 * every rate it had, and only <i>appends</i> rates dated on or after its own effective date. So applying versions in
 * order only creates codes and appends rate versions; history is never rewritten.
 */
final class RegimeRules {
    private static final String CODE = "^[A-Z0-9][A-Z0-9_-]{0,19}$";
    private static final String VERSION = "^[A-Za-z0-9][A-Za-z0-9._-]{0,19}$";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private RegimeRules() {}

    /** Throws {@link IllegalStateException} naming the regime, version and code that break the contract. */
    static void validate(TaxRegime regime) {
        String r = regime.code();
        check(r != null && r.matches(CODE), "regime code " + r + " must match " + CODE);
        check(regime.rounding().matches("PER_LINE|PER_DOCUMENT"), r + ": rounding must be PER_LINE or PER_DOCUMENT");
        var versions = regime.versions();
        check(versions != null && !versions.isEmpty(), r + ": publish at least one version");
        var ids = new HashSet<String>();
        TaxRegime.Version previous = null;
        for (var v : versions) {
            String where = r + " " + v.id();
            check(v.id() != null && v.id().matches(VERSION), where + ": version id must match " + VERSION);
            check(ids.add(v.id()), where + ": duplicate version id");
            check(v.effectiveFrom() != null, where + ": effective date missing");
            check(v.title() != null && !v.title().isBlank(), where + ": title missing");
            check(
                    previous == null || v.effectiveFrom().isAfter(previous.effectiveFrom()),
                    where + ": versions must have strictly ascending effective dates");
            var codes = new HashMap<String, TaxRegime.TemplateCode>();
            int sales = 0, purchases = 0, exempt = 0;
            for (var c : v.codes()) {
                check(codes.put(c.code(), c) == null, where + ": duplicate code " + c.code());
                code(where, c);
                if (c.salesDefault()) sales++;
                if (c.purchaseDefault()) purchases++;
                if (c.exemptionCode()) exempt++;
            }
            check(sales <= 1 && purchases <= 1 && exempt <= 1, where + ": at most one default per kind of default");
            if (previous != null) {
                for (var old : previous.codes()) {
                    var now = codes.get(old.code());
                    check(now != null, where + ": code " + old.code() + " of the previous version is missing");
                    same(where, old, now, v.effectiveFrom());
                }
            }
            previous = v;
        }
    }

    private static void code(String where, TaxRegime.TemplateCode c) {
        String at = where + " " + c.code();
        check(c.code() != null && c.code().matches(CODE), at + ": code must match " + CODE);
        check(c.name() != null && !c.name().isBlank() && c.name().length() <= 120, at + ": name of 1-120 characters");
        check(c.appliesTo().matches("SALES|PURCHASES|BOTH"), at + ": appliesTo is SALES, PURCHASES or BOTH");
        check(c.kind().matches("STANDARD|ZERO_RATED|EXEMPT"), at + ": kind is STANDARD, ZERO_RATED or EXEMPT");
        check(c.category().matches("VAT|WHT"), at + ": category is VAT or WHT");
        boolean standard = c.kind().equals("STANDARD");
        check(standard == !c.components().isEmpty(), at + ": only standard codes have components");
        check(c.components().size() <= 9, at + ": at most nine components");
        if (c.category().equals("WHT")) {
            check(
                    standard
                            && c.appliesTo().equals("PURCHASES")
                            && c.components().size() == 1,
                    at + ": a withholding code is one standard component on purchases");
            check(
                    c.withholdingBase() != null && c.withholdingBase().matches("NET|GROSS"),
                    at + ": withholding base NET or GROSS");
            check(!c.salesDefault() && !c.purchaseDefault() && !c.exemptionCode(), at + ": never a document default");
        } else {
            check(c.withholdingBase() == null, at + ": only withholding codes have a withholding base");
        }
        check(!c.exemptionCode() || c.kind().equals("EXEMPT"), at + ": the exemption code must be exempt");
        for (int i = 0; i < c.components().size(); i++) {
            var k = c.components().get(i);
            String in = at + " component " + (i + 1);
            check(k.name() != null && !k.name().isBlank() && k.name().length() <= 80, in + ": name of 1-80 characters");
            check(i > 0 || !k.compound(), in + ": the first component cannot be compound");
            check(k.levyCode() == null || k.levyCode().matches(CODE), in + ": levy code must match " + CODE);
            check(
                    k.levyCode() == null
                            || (c.category().equals("VAT") && c.appliesTo().equals("SALES")),
                    in + ": levies belong to sales codes");
            check(!k.rates().isEmpty(), in + ": at least one rate");
            LocalDate last = null;
            for (var rate : k.rates()) {
                check(
                        rate.rate().signum() >= 0
                                && rate.rate().compareTo(HUNDRED) <= 0
                                && rate.rate().stripTrailingZeros().scale() <= 4,
                        in + ": rates are 0-100 % with up to four decimals");
                check(last == null || rate.effectiveFrom().isAfter(last), in + ": rates in ascending date order");
                last = rate.effectiveFrom();
            }
        }
    }

    /** A code kept from the previous version: same shape, every old rate kept, new rates on or after {@code from}. */
    private static void same(String where, TaxRegime.TemplateCode old, TaxRegime.TemplateCode now, LocalDate from) {
        String at = where + " " + now.code();
        check(
                old.kind().equals(now.kind())
                        && old.category().equals(now.category())
                        && old.appliesTo().equals(now.appliesTo())
                        && Objects.equals(old.withholdingBase(), now.withholdingBase())
                        && old.components().size() == now.components().size(),
                at + ": a later version keeps the code's kind, category, side, withholding base and components");
        for (int i = 0; i < old.components().size(); i++) {
            var a = old.components().get(i);
            var b = now.components().get(i);
            check(
                    a.name().equals(b.name())
                            && a.compound() == b.compound()
                            && Objects.equals(a.levyCode(), b.levyCode()),
                    at + " component " + (i + 1) + ": name, compound flag and levy code stay the same");
            Map<LocalDate, BigDecimal> rates = new HashMap<>();
            for (var rate : b.rates()) rates.put(rate.effectiveFrom(), rate.rate());
            LocalDate lastOld = null;
            for (var rate : a.rates()) {
                check(
                        rates.containsKey(rate.effectiveFrom())
                                && rates.get(rate.effectiveFrom()).compareTo(rate.rate()) == 0,
                        at + ": the rate from " + rate.effectiveFrom() + " must stay in later versions");
                lastOld = rate.effectiveFrom();
            }
            var oldDates = new HashSet<LocalDate>();
            for (var rate : a.rates()) oldDates.add(rate.effectiveFrom());
            for (var rate : b.rates())
                if (!oldDates.contains(rate.effectiveFrom()))
                    check(
                            !rate.effectiveFrom().isBefore(from)
                                    && (lastOld == null || rate.effectiveFrom().isAfter(lastOld)),
                            at + ": a new rate (" + rate.effectiveFrom() + ") must start on or after the version's"
                                    + " effective date and after the earlier rates");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException("Tax regime " + message);
    }

    /** The versions' ids in order (a convenience for callers). */
    static List<String> ids(TaxRegime regime) {
        return regime.versions().stream().map(TaxRegime.Version::id).toList();
    }
}
