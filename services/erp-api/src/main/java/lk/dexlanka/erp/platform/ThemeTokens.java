package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.require;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * V110 (MB-3a) theme token catalogue, schema 1. A theme is a sparse JSON object: only tokens that differ from the
 * defaults are stored, so an empty object is today's look. Every value is a six-digit hex colour, an id from a fixed
 * list or an integer in a range; nothing a workspace enters ever reaches the browser as free CSS text (fonts are ids
 * the web maps to its own font stacks). The web mirrors these defaults in {@code features/branding/themeTokens.ts}.
 *
 * <pre>
 * { "colors": { "light": { "text": "#243047", ... }, "dark": { ... } },
 *   "fontBody": "DM_SANS", "fontHeading": "MANROPE", "fontScale": 100, "radius": 5,
 *   "density": "COMFORTABLE", "navigation": "DARK", "signInLayout": "SPLIT" }
 * </pre>
 */
public final class ThemeTokens {
    public static final int SCHEMA = 1;

    public static final List<String> COLORS = List.of(
            "background",
            "surface",
            "soft",
            "border",
            "text",
            "heading",
            "muted",
            "secondary",
            "focus",
            "success",
            "warning",
            "danger",
            "info",
            "sidebar",
            "sidebarText");

    static final Map<String, String> LIGHT = colors(
            "#f5f6f8", "#ffffff", "#f5f7fa", "#e9ecf1", "#243047", "#172235", "#647186", "#637085", "#d72638",
            "#2b7a5e", "#8a6729", "#aa4e58", "#4f6c96", "#111b2b", "#939eb0");
    static final Map<String, String> DARK = colors(
            "#101724", "#182233", "#1e2a3d", "#293448", "#d2dae7", "#edf1f8", "#8998b0", "#abb8ce", "#ff8a91",
            "#6db095", "#c99b52", "#d88a93", "#8ba3c6", "#111b2b", "#939eb0");

    public static final List<String> FONTS = List.of("DM_SANS", "MANROPE", "SYSTEM", "HUMANIST", "SERIF");
    public static final List<String> DENSITIES = List.of("COMPACT", "COMFORTABLE", "SPACIOUS");
    public static final List<String> NAVIGATION = List.of("DARK", "LIGHT");
    public static final List<String> SIGN_IN_LAYOUTS = List.of("SPLIT", "SPLIT_REVERSED", "CENTERED");
    static final int FONT_SCALE_MIN = 90, FONT_SCALE_MAX = 120, RADIUS_MIN = 0, RADIUS_MAX = 12;

    private static final Set<String> KEYS =
            Set.of("colors", "fontBody", "fontHeading", "fontScale", "radius", "density", "navigation", "signInLayout");

    /** Text needs 4.5:1 (WCAG 2.2 AA, 1.4.3); the focus ring and other non-text indicators 3:1 (1.4.11). */
    private record Pair(String foreground, String background, double minimum) {}

    private static final List<Pair> PAIRS = List.of(
            new Pair("text", "surface", 4.5),
            new Pair("text", "background", 4.5),
            new Pair("heading", "surface", 4.5),
            new Pair("muted", "surface", 4.5),
            new Pair("secondary", "surface", 4.5),
            new Pair("success", "surface", 4.5),
            new Pair("warning", "surface", 4.5),
            new Pair("danger", "surface", 4.5),
            new Pair("info", "surface", 4.5),
            new Pair("focus", "surface", 3),
            new Pair("sidebarText", "sidebar", 4.5));

    private ThemeTokens() {}

    public static Map<String, Object> defaults() {
        var colors = new LinkedHashMap<String, Object>();
        colors.put("light", LIGHT);
        colors.put("dark", DARK);
        var result = new LinkedHashMap<String, Object>();
        result.put("colors", colors);
        result.put("fontBody", "DM_SANS");
        result.put("fontHeading", "MANROPE");
        result.put("fontScale", 100);
        result.put("radius", 5);
        result.put("density", "COMFORTABLE");
        result.put("navigation", "DARK");
        result.put("signInLayout", "SPLIT");
        return result;
    }

