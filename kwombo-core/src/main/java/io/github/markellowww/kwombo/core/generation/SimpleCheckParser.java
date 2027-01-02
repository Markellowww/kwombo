package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.checks.CheckGrammar;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the simple single-column CHECK patterns into a {@link CheckRange}
 * (plan §7 IT-4): {@code col >/>=/</<= N}, {@code col = literal},
 * {@code col BETWEEN a AND b}, {@code col IN (...)}, plus the PostgreSQL-normalized
 * {@code col = ANY ((ARRAY[...])::text[])} and AND-conjunctions of comparisons over the
 * SAME column (PG renders BETWEEN as {@code (x >= a) AND (x <= b)}).
 *
 * <p>The checks handed to this parser are ALREADY attributed to the column by
 * introspection (IT-2) — no re-attribution happens here; the leading column name is
 * only stripped, never resolved against the table. Literal/cast grammar and expression
 * normalization are shared with attribution via {@link CheckGrammar}
 * (lesson №15: typmod and parenthesized casts are supported).
 *
 * <p>An expression that is not one of the supported patterns yields {@code null};
 * the caller ({@link GeneratorRegistry}) logs a WARN and falls back to type-based
 * generation (AC-16). Strict comparisons ({@code > N} / {@code < N}) are narrowed by
 * one ulp of the literal's scale ({@code 10^-scale}), exact for both integer
 * ({@code > 18} → min 19) and decimal ({@code > 18.5} → min 18.6) domains;
 * a conflicting conjunction (empty range / empty value set)
 * fails fast with {@link IllegalStateException}.
 */
public final class SimpleCheckParser {

    private static final String COL_PREFIX = "^" + CheckGrammar.COL + "\\s*";
    private static final String LIT = CheckGrammar.CAPTURED_LITERAL;

