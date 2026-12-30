package com.flyck.catalog.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses pack-size tokens out of free-text catalog queries (e.g. "500 g baby potatoes",
 * "1 l milk", "250g butter") and matches them against product unit metadata so the
 * matching sibling pack-size variant can be pre-selected on storefront cards.
 */
public final class PackSizeQueryParser {

    private static final Pattern PACK_TOKEN = Pattern.compile(
            "(?i)(^|\\s)(\\d+(?:\\.\\d+)?)\\s*(kgs?|kilograms?|grams?|gms?|g|ml|millilitres?|milliliters?|litres?|liters?|ltrs?|ltr|lt|l|pieces?|pcs?|pc)\\.?(?=\\s|$)");

    private static final Pattern UNIT_AMOUNT = Pattern.compile(
            "(?i)(\\d+(?:\\.\\d+)?)\\s*(kgs?|kilograms?|grams?|gms?|g|ml|millilitres?|milliliters?|litres?|liters?|ltrs?|ltr|lt|l|pieces?|pcs?|pc)\\b");

    private static final List<String> G_LABELS = List.of("g", "gm", "gms", "gram", "grams");
    private static final List<String> KG_LABELS = List.of("kg", "kgs", "kilogram", "kilograms");
    private static final List<String> ML_LABELS = List.of("ml", "millilitre", "milliliter", "millilitres", "milliliters");
    private static final List<String> L_LABELS = List.of("l", "lt", "ltr", "litre", "liter", "litres", "liters");
    private static final List<String> PCS_LABELS = List.of("pc", "pcs", "piece", "pieces", "pack", "packs", "unit", "units");

    private PackSizeQueryParser() {
    }

    public record ParsedQuery(
            String original,
            String cleanedQuery,
            BigDecimal packQuantity,
            String packUnit) {

        public boolean hasPackHint() {
            return packQuantity != null && packUnit != null;
        }
    }

    public static ParsedQuery parse(String raw) {
        String original = raw == null ? "" : raw.trim();
        if (original.isEmpty()) {
            return new ParsedQuery("", "", null, null);
        }
        Matcher m = PACK_TOKEN.matcher(original);
        BigDecimal hintQty = null;
        String hintUnit = null;
        StringBuilder stripped = new StringBuilder();
        int lastEnd = 0;
        while (m.find()) {
            String qtyStr = m.group(2);
            String unitStr = m.group(3);
            if (hintQty == null) {
                try {
                    hintQty = new BigDecimal(qtyStr);
                    hintUnit = normalizeUnit(unitStr);
                    if (hintQty.compareTo(BigDecimal.ZERO) <= 0) {
                        hintQty = null;
                        hintUnit = null;
                    }
                } catch (NumberFormatException ignored) {
                    hintQty = null;
                    hintUnit = null;
                }
            }
            // Drop the leading whitespace group with the token so words stay separated.
            stripped.append(original, lastEnd, m.start());
            stripped.append(' ');
            lastEnd = m.end();
        }
        stripped.append(original.substring(lastEnd));
        String cleaned = stripped.toString().replaceAll("\\s+", " ").trim();
        return new ParsedQuery(original, cleaned, hintQty, hintUnit);
    }

    public static String normalizeUnit(String rawUnit) {
        if (rawUnit == null) {
            return null;
        }
        String u = rawUnit.toLowerCase(Locale.ROOT).trim();
        if (u.equals("kg") || u.equals("kgs") || u.startsWith("kilogram")) {
            return "kg";
        }
        if (u.equals("g") || u.equals("gm") || u.equals("gms") || u.startsWith("gram")) {
            return "g";
        }
        if (u.equals("ml") || u.startsWith("millilit")) {
            return "ml";
        }
        if (u.equals("l") || u.equals("lt") || u.startsWith("ltr") || u.startsWith("litre") || u.startsWith("liter")) {
            return "l";
        }
        return "pcs";
    }

    /**
     * Checks whether a product's unit metadata (unit_value/unit_label, or fallback
     * pack_size_display) matches the requested pack-size hint.
     */
    public static boolean matchesPack(
            BigDecimal unitValue,
            String unitLabel,
            String packDisplay,
            BigDecimal hintQty,
            String hintUnit) {
        if (hintQty == null || hintUnit == null || hintQty.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }
        BaseAmount hint = toBase(hintQty, hintUnit);
        if (unitValue != null && unitLabel != null && !unitLabel.isBlank()) {
            String normalizedLabel = normalizeUnit(unitLabel);
            if (sameFamily(hint, normalizedLabel)) {
                BaseAmount product = toBase(unitValue, normalizedLabel);
                if (baseAmountsMatch(hint, product)) {
                    return true;
                }
            }
        }
        if (packDisplay != null && !packDisplay.isBlank()) {
            Matcher m = UNIT_AMOUNT.matcher(packDisplay);
            if (m.find()) {
                try {
                    BigDecimal q = new BigDecimal(m.group(1));
                    String u = normalizeUnit(m.group(2));
                    BaseAmount parsed = toBase(q, u);
                    if (parsed.family().equals(hint.family()) && baseAmountsMatch(hint, parsed)) {
                        return true;
                    }
                } catch (NumberFormatException ignored) {
                    // ignore malformed display strings
                }
            }
        }
        return false;
    }

