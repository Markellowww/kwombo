package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.ValueGenerator;
import io.github.markellowww.kwombo.model.ColumnMeta;
import net.datafaker.Faker;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.regex.Pattern;

/**
 * Name-heuristic generators backed by DataFaker (plan §7 IT-4): case-insensitive
 * patterns {@code .*email.*}, {@code first_?name}, {@code last_?name}, {@code .*phone.*},
 * {@code .*address.*} map to realistic values (email / first name / last name / phone /
 * address). Applied only to string-typed columns; a recognized CHECK IN list wins over
 * the heuristic — a realistic value must still satisfy the constraint.
 *
 * <p>Determinism (AC-18): the {@link Faker} is built ONCE per context from
 * {@link GenerationContext#random()} (seeded policy → reproducible sequence) and cached
 * per context instance; consecutive calls advance the same random stream.
 *
 * <p>Size limit: when the faker value is longer than {@code column.size}, it is retried
 * a few times and finally truncated to the limit (plan: «обрезка/укорочение»).
 */
public final class HeuristicGenerators {

    /** Retry budget for over-long faker values before truncation kicks in. */
    private static final int LENGTH_RETRIES = 5;

    private static final List<Heuristic> HEURISTICS = List.of(
            new Heuristic(Pattern.compile(".*email.*", Pattern.CASE_INSENSITIVE),
                    faker -> faker.internet().emailAddress()),
            new Heuristic(Pattern.compile("first_?name", Pattern.CASE_INSENSITIVE),
                    faker -> faker.name().firstName()),
            new Heuristic(Pattern.compile("last_?name", Pattern.CASE_INSENSITIVE),
                    faker -> faker.name().lastName()),
            new Heuristic(Pattern.compile(".*phone.*", Pattern.CASE_INSENSITIVE),
                    faker -> faker.phoneNumber().phoneNumber()),
            new Heuristic(Pattern.compile(".*address.*", Pattern.CASE_INSENSITIVE),
                    faker -> faker.address().fullAddress()));

    /**
     * Per-context faker cache: one Faker per context instance, seeded by the context's
     * random. Weak keys so abandoned contexts do not leak; identity semantics — two
     * contexts with the same seed produce the same sequence, one context keeps advancing.
     */
    private static final Map<GenerationContext, Faker> FAKER_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private HeuristicGenerators() {
    }

    /**
     * Returns a heuristic {@link ValueGenerator} for the column name, or {@code null}
     * when no pattern matches, the column is not string-typed, or a CHECK IN list
     * narrows the domain (then the type generator picks from the list instead).
     */
    public static ValueGenerator forColumn(ColumnMeta column, CheckRange checkRange) {
        Objects.requireNonNull(column, "column");
        if (!isStringType(column) || checkRange instanceof CheckRange.InList) {
            return null;
        }
        String name = column.name().toLowerCase(Locale.ROOT);
        for (Heuristic heuristic : HEURISTICS) {
            if (heuristic.pattern().matcher(name).matches()) {
                return (col, context) -> generate(heuristic, col, context);
            }
        }
        return null;
    }

    private static boolean isStringType(ColumnMeta column) {
        return switch (column.sqlType()) {
            case CHAR, VARCHAR, LONGVARCHAR, NCHAR, NVARCHAR, LONGNVARCHAR, CLOB, NCLOB -> true;
            default -> false;
        };
    }

    private static Object generate(Heuristic heuristic, ColumnMeta column, GenerationContext context) {
        Faker faker = FAKER_CACHE.computeIfAbsent(context, ctx -> new Faker(Locale.ENGLISH, ctx.random()));
        int limit = ByTypeGenerators.effectiveSize(column);
        String value = heuristic.source().apply(faker);
        for (int attempt = 0; attempt < LENGTH_RETRIES && value.length() > limit; attempt++) {
            value = heuristic.source().apply(faker);
        }
        return ByTypeGenerators.truncate(value, limit);
    }

    /** One name pattern + its faker value source. */
    private record Heuristic(Pattern pattern, FakerSource source) {
    }

    @FunctionalInterface
    private interface FakerSource {
        String apply(Faker faker);
    }
}