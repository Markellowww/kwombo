package io.github.markellowww.kwombo.core.introspection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal single-column CHECK attribution (IT-2 scope of plan §4.2): extracts the
 * column name from simple patterns — {@code col > N}, {@code col BETWEEN a AND b},
 * {@code col IN (...)}, {@code col = literal} — including the normalized forms
 * PostgreSQL emits via {@code pg_get_constraintdef}: a column cast
 * {@code (col)::text = ...} and IN rewritten to {@code = ANY ((ARRAY[...])::text[])}.
 * BETWEEN bounds and IN/ANY elements must be LITERALS (numbers/strings with optional
 * casts, review F2): identifiers on the RHS ({@code price BETWEEN min_price AND max_price})
 * make the expression multi-column. Complex / multi-column expressions are NOT
 * attributed (returns {@code null}); the caller logs a WARN.
 *
 * <p>The full {@code SimpleCheckParser} (range narrowing for generation) arrives
 * in IT-4 ({@code core.generation}). This class only decides <em>which column</em>
 * a constraint belongs to.
 */
final class CheckColumnAttribution {

    /** Unquoted or double-quoted identifier (non-capturing). */
    private static final String IDENT = "(?:[A-Za-z_][A-Za-z0-9_$]*|\"[^\"]+\")";
    private static final String COL = "(" + IDENT + ")";

    /**
     * A single BETWEEN bound / IN element: the comparison literal grammar, extended with
     * an optional cast on string literals too (PG renders {@code 'NEW'::character varying}).
     * Identifiers are NOT literals — an identifier bound/list element makes the whole
     * expression unattributed (review F2, plan §4.2).
     */
    private static final String LITERAL_ELEMENT =
            "(?:\\(?-?\\d+(?:\\.\\d+)?\\)?(?:::[a-zA-Z ]+)?|'[^']*'(?:\\s*::\\s*[a-zA-Z ]+)?)";

    /**
     * Leading {@code CHECK} keyword with a REQUIRED word boundary (review F4): only
     * {@code CHECK (}/whitespace is stripped — a column named {@code checkout} stays intact.
     */
    private static final Pattern CHECK_PREFIX =
            Pattern.compile("^CHECK(?=[\\s(])\\s*", Pattern.CASE_INSENSITIVE);

