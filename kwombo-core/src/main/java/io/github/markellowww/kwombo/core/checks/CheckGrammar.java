package io.github.markellowww.kwombo.core.checks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared grammar of simple single-column CHECK expressions (extracted from
 * {@code CheckColumnAttribution} in IT-4, lesson №15): literal tokens with casts,
 * CHECK-prefix / outer-paren / leading-column-cast stripping and top-level AND splitting.
 *
 * <p>Used by {@code core.introspection.CheckColumnAttribution} (which column a check
 * belongs to) and {@code core.generation.SimpleCheckParser} (what values satisfy it) —
 * both must recognize the SAME expressions, so the grammar lives in one place.
 *
 * <p>Cast grammar (lesson №15 extension): besides plain {@code ::type} names it accepts
 * typmod casts {@code ::numeric(10,2)}, multi-word types {@code ::character varying},
 * array suffixes {@code ::text[]} and parenthesized forms {@code (0)::numeric(10,2)}.
 * Identifiers are NEVER literals (review F2 of IT-2): an identifier bound/list element
 * makes the expression multi-column and it must stay unattributed/unparsed.
 */
public final class CheckGrammar {

    /** Unquoted or double-quoted identifier (non-capturing). */
    public static final String IDENT = "(?:[A-Za-z_][A-Za-z0-9_$]*|\"[^\"]+\")";

    /** Capturing column-name group. */
    public static final String COL = "(" + IDENT + ")";

    /**
     * Optional cast suffix: {@code ::name}, {@code ::name(p[,s])}, {@code ::name[]},
     * multi-word type names ({@code character varying}, {@code double precision}).
     * Type name starts with a letter so digits of a typmod never leak into the name.
     * Whitespace inside the type name may NOT touch the {@code ::} separator (otherwise
     * the optional cast could swallow the space before {@code AND}/{@code OR} and make
     * an identifier look like part of the type name — review F2 must stay intact).
     */
    private static final String CAST =
            "(?:\\s*::\\s*[a-zA-Z_][a-zA-Z_0-9]*(?:[ ][a-zA-Z_][a-zA-Z_0-9]*)*"
                    + "(?:\\(\\s*\\d+\\s*(?:,\\s*\\d+\\s*)?\\))?(?:\\[\\s*\\])?)?";

    /**
     * A single comparison literal / BETWEEN bound / IN element: a number or a
     * single-quoted string, each optionally wrapped in parentheses (PG renders
     * {@code (0)::numeric}, {@code ('NEW')::character varying}) and with an optional cast.
     * The opening paren is matched by the SAME branch as the closing one — an optional
     * {@code \(?} in each branch would backtrack and silently drop a stray closing paren.
     * No possessive quantifiers: a possessive trailing space in the type name would
     * swallow the separator before {@code AND} and break BETWEEN matching.
     *
     * <p>String bodies accept SQL-escaped quotes ({@code 'O''Brien'}): a quote closes
     * the literal only when NOT doubled — {@code '(?:[^']|'')*'} would greedily stop
     * at the first quote of an escaped pair and truncate the value.
     */
    public static final String LITERAL_ELEMENT =
            "(?:\\(-?\\d+(?:\\.\\d+)?\\)" + CAST
                    + "|-?\\d+(?:\\.\\d+)?" + CAST
                    + "|\\('(?:[^']|'')*'\\)" + CAST
                    + "|'(?:[^']|'')*'" + CAST + ")";

    /** Capturing variant of {@link #LITERAL_ELEMENT} for value extraction. */
    public static final String CAPTURED_LITERAL = "(" + LITERAL_ELEMENT + ")";

    /**
     * Leading {@code CHECK} keyword with a REQUIRED word boundary (review F4): only
     * {@code CHECK (}/whitespace is stripped — a column named {@code checkout} stays intact.
     */
    private static final Pattern CHECK_PREFIX =
            Pattern.compile("^CHECK(?=[\\s(])\\s*", Pattern.CASE_INSENSITIVE);

    /**
     * Leading column cast emitted by PG: {@code (status)::text ...} -> {@code status ...}.
     * Accepts the same extended cast grammar as literals (typmod / array / parenthesized).
     */
    private static final Pattern LEADING_COLUMN_CAST =
            Pattern.compile("^\\((" + IDENT + ")\\)\\s*::\\s*[a-zA-Z_][a-zA-Z_0-9]*(?:[ ][a-zA-Z_][a-zA-Z_0-9]*)*"
                    + "(?:\\(\\s*\\d+\\s*(?:,\\s*\\d+\\s*)?\\))?(?:\\[\\s*\\])?(?=\\s)");

    private CheckGrammar() {
    }

    /** Strips the leading {@code CHECK} keyword (word-boundary safe) after trimming. */
    public static String stripCheckPrefix(String rawExpression) {
        Objects.requireNonNull(rawExpression, "rawExpression");
        return CHECK_PREFIX.matcher(rawExpression.trim()).replaceFirst("");
    }

    /** Removes balanced parentheses wrapping the WHOLE expression: {@code ((age >= 18)) -> age >= 18}. */
    public static String stripOuterParens(String expression) {
        String current = expression;
        while (current.startsWith("(") && current.endsWith(")") && wrapsWhole(current)) {
            current = current.substring(1, current.length() - 1).trim();
        }
        return current;
    }

    /** {@code (status)::text = ANY (...)} -> {@code status = ANY (...)} (single leading cast only). */
    public static String stripLeadingColumnCast(String expression) {
        Matcher matcher = LEADING_COLUMN_CAST.matcher(expression);
        if (matcher.find()) {
            return matcher.group(1) + expression.substring(matcher.end());
        }
        return expression;
    }

    /**
     * Splits on top-level AND (outside parens / string literals). The AND inside a
     * BETWEEN is NOT a split point — including compound expressions like
     * {@code x BETWEEN 1 AND 5 AND y > 0} (lesson №16, MySQL renders BETWEEN verbatim).
     * An expression containing a top-level OR is returned unsplit (complex).
     */
    public static List<String> splitTopLevelAnd(String expression) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean inString = false;
        int betweenPending = 0;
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
                        return List.of(expression); // OR: complex, leave unsplit
                    }
                    if (upper.startsWith("BETWEEN ", i)) {
                        betweenPending++;
                        i += "BETWEEN".length(); // loop i++ lands on the space
                    } else if (upper.startsWith("AND ", i)) {
                        if (betweenPending > 0) {
                            betweenPending--; // this AND belongs to BETWEEN — not a split point
                            i += "AND".length();
                        } else {
                            parts.add(expression.substring(start, i).trim());
                            start = i + "AND ".length();
                            i = start - 1;
                        }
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

    /** Unquotes a double-quoted identifier ({@code "Age"} -> {@code Age}); plain names pass through. */
    public static String unquote(String identifier) {
        if (identifier.startsWith("\"") && identifier.endsWith("\"")) {
            return identifier.substring(1, identifier.length() - 1).replace("\"\"", "\"");
        }
        return identifier;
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

    private static boolean isWordBoundary(String text, int index) {
        return index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1));
    }
}