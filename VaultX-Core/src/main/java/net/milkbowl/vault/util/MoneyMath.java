package net.milkbowl.vault.util;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-precision financial arithmetic helper backed by {@link BigDecimal}.
 * Eliminates IEEE-754 floating-point drift (e.g. 0.1 + 0.2 = 0.30000000000000004)
 * while maintaining full compatibility with the Vault {@code double} API surface.
 */
public final class MoneyMath {

    public static final int INTERNAL_SCALE = 4;
    public static final int CURRENCY_SCALE = 2;
    public static final RoundingMode ROUNDING_MODE = RoundingMode.HALF_UP;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final Pattern SHORTHAND_AMOUNT_PATTERN =
            Pattern.compile("^([+-]?(?:\\d+(?:\\.\\d+)?|\\.\\d+))([kKmMbBtTqQ])?$");
    private static final BigDecimal MULT_K = new BigDecimal("1000");
    private static final BigDecimal MULT_M = new BigDecimal("1000000");
    private static final BigDecimal MULT_B = new BigDecimal("1000000000");
    private static final BigDecimal MULT_T = new BigDecimal("1000000000000");
    private static final BigDecimal MULT_Q = new BigDecimal("1000000000000000");

    private MoneyMath() {
    }

    /**
     * Parses a monetary amount string supporting optional shorthand suffixes
     * ({@code k}, {@code m}, {@code b}, {@code t}, {@code q}) and underscore grouping
     * separators (e.g. {@code 10k}, {@code 2.5m}, {@code 1_000}).
     */
    public static double parseAmount(String input) throws NumberFormatException {
        if (input == null) {
            throw new NumberFormatException("Amount cannot be null");
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            throw new NumberFormatException("Amount cannot be empty");
        }
        String cleaned = trimmed.replace("_", "");
        Matcher matcher = SHORTHAND_AMOUNT_PATTERN.matcher(cleaned);
        if (!matcher.matches()) {
            throw new NumberFormatException("Invalid amount format: " + input);
        }
        BigDecimal base = new BigDecimal(matcher.group(1));
        String suffix = matcher.group(2);
        if (suffix != null) {
            BigDecimal multiplier = switch (suffix.toLowerCase(Locale.ROOT)) {
                case "k" -> MULT_K;
                case "m" -> MULT_M;
                case "b" -> MULT_B;
                case "t" -> MULT_T;
                case "q" -> MULT_Q;
                default -> throw new NumberFormatException("Unknown suffix: " + suffix);
            };
            base = base.multiply(multiplier);
        }
        double val = base.doubleValue();
        if (Double.isNaN(val) || Double.isInfinite(val)) {
            throw new NumberFormatException("Amount out of numeric bounds: " + input);
        }
        return val;
    }

    public static boolean isValidPositive(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value) && value > 0.0;
    }

    public static boolean isValidNonNegative(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value) && value >= 0.0;
    }

    public static BigDecimal toBigDecimal(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(value);
    }

    public static double add(double a, double b) {
        return toBigDecimal(a).add(toBigDecimal(b))
                .setScale(INTERNAL_SCALE, ROUNDING_MODE)
                .doubleValue();
    }

    public static double subtract(double a, double b) {
        return toBigDecimal(a).subtract(toBigDecimal(b))
                .setScale(INTERNAL_SCALE, ROUNDING_MODE)
                .doubleValue();
    }

    public static double subtractNonNegative(double a, double b) {
        BigDecimal res = toBigDecimal(a).subtract(toBigDecimal(b));
        if (res.compareTo(BigDecimal.ZERO) < 0) {
            return 0.0;
        }
        return res.setScale(INTERNAL_SCALE, ROUNDING_MODE).doubleValue();
    }

    public static double multiply(double a, double b) {
        return toBigDecimal(a).multiply(toBigDecimal(b), MathContext.DECIMAL128)
                .setScale(INTERNAL_SCALE, ROUNDING_MODE)
                .doubleValue();
    }

    public static double divide(double a, double b) {
        BigDecimal divisor = toBigDecimal(b);
        if (divisor.compareTo(BigDecimal.ZERO) == 0) {
            return 0.0;
        }
        return toBigDecimal(a).divide(divisor, INTERNAL_SCALE, ROUNDING_MODE).doubleValue();
    }

    /**
     * Computes {@code amount * (ratePercent / 100.0)} with exact decimal math.
     */
    public static double percent(double amount, double ratePercent) {
        return toBigDecimal(amount)
                .multiply(toBigDecimal(ratePercent), MathContext.DECIMAL128)
                .divide(HUNDRED, INTERNAL_SCALE, ROUNDING_MODE)
                .doubleValue();
    }

    public static double round(double value) {
        return round(value, CURRENCY_SCALE);
    }

    public static double round(double value, int scale) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.0;
        }
        return BigDecimal.valueOf(value).setScale(Math.max(0, scale), ROUNDING_MODE).doubleValue();
    }

    public static long toCents(double amount) {
        return toBigDecimal(amount)
                .multiply(HUNDRED)
                .setScale(0, ROUNDING_MODE)
                .longValueExact();
    }

    public static double fromCents(long cents) {
        return BigDecimal.valueOf(cents)
                .divide(HUNDRED, CURRENCY_SCALE, ROUNDING_MODE)
                .doubleValue();
    }

    public static int compare(double a, double b) {
        return toBigDecimal(a).setScale(INTERNAL_SCALE, ROUNDING_MODE)
                .compareTo(toBigDecimal(b).setScale(INTERNAL_SCALE, ROUNDING_MODE));
    }
}