    /**
     * Builds an inline SQL CASE expression that ranks matching pack-size rows first inside
     * ROW_NUMBER() variant deduplication. Numeric/label values are whitelisted, so the
     * expression is safe to inline without extra bind parameters.
     */
    public static String sqlPackMatchExpression(ParsedQuery parsed) {
        if (parsed == null || !parsed.hasPackHint()) {
            return "1";
        }
        List<ValueLabelPair> pairs = candidatePairs(parsed.packQuantity(), parsed.packUnit());
        List<String> predicates = new ArrayList<>();
        for (ValueLabelPair pair : pairs) {
            String labels = pair.labels().stream()
                    .map(l -> "'" + l + "'")
                    .reduce((a, b) -> a + "," + b)
                    .orElse("''");
            predicates.add("(ABS(COALESCE(p.unit_value, -999999) - " + plain(pair.value())
                    + ") < 0.001 AND LOWER(TRIM(COALESCE(p.unit_label, ''))) IN (" + labels + "))");
        }
        String qty = plain(parsed.packQuantity());
        List<String> displayForms = new ArrayList<>();
        for (String unitForm : displayUnitForms(parsed.packUnit())) {
            displayForms.add("'" + qty + " " + unitForm + "'");
            displayForms.add("'" + qty + unitForm + "'");
        }
        String displayList = String.join(",", displayForms);
        if (!displayList.isEmpty()) {
            predicates.add("LOWER(TRIM(COALESCE(p.pack_size_display, ''))) IN (" + displayList + ")");
        }
        if (predicates.isEmpty()) {
            return "1";
        }
        return "CASE WHEN (" + String.join(" OR ", predicates) + ") THEN 0 ELSE 1 END";
    }

    private record ValueLabelPair(BigDecimal value, List<String> labels) {}

    private record BaseAmount(BigDecimal amount, String family) {}

    private static List<ValueLabelPair> candidatePairs(BigDecimal qty, String unit) {
        List<ValueLabelPair> pairs = new ArrayList<>();
        if ("g".equals(unit)) {
            pairs.add(new ValueLabelPair(qty, G_LABELS));
            pairs.add(new ValueLabelPair(qty.divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP), KG_LABELS));
        } else if ("kg".equals(unit)) {
            pairs.add(new ValueLabelPair(qty, KG_LABELS));
            pairs.add(new ValueLabelPair(qty.multiply(BigDecimal.valueOf(1000)), G_LABELS));
        } else if ("ml".equals(unit)) {
            pairs.add(new ValueLabelPair(qty, ML_LABELS));
            pairs.add(new ValueLabelPair(qty.divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP), L_LABELS));
        } else if ("l".equals(unit)) {
            pairs.add(new ValueLabelPair(qty, L_LABELS));
            pairs.add(new ValueLabelPair(qty.multiply(BigDecimal.valueOf(1000)), ML_LABELS));
        } else {
            pairs.add(new ValueLabelPair(qty, PCS_LABELS));
        }
        return pairs;
    }

    private static List<String> displayUnitForms(String unit) {
        return switch (unit) {
            case "g" -> List.of("g", "gm");
            case "kg" -> List.of("kg", "kgs");
            case "ml" -> List.of("ml");
            case "l" -> List.of("l", "lt", "ltr", "litre", "liter");
            default -> List.of("pc", "pcs", "pack");
        };
    }

    private static BaseAmount toBase(BigDecimal qty, String normalizedUnit) {
        return switch (normalizedUnit) {
            case "g" -> new BaseAmount(qty, "MASS");
            case "kg" -> new BaseAmount(qty.multiply(BigDecimal.valueOf(1000)), "MASS");
            case "ml" -> new BaseAmount(qty, "VOLUME");
            case "l" -> new BaseAmount(qty.multiply(BigDecimal.valueOf(1000)), "VOLUME");
            default -> new BaseAmount(qty, "COUNT");
        };
    }

    private static boolean sameFamily(BaseAmount hint, String normalizedLabel) {
        BaseAmount probe = toBase(BigDecimal.ONE, normalizedLabel);
        return hint.family().equals(probe.family());
    }

    private static boolean baseAmountsMatch(BaseAmount a, BaseAmount b) {
        return a.amount().subtract(b.amount()).abs().compareTo(new BigDecimal("0.01")) < 0;
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