    private static final Pattern COMPARISON =
            Pattern.compile("^" + COL + "\\s*(?:>=|<=|<>|!=|=|>|<)\\s*" + LITERAL_ELEMENT + "$");
    private static final Pattern BETWEEN =
            Pattern.compile("^" + COL + "\\s+BETWEEN\\s+" + LITERAL_ELEMENT + "\\s+AND\\s+" + LITERAL_ELEMENT + "$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern IN_LIST =
            Pattern.compile("^" + COL + "\\s+IN\\s*\\(\\s*" + LITERAL_ELEMENT
                    + "(?:\\s*,\\s*" + LITERAL_ELEMENT + ")*\\s*\\)$",
                    Pattern.CASE_INSENSITIVE);
    /** PG-normalized IN: {@code status = ANY ((ARRAY['NEW',...])::text[])}. Elements must be literals. */
    private static final Pattern EQ_ANY =
            Pattern.compile("^" + COL + "\\s*=\\s*ANY\\s*\\(\\s*\\(?\\s*ARRAY\\s*\\[\\s*" + LITERAL_ELEMENT
                    + "(?:\\s*,\\s*" + LITERAL_ELEMENT + ")*\\s*\\]\\s*\\)?(?:::[a-zA-Z0-9_ \\[\\]]+)?\\s*\\)$",
                    Pattern.CASE_INSENSITIVE);

    /** Leading column cast emitted by PG: {@code (status)::text ...} -> {@code status ...}. */
    private static final Pattern LEADING_COLUMN_CAST =
            Pattern.compile("^\\((" + IDENT + ")\\)::[a-zA-Z_][a-zA-Z_ ]*(?=\\s)");

    /** Tokens that must never be treated as a column name. */
    private static final Set<String> NON_COLUMN_HEADS =
            Set.of("true", "false", "null", "not", "and", "or");

    private CheckColumnAttribution() {
    }

    /**
     * Returns the single column the expression constrains, or {@code null} when the
     * expression is not one of the supported simple single-column patterns.
     *
     * <p>The returned name matches a known column EXACTLY first; only when no exact
     * match exists is a case-insensitive fallback tried against a single case-distinct
     * candidate (review F5). When two columns differ only by case ({@code "Age"} vs
     * {@code age}), a non-exact candidate is ambiguous and NOT attributed ({@code null}).
     *
     * @param knownColumnNames original (case-preserved) names of the table's columns
     *                         (attribution must land on an existing column, e.g. not
     *                         on a cast type name)
     */
    static String attribute(String rawExpression, Collection<String> knownColumnNames) {
        Objects.requireNonNull(rawExpression, "rawExpression");
        Objects.requireNonNull(knownColumnNames, "knownColumnNames");
        String expression = CHECK_PREFIX.matcher(rawExpression.trim()).replaceFirst("");
        expression = stripOuterParens(expression);
        expression = stripLeadingColumnCast(expression);
        // Multiple predicates glued by AND — attributed only when EVERY conjunct is a
        // simple pattern over the SAME single column (PG renders BETWEEN as
        // "(quantity >= 1) AND (quantity <= 100)"). OR / mixed columns: not attributed.
        List<String> conjuncts = splitTopLevelAnd(expression);
        if (conjuncts.size() > 1) {
            String common = null;
            for (String conjunct : conjuncts) {
                String column = attributeSimple(stripLeadingColumnCast(stripOuterParens(conjunct)),
                        knownColumnNames);
                if (column == null || (common != null && !common.equals(column))) {
                    return null;
                }
                common = column;
            }
            return common;
        }
        return attributeSimple(expression, knownColumnNames);
    }

    private static String attributeSimple(String expression, Collection<String> knownColumnNames) {
        for (Pattern pattern : List.of(COMPARISON, BETWEEN, IN_LIST, EQ_ANY)) {
            Matcher matcher = pattern.matcher(expression);
            if (matcher.matches()) {
                return resolveColumn(unquote(matcher.group(1)), knownColumnNames);
            }
        }
        return null;
    }

    /** Exact match wins; lower-case fallback only when exactly one column matches ignoring case. */
    private static String resolveColumn(String candidate, Collection<String> knownColumnNames) {
        if (NON_COLUMN_HEADS.contains(candidate.toLowerCase(Locale.ROOT))) {
            return null;
        }
        for (String known : knownColumnNames) {
            if (known.equals(candidate)) {
                return known;
            }
        }
        String match = null;
        for (String known : knownColumnNames) {
            if (known.equalsIgnoreCase(candidate)) {
                if (match != null) {
                    return null; // ambiguous: "Age" vs "age" — refuse to guess (review F5)
                }
                match = known;
            }
        }
        return match;
    }

    /**
     * Splits on top-level AND (outside parens / string literals). BETWEEN's own AND
     * is not a split point. Returns a single-element list when there is no glue AND.
     */
    private static List<String> splitTopLevelAnd(String expression) {
        if (BETWEEN.matcher(expression).matches()) {
            return List.of(expression);
        }
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean inString = false;
        String upper = expression.toUpperCase(Locale.ROOT);
        int start = 0;
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            if (c == '\'') {
                inString = !inString;
            } else if (!inString) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                } else if (depth == 0 && isWordBoundary(upper, i)) {
                    if (upper.startsWith("OR ", i)) {
                        return List.of(expression); // OR: complex, leave unsplit -> unattributed
                    }
                    if (upper.startsWith("AND ", i)) {
                        parts.add(expression.substring(start, i).trim());
                        start = i + "AND ".length();
                        i = start - 1;
                    }
                }
            }
        }
        if (parts.isEmpty()) {
            return List.of(expression);
        }
        parts.add(expression.substring(start).trim());
        return parts;
    }

    /** Removes balanced parentheses wrapping the WHOLE expression: {@code ((age >= 18)) -> age >= 18}. */
    private static String stripOuterParens(String expression) {
        String current = expression;
        while (current.startsWith("(") && current.endsWith(")") && wrapsWhole(current)) {
            current = current.substring(1, current.length() - 1).trim();
        }
        return current;
    }

    private static boolean wrapsWhole(String expression) {
        int depth = 0;
        boolean inString = false;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '\'') {
                inString = !inString;
            } else if (!inString) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth == 0 && i < expression.length() - 1) {
                        return false; // first '(' closes before the end: (a) AND (b)
                    }
                }
            }
        }
        return depth == 0;
    }

    /** {@code (status)::text = ANY (...)} -> {@code status = ANY (...)} (single leading cast only). */
    private static String stripLeadingColumnCast(String expression) {
        Matcher matcher = LEADING_COLUMN_CAST.matcher(expression);
        if (matcher.find()) {
            return matcher.group(1) + expression.substring(matcher.end());
        }
        return expression;
    }

    private static boolean isWordBoundary(String text, int index) {
        return index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1));
    }

    private static String unquote(String identifier) {
        if (identifier.startsWith("\"") && identifier.endsWith("\"")) {
            return identifier.substring(1, identifier.length() - 1).replace("\"\"", "\"");
        }
        return identifier;
    }
}