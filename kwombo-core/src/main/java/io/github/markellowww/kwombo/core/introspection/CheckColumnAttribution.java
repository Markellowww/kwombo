package io.github.markellowww.kwombo.core.introspection;

import io.github.markellowww.kwombo.core.checks.CheckGrammar;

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
 * <p>The literal/cast grammar and expression-normalization helpers live in
 * {@link CheckGrammar} (shared with {@code core.generation.SimpleCheckParser} since IT-4,
 * lesson №15). This class only decides <em>which column</em> a constraint belongs to.
 */
final class CheckColumnAttribution {

    private static final String COL = CheckGrammar.COL;
    private static final String LITERAL_ELEMENT = CheckGrammar.LITERAL_ELEMENT;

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
        String expression = CheckGrammar.stripCheckPrefix(rawExpression);
        expression = CheckGrammar.stripOuterParens(expression);
        expression = CheckGrammar.stripLeadingColumnCast(expression);
        // Multiple predicates glued by AND — attributed only when EVERY conjunct is a
        // simple pattern over the SAME single column (PG renders BETWEEN as
        // "(quantity >= 1) AND (quantity <= 100)"). OR / mixed columns: not attributed.
        List<String> conjuncts = CheckGrammar.splitTopLevelAnd(expression);
        if (conjuncts.size() > 1) {
            String common = null;
            for (String conjunct : conjuncts) {
                String column = attributeSimple(
                        CheckGrammar.stripLeadingColumnCast(CheckGrammar.stripOuterParens(conjunct)),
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
                return resolveColumn(CheckGrammar.unquote(matcher.group(1)), knownColumnNames);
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
}