    /**
     * Validates a submitted theme and returns its canonical sparse form: unknown keys, wrong types and values outside
     * the catalogue are refused (409), hex colours are lower-cased and every value equal to its default is dropped.
     */
    public static Map<String, Object> normalize(Map<String, ?> input) {
        require(input != null, "Send the theme tokens as an object");
        for (String key : input.keySet()) require(KEYS.contains(key), "Unknown theme token: " + safe(key));
        var defaults = defaults();
        var result = new TreeMap<String, Object>();
        Object colors = input.get("colors");
        if (colors != null) {
            require(colors instanceof Map<?, ?>, "Theme colors must be an object with light and dark colors");
            var modes = new TreeMap<String, Object>();
            for (var mode : ((Map<?, ?>) colors).entrySet()) {
                String name = String.valueOf(mode.getKey());
                require(name.equals("light") || name.equals("dark"), "Theme colors are light or dark: " + safe(name));
                if (mode.getValue() == null) continue;
                require(mode.getValue() instanceof Map<?, ?>, "The " + name + " colors must be an object");
                var base = name.equals("light") ? LIGHT : DARK;
                var chosen = new TreeMap<String, Object>();
                for (var color : ((Map<?, ?>) mode.getValue()).entrySet()) {
                    String token = String.valueOf(color.getKey());
                    require(COLORS.contains(token), "Unknown theme color: " + safe(token));
                    if (color.getValue() == null) continue;
                    require(
                            color.getValue() instanceof String hex && hex.matches("#[0-9a-fA-F]{6}"),
                            "Use a six-digit hex color such as #1a2b3c for " + name + " " + token);
                    String hex = ((String) color.getValue()).toLowerCase(Locale.ROOT);
                    if (!hex.equals(base.get(token))) chosen.put(token, hex);
                }
                if (!chosen.isEmpty()) modes.put(name, chosen);
            }
            if (!modes.isEmpty()) result.put("colors", modes);
        }
        choice(input, "fontBody", FONTS, defaults, result);
        choice(input, "fontHeading", FONTS, defaults, result);
        choice(input, "density", DENSITIES, defaults, result);
        choice(input, "navigation", NAVIGATION, defaults, result);
        choice(input, "signInLayout", SIGN_IN_LAYOUTS, defaults, result);
        number(input, "fontScale", FONT_SCALE_MIN, FONT_SCALE_MAX, defaults, result);
        number(input, "radius", RADIUS_MIN, RADIUS_MAX, defaults, result);
        return result;
    }

    /** The colours of one mode ({@code light} or {@code dark}) after applying the stored overrides to the defaults. */
    public static Map<String, String> colors(Map<String, ?> tokens, String mode) {
        var result = new LinkedHashMap<>(mode.equals("dark") ? DARK : LIGHT);
        if (tokens.get("colors") instanceof Map<?, ?> modes && modes.get(mode) instanceof Map<?, ?> chosen) {
            chosen.forEach((k, v) -> result.put(String.valueOf(k), String.valueOf(v)));
        }
        return result;
    }

    /**
     * WCAG contrast warnings for a normalized theme, in both modes. A warning never blocks the save (MB-3c's publish
     * step will); with the light navigation the sidebar uses the surface and secondary colours, checked above.
     */
    public static List<Map<String, Object>> contrastWarnings(Map<String, ?> tokens) {
        var warnings = new ArrayList<Map<String, Object>>();
        boolean darkNavigation = !"LIGHT".equals(tokens.get("navigation"));
        for (String mode : List.of("light", "dark")) {
            var colors = colors(tokens, mode);
            for (Pair pair : PAIRS) {
                if (pair.background().equals("sidebar") && !darkNavigation) continue;
                double ratio = contrast(colors.get(pair.foreground()), colors.get(pair.background()));
                if (ratio + 1e-9 < pair.minimum()) {
                    var warning = new LinkedHashMap<String, Object>();
                    warning.put("mode", mode);
                    warning.put("foreground", pair.foreground());
                    warning.put("background", pair.background());
                    warning.put("ratio", Math.floor(ratio * 100) / 100);
                    warning.put("minimum", pair.minimum());
                    warnings.add(warning);
                }
            }
        }
        return warnings;
    }

    /** One level of keys ({@code light.text}, {@code fontScale}) for the audit trail's before and after values. */
    static Map<String, Object> flat(Map<String, ?> tokens) {
        var result = new TreeMap<String, Object>();
        tokens.forEach((key, value) -> {
            if (value instanceof Map<?, ?> modes) {
                modes.forEach((mode, colors) ->
                        ((Map<?, ?>) colors).forEach((token, hex) -> result.put(mode + "." + token, hex)));
            } else {
                result.put(key, value);
            }
        });
        return result;
    }

    static double contrast(String a, String b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    static double luminance(String hex) {
        double[] linear = new double[3];
        for (int i = 0; i < 3; i++) {
            double channel = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            linear[i] = channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2];
    }

    private static void choice(
            Map<String, ?> input,
            String key,
            List<String> allowed,
            Map<String, Object> defaults,
            Map<String, Object> out) {
        Object value = input.get(key);
        if (value == null) return;
        require(
                value instanceof String s && allowed.contains(s),
                "Choose " + key + " from " + String.join(", ", allowed));
        if (!value.equals(defaults.get(key))) out.put(key, value);
    }

    private static void number(
            Map<String, ?> input, String key, int min, int max, Map<String, Object> defaults, Map<String, Object> out) {
        Object value = input.get(key);
        if (value == null) return;
        require(
                value instanceof Number n
                        && Double.isFinite(n.doubleValue())
                        && n.doubleValue() == Math.rint(n.doubleValue())
                        && n.doubleValue() >= min
                        && n.doubleValue() <= max,
                "Use a whole number from " + min + " to " + max + " for " + key);
        int whole = ((Number) value).intValue();
        if (!Integer.valueOf(whole).equals(defaults.get(key))) out.put(key, whole);
    }

    private static Map<String, String> colors(String... values) {
        var result = new LinkedHashMap<String, String>();
        for (int i = 0; i < COLORS.size(); i++) result.put(COLORS.get(i), values[i]);
        return java.util.Collections.unmodifiableMap(result);
    }

    /** Echoes a refused key without letting a crafted one flood or format the error message. */
    private static String safe(String key) {
        String trimmed = key.length() > 40 ? key.substring(0, 40) + "…" : key;
        return trimmed.replaceAll("[^A-Za-z0-9_.-]", "?");
    }
}