    private static final Pattern COMPARISON =
            Pattern.compile(COL_PREFIX + "(>=|<=|<>|!=|=|>|<)\\s*" + LIT + "$");
    private static final Pattern BETWEEN =
            Pattern.compile(COL_PREFIX + "BETWEEN\\s+" + LIT + "\\s+AND\\s+" + LIT + "$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern IN_LIST =
            Pattern.compile(COL_PREFIX + "IN\\s*\\(\\s*" + LIT + "(?:\\s*,\\s*" + LIT + ")*\\s*\\)$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern EQ_ANY =
            Pattern.compile(COL_PREFIX + "=\\s*ANY\\s*\\(\\s*\\(?\\s*ARRAY\\s*\\[\\s*" + LIT
                    + "(?:\\s*,\\s*" + LIT + ")*\\s*\\]\\s*\\)?(?:::[a-zA-Z0-9_ \\[\\]]+)?\\s*\\)$",
                    Pattern.CASE_INSENSITIVE);

    private SimpleCheckParser() {
    }

    /**
     * Parses one already-attributed CHECK expression, or returns {@code null} when the
     * expression is not a supported simple pattern (caller logs WARN, falls back by type).
     *
     * @throws IllegalStateException if recognized conjuncts conflict (empty range / value set)
     */
    public static CheckRange parse(String rawExpression) {
        Objects.requireNonNull(rawExpression, "rawExpression");
        String expression = CheckGrammar.stripLeadingColumnCast(
                CheckGrammar.stripOuterParens(CheckGrammar.stripCheckPrefix(rawExpression)));
        List<String> conjuncts = CheckGrammar.splitTopLevelAnd(expression);
        if (conjuncts.size() > 1) {
            return parseConjunction(conjuncts);
        }
        return parseSingle(expression);
    }

    private static CheckRange parseSingle(String expression) {
        Matcher comparison = COMPARISON.matcher(expression);
        if (comparison.matches()) {
            return fromComparison(comparison.group(2), literalValue(comparison.group(3)));
        }
        Matcher between = BETWEEN.matcher(expression);
        if (between.matches()) {
            BigDecimal lower = literalNumber(between.group(2));
            BigDecimal upper = literalNumber(between.group(3));
            return lower == null || upper == null ? null : new CheckRange.Range(lower, upper);
        }
        Matcher inList = IN_LIST.matcher(expression);
        if (inList.matches()) {
            return inListOf(expression.substring(expression.indexOf('(') + 1, expression.lastIndexOf(')')));
        }
        Matcher eqAny = EQ_ANY.matcher(expression);
        if (eqAny.matches()) {
            return inListOf(expression.substring(expression.indexOf('[') + 1, expression.lastIndexOf(']')));
        }
        return null;
    }

    /** AND-conjunction over the SAME column: intersect numeric bounds / value sets. */
    private static CheckRange parseConjunction(List<String> conjuncts) {
        BigDecimal min = null;
        BigDecimal max = null;
        Set<Object> allowed = null;
        String commonColumn = null;
        for (String conjunct : conjuncts) {
            String normalized =
                    CheckGrammar.stripLeadingColumnCast(CheckGrammar.stripOuterParens(conjunct));
            String column = leadingColumn(normalized);
            if (column == null || (commonColumn != null && !commonColumn.equals(column))) {
                return null; // multi-column conjunction must not narrow a single column (IT-2 F2)
            }
            commonColumn = column;
            CheckRange part = parseSingle(normalized);
            if (part instanceof CheckRange.Range range) {
                if (allowed != null) {
                    return null; // IN mixed with comparisons — keep it simple, fallback
                }
                if (range.min() != null) {
                    min = min == null ? range.min() : min.max(range.min());
                }
                if (range.max() != null) {
                    max = max == null ? range.max() : max.min(range.max());
                }
            } else if (part instanceof CheckRange.InList inList) {
                if (min != null || max != null) {
                    return null;
                }
                if (allowed == null) {
                    allowed = new LinkedHashSet<>(inList.values());
                } else {
                    allowed.retainAll(inList.values());
                }
            } else {
                return null; // one unrecognized conjunct taints the whole expression
            }
        }
        if (allowed != null) {
            if (allowed.isEmpty()) {
                throw new IllegalStateException("Conflicting CHECK constraints: IN lists have no common value");
            }
            return new CheckRange.InList(List.copyOf(allowed));
        }
        if (min != null && max != null && min.compareTo(max) > 0) {
            throw new IllegalStateException("Conflicting CHECK constraints: empty range [" + min + ", " + max + "]");
        }
        return new CheckRange.Range(min, max);
    }

    /** Column head of a normalized single-pattern expression, or null when no pattern matches. */
    private static String leadingColumn(String expression) {
        for (Pattern pattern : new Pattern[]{COMPARISON, BETWEEN, IN_LIST, EQ_ANY}) {
            Matcher matcher = pattern.matcher(expression);
            if (matcher.matches()) {
                return CheckGrammar.unquote(matcher.group(1));
            }
        }
        return null;
    }

    private static CheckRange fromComparison(String operator, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal number) {
            return switch (operator) {
                // > / < are STRICT: move by one ulp of the literal's scale
                // (18 -> 19, 18.5 -> 18.6), so both integer and decimal domains
                // exclude the bound without overshooting (a +1 step would lose (18, 19)).
                case ">" -> new CheckRange.Range(number.add(BigDecimal.ONE.movePointLeft(number.scale())), null);
                case ">=" -> new CheckRange.Range(number, null);
                case "<" -> new CheckRange.Range(null, number.subtract(BigDecimal.ONE.movePointLeft(number.scale())));
                case "<=" -> new CheckRange.Range(null, number);
                case "=" -> new CheckRange.InList(List.of(number));
                default -> null; // <> / != : exclusion not supported -> fallback + WARN
            };
        }
        // string literal: only equality narrows the domain
        return "=".equals(operator) ? new CheckRange.InList(List.of(value)) : null;
    }

    /** The IN/ANY element list matched the literal grammar as a whole — split on top-level commas. */
    private static CheckRange.InList inListOf(String commaSeparated) {
        List<Object> values = new ArrayList<>();
        for (String element : splitTopLevelCommas(commaSeparated)) {
            Object value = literalValue(element);
            if (value == null) {
                throw new IllegalStateException("CHECK literal matched the grammar but failed to convert: " + element);
            }
            values.add(value);
        }
        return new CheckRange.InList(values);
    }

    private static List<String> splitTopLevelCommas(String list) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean inString = false;
        int start = 0;
        for (int i = 0; i < list.length(); i++) {
            char c = list.charAt(i);
            if (c == '\'') {
                inString = !inString;
            } else if (!inString) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                } else if (c == ',' && depth == 0) {
                    parts.add(list.substring(start, i).trim());
                    start = i + 1;
                }
            }
        }
        parts.add(list.substring(start).trim());
        return parts;
    }

    /** Strips parens/cast from a captured literal token and converts it to BigDecimal or String. */
    static Object literalValue(String token) {
        String literal = token.trim();
        int cast = indexOfCastOutsideQuotes(literal);
        if (cast >= 0) {
            literal = literal.substring(0, cast).trim();
        }
        if (literal.startsWith("(") && literal.endsWith(")")) {
            literal = literal.substring(1, literal.length() - 1).trim();
        }
        if (literal.startsWith("'") && literal.endsWith("'") && literal.length() >= 2) {
            return literal.substring(1, literal.length() - 1).replace("''", "'");
        }
        try {
            return new BigDecimal(literal);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Position of the {@code ::} cast separator OUTSIDE string literals, or -1.
     * A plain {@code indexOf("::")} would truncate a value like {@code 'a::b'}
     * (review MINOR-5); SQL-escaped quotes ({@code ''}) toggle twice and keep the
     * scanner inside the literal.
     */
    private static int indexOfCastOutsideQuotes(String literal) {
        boolean inString = false;
        for (int i = 0; i < literal.length() - 1; i++) {
            char c = literal.charAt(i);
            if (c == '\'') {
                inString = !inString;
            } else if (!inString && c == ':' && literal.charAt(i + 1) == ':') {
                return i;
            }
        }
        return -1;
    }

    private static BigDecimal literalNumber(String token) {
        Object value = literalValue(token);
        return value instanceof BigDecimal number ? number : null;
    }
}