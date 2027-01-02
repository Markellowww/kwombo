package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.model.ColumnMeta;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.sql.JDBCType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;

/**
 * Type-based value generators (plan §7 IT-4). Dispatch is by {@link ColumnMeta#sqlType()}
 * — NOT by {@code nativeTypeName} (lesson №13: pgjdbc reports {@code "bigserial"} for
 * BIGSERIAL while sqlType is BIGINT).
 *
 * <p>Covered: INTEGER/BIGINT/SMALLINT/TINYINT (reasonable default range or CHECK-narrowed),
 * NUMERIC/DECIMAL (scale ≤ column scale), FLOAT/REAL/DOUBLE, VARCHAR/CHAR/TEXT families
 * (length ≤ column size), DATE/TIMESTAMP (last {@value #DATE_YEARS_BACK} years), TIME,
 * BOOLEAN/BIT. Unsupported types fall back to a size-bounded string (UUID token for
 * {@code OTHER}); the registry logs a WARN once per unsupported type.
 *
 * <p>All randomness comes from {@link GenerationContext#random()} — a seeded context
 * reproduces the exact value sequence (AC-18). NOT NULL columns never yield null here
 * (AC-14); nullability/DEFAULT decisions belong to the planner (IT-5).
 */
public final class ByTypeGenerators {

    /** Default integer domain when no CHECK narrows it: [-10000, 10000]. */
    static final long DEFAULT_INT_MIN = -10_000;
    static final long DEFAULT_INT_MAX = 10_000;

    /** DATE/TIMESTAMP values are drawn from the last N years ending today. */
    static final int DATE_YEARS_BACK = 5;

    /** Alphabet for synthetic string values (deterministic given the seeded Random). */
    private static final char[] STRING_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private ByTypeGenerators() {
    }

    /**
     * Generates one non-null value for the column, honoring size/scale limits and the
     * CHECK narrowing (may be {@code null} when no CHECK was recognized).
     *
     * @throws IllegalStateException if the CHECK-narrowed domain cannot fit the column type
     */
    public static Object generate(ColumnMeta column, GenerationContext context, CheckRange checkRange) {
        Objects.requireNonNull(column, "column");
        Objects.requireNonNull(context, "context");
        Random random = context.random();
        JDBCType type = column.sqlType();
        return switch (type) {
            case INTEGER, BIGINT, SMALLINT, TINYINT -> integralValue(column, random, checkRange);
            case NUMERIC, DECIMAL -> decimalValue(column, random, checkRange);
            case FLOAT, DOUBLE, REAL -> floatingValue(column, random, checkRange);
            case BOOLEAN, BIT -> booleanValue(column, random, checkRange);
            case DATE -> dateValue(random, checkRange);
            case TIMESTAMP, TIMESTAMP_WITH_TIMEZONE -> timestampValue(random, checkRange);
            case TIME, TIME_WITH_TIMEZONE -> timeValue(random, checkRange);
            case CHAR, VARCHAR, LONGVARCHAR, NCHAR, NVARCHAR, LONGNVARCHAR, CLOB, NCLOB ->
                    stringValue(column, random, checkRange);
            default -> fallbackValue(column, random, checkRange);
        };
    }

    /**
     * Whether the JDBC type has a dedicated generator branch in {@link #generate};
     * other types take the best-effort fallback (the registry logs a WARN once per type).
     */
    static boolean isSupportedType(JDBCType type) {
        return switch (type) {
            case INTEGER, BIGINT, SMALLINT, TINYINT, NUMERIC, DECIMAL, FLOAT, DOUBLE, REAL,
                 BOOLEAN, BIT, DATE, TIMESTAMP, TIMESTAMP_WITH_TIMEZONE, TIME, TIME_WITH_TIMEZONE,
                 CHAR, VARCHAR, LONGVARCHAR, NCHAR, NVARCHAR, LONGNVARCHAR, CLOB, NCLOB -> true;
            default -> false;
        };
    }

    // ------------------------------------------------------------------
    // integral types
    // ------------------------------------------------------------------

    private static Object integralValue(ColumnMeta column, Random random, CheckRange checkRange) {
        long typeMin = integralTypeMin(column.sqlType());
        long typeMax = integralTypeMax(column.sqlType());
        if (checkRange instanceof CheckRange.InList inList) {
            long picked = pickFromList(inList.values(), random).longValueExact();
            if (picked < typeMin || picked > typeMax) {
                // consistent with string/decimal InList handling: never silently distort
                // a CHECK value (review MINOR-4 — clamp turned 40000 into 32767)
                throw new IllegalStateException("CHECK value " + picked + " does not fit type "
                        + column.sqlType() + " of column '" + column.name() + "'");
            }
            return castIntegral(column.sqlType(), picked);
        }
        // CHECK bounds are hard constraints; the default domain is only a preference:
        // intersect CHECK with the TYPE bounds first, then try to keep the default too.
        long min = typeMin;
        long max = typeMax;
        long checkMin = typeMin;
        long checkMax = typeMax;
        if (checkRange instanceof CheckRange.Range range) {
            if (range.min() != null) {
                checkMin = range.min().setScale(0, RoundingMode.CEILING).longValueExact();
            }
            if (range.max() != null) {
                checkMax = range.max().setScale(0, RoundingMode.FLOOR).longValueExact();
            }
            min = Math.max(min, checkMin);
            max = Math.min(max, checkMax);
        }
        long preferredMin = Math.max(min, DEFAULT_INT_MIN);
        long preferredMax = Math.min(max, DEFAULT_INT_MAX);
        if (preferredMin <= preferredMax) {
            min = preferredMin;
            max = preferredMax;
        }
        if (min > max) {
            throw new IllegalStateException("CHECK range [" + checkMin + ", " + checkMax
                    + "] does not fit column '" + column.name() + "' of type " + column.sqlType());
        }
        long value = randomLongBetween(random, min, max);
        return castIntegral(column.sqlType(), value);
    }

    /**
     * Uniform long in the inclusive [min, max] via BigInteger to survive spans wider
     * than {@link Long#MAX_VALUE} (BIGINT with an unbounded CHECK). A span that still
     * fits a long keeps the legacy single-{@code nextLong()} draw so seeded sequences
     * of existing domains stay reproducible.
     */
    private static long randomLongBetween(Random random, long min, long max) {
        BigInteger span = BigInteger.valueOf(max).subtract(BigInteger.valueOf(min)).add(BigInteger.ONE);
        if (span.bitLength() <= 63) {
            return min + Math.floorMod(random.nextLong(), span.longValueExact());
        }
        return BigInteger.valueOf(min).add(randomBigInteger(random, span)).longValueExact();
    }

    private static Object castIntegral(JDBCType type, long value) {
        return switch (type) {
            case BIGINT -> value;
            case SMALLINT -> (short) value;
            case TINYINT -> (byte) value;
            default -> (int) value; // INTEGER
        };
    }

    private static long integralTypeMin(JDBCType type) {
        return switch (type) {
            case BIGINT -> Long.MIN_VALUE;
            case SMALLINT -> Short.MIN_VALUE;
            case TINYINT -> Byte.MIN_VALUE;
            default -> Integer.MIN_VALUE;
        };
    }

    private static long integralTypeMax(JDBCType type) {
        return switch (type) {
            case BIGINT -> Long.MAX_VALUE;
            case SMALLINT -> Short.MAX_VALUE;
            case TINYINT -> Byte.MAX_VALUE;
            default -> Integer.MAX_VALUE;
        };
    }

    // ------------------------------------------------------------------
    // decimal / floating types
    // ------------------------------------------------------------------

    private static BigDecimal decimalValue(ColumnMeta column, Random random, CheckRange checkRange) {
        int scale = Math.max(0, column.scale());
        if (checkRange instanceof CheckRange.InList inList) {
            BigDecimal picked = pickFromList(inList.values(), random);
            if (picked.scale() > scale) {
                throw new IllegalStateException("CHECK value " + picked + " exceeds scale " + scale
                        + " of column '" + column.name() + "'");
            }
            return picked.setScale(scale, RoundingMode.UNNECESSARY);
        }
        BigDecimal min = null;
        BigDecimal max = null;
        if (checkRange instanceof CheckRange.Range range) {
            min = range.min();
            max = range.max();
        }
        // CHECK bounds are hard constraints; the default domain [-10000, 10000] is only
        // a preference (same semantics as integralValue). Work in unscaled units of the
        // column scale: pick an integer in [ceil(min*10^s), floor(max*10^s)].
        BigInteger low = min == null ? null
                : min.movePointRight(scale).setScale(0, RoundingMode.CEILING).toBigIntegerExact();
        BigInteger high = max == null ? null
                : max.movePointRight(scale).setScale(0, RoundingMode.FLOOR).toBigIntegerExact();
        if (low != null && high != null && low.compareTo(high) > 0) {
            throw new IllegalStateException("CHECK range [" + min + ", " + max + "] is empty at scale " + scale
                    + " for column '" + column.name() + "'");
        }
        BigInteger defaultLow = BigInteger.valueOf(DEFAULT_INT_MIN).multiply(BigInteger.TEN.pow(scale));
        BigInteger defaultHigh = BigInteger.valueOf(DEFAULT_INT_MAX).multiply(BigInteger.TEN.pow(scale));
        BigInteger preferredLow = low == null ? defaultLow : low.max(defaultLow);
        BigInteger preferredHigh = high == null ? defaultHigh : high.min(defaultHigh);
        if (preferredLow.compareTo(preferredHigh) <= 0) {
            low = preferredLow;
            high = preferredHigh;
        } else {
            // CHECK domain lies outside the default preference: CHECK wins. A one-sided
            // CHECK is widened just enough on the open side to stay non-empty/bounded.
            if (low == null) {
                low = high;
            }
            if (high == null) {
                high = low;
            }
        }
        BigInteger span = high.subtract(low).add(BigInteger.ONE);
        BigInteger offset = randomBigInteger(random, span);
        return new BigDecimal(low.add(offset), scale);
    }

    private static Object floatingValue(ColumnMeta column, Random random, CheckRange checkRange) {
        BigDecimal decimal = decimalValue(withScale(column, 4), random, checkRange);
        // if/else instead of a ternary: a double:float ternary is promoted to double
        // by JLS 15.25, boxing FLOAT/REAL results as Double instead of Float.
        if (column.sqlType() == JDBCType.DOUBLE) {
            return decimal.doubleValue();
        }
        return decimal.floatValue();
    }

    private static ColumnMeta withScale(ColumnMeta column, int scale) {
        return new ColumnMeta(column.name(), column.sqlType(), column.nativeTypeName(), column.size(),
                scale, column.nullable(), column.autoIncrement(), column.defaultValueExpr(), column.checks());
    }

    /** Uniform BigInteger in [0, bound) via rejection sampling on random bits. */
    private static BigInteger randomBigInteger(Random random, BigInteger bound) {
        BigInteger candidate;
        do {
            candidate = new BigInteger(bound.bitLength(), random);
        } while (candidate.compareTo(bound) >= 0);
        return candidate;
    }

    // ------------------------------------------------------------------
    // boolean / dates / strings
    // ------------------------------------------------------------------

    private static boolean booleanValue(ColumnMeta column, Random random, CheckRange checkRange) {
        if (checkRange instanceof CheckRange.InList inList) {
            // Review MINOR-6: an IN element only admits the boolean value(s) it equals —
            // 0 admits false ONLY (truthy() would map every non-zero number to true and
            // IN (0,1) could pick 0 yet return true). Filter the domain first, pick from
            // the admissible values; an empty domain fails fast.
            boolean canBeTrue = false;
            boolean canBeFalse = false;
            for (Object literal : inList.values()) {
                if (literal instanceof BigDecimal number) {
                    canBeTrue |= number.compareTo(BigDecimal.ONE) == 0;
                    canBeFalse |= number.compareTo(BigDecimal.ZERO) == 0;
                } else {
                    String text = String.valueOf(literal).toLowerCase(Locale.ROOT);
                    canBeTrue |= text.equals("true") || text.equals("t") || text.equals("y");
                    canBeFalse |= text.equals("false") || text.equals("f") || text.equals("n");
                }
            }
            if (canBeTrue && canBeFalse) {
                return random.nextBoolean();
            }
            if (canBeTrue) {
                return true;
            }
            if (canBeFalse) {
                return false;
            }
            throw new IllegalStateException("CHECK IN list admits no boolean value (0/1) for column '"
                    + column.name() + "'");
        }
        if (checkRange instanceof CheckRange.Range range) {
            // BIT(1) mapped to BOOLEAN with numeric bounds 0/1; a value is allowed
            // only if it lies inside [min, max] (true=1, false=0).
            boolean canBeTrue = (range.min() == null || range.min().compareTo(BigDecimal.ONE) <= 0)
                    && (range.max() == null || range.max().compareTo(BigDecimal.ONE) >= 0);
            boolean canBeFalse = (range.min() == null || range.min().compareTo(BigDecimal.ZERO) <= 0)
                    && (range.max() == null || range.max().compareTo(BigDecimal.ZERO) >= 0);
            if (canBeTrue && !canBeFalse) {
                return true;
            }
            if (canBeFalse && !canBeTrue) {
                return false;
            }
            if (!canBeTrue && !canBeFalse) {
                throw new IllegalStateException("CHECK range excludes both boolean values for column '"
                        + column.name() + "'");
            }
        }
        return random.nextBoolean();
    }

    private static LocalDate dateValue(Random random, CheckRange checkRange) {
        LocalDate today = LocalDate.now();
        LocalDate min = today.minusYears(DATE_YEARS_BACK);
        LocalDate max = today;
        if (checkRange instanceof CheckRange.Range range) {
            // Numeric bounds on a DATE column are interpreted as epoch days (best effort).
            if (range.min() != null) {
                min = LocalDate.ofEpochDay(range.min().longValueExact());
            }
            if (range.max() != null) {
                max = LocalDate.ofEpochDay(range.max().longValueExact());
            }
        }
        long span = max.toEpochDay() - min.toEpochDay();
        if (span < 0) {
            throw new IllegalStateException("CHECK date range is empty");
        }
        return min.plusDays(span == 0 ? 0 : Math.floorMod(random.nextLong(), span + 1));
    }

    private static LocalDateTime timestampValue(Random random, CheckRange checkRange) {
        // Documented decision (review cycle 2 MAJOR-2): numeric CHECK bounds on TIMESTAMP
        // are unit-ambiguous (epoch days? seconds? millis?) and are NOT interpreted here —
        // the date part comes from the default last-N-years window. GeneratorRegistry
        // drops such narrowings with a WARN (AC-16: recognized -> honored OR warned),
        // so a non-null checkRange only reaches this method on direct API calls.
        LocalDate date = dateValue(random, null);
        return date.atTime(LocalTime.of(random.nextInt(24), random.nextInt(60), random.nextInt(60)));
    }

    private static LocalTime timeValue(Random random, CheckRange checkRange) {
        // Same documented decision as timestampValue (review cycle 2 MAJOR-2): a numeric
        // CHECK on TIME has no unambiguous unit — ignored here, GeneratorRegistry warns
        // and falls back (AC-16). Full day domain is generated.
        return LocalTime.of(random.nextInt(24), random.nextInt(60), random.nextInt(60));
    }

    private static String stringValue(ColumnMeta column, Random random, CheckRange checkRange) {
        int size = effectiveSize(column);
        if (checkRange instanceof CheckRange.InList inList) {
            Object picked = inList.values().get(random.nextInt(inList.values().size()));
            String text = String.valueOf(picked);
            if (text.length() > size) {
                throw new IllegalStateException("CHECK value '" + text + "' exceeds size " + size
                        + " of column '" + column.name() + "'");
            }
            return text;
        }
        int length = column.sqlType() == JDBCType.CHAR || column.sqlType() == JDBCType.NCHAR
                ? size // fixed-length: fill exactly
                : 1 + random.nextInt(Math.max(1, Math.min(size, 24)));
        StringBuilder builder = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            builder.append(STRING_ALPHABET[random.nextInt(STRING_ALPHABET.length)]);
        }
        return builder.toString();
    }

    /** size <= 0 means "unknown/unbounded" (JDBC reports 0 for some TEXT columns) — use a sane cap. */
    static int effectiveSize(ColumnMeta column) {
        return column.size() > 0 ? column.size() : 255;
    }

    static String truncate(String value, int limit) {
        return value.length() <= limit ? value : value.substring(0, limit);
    }

    // ------------------------------------------------------------------
    // shared helpers
    // ------------------------------------------------------------------

    private static BigDecimal pickFromList(List<Object> values, Random random) {
        Object picked = values.get(random.nextInt(values.size()));
        if (picked instanceof BigDecimal number) {
            return number;
        }
        try {
            return new BigDecimal(String.valueOf(picked));
        } catch (NumberFormatException e) {
            throw new IllegalStateException("CHECK value '" + picked + "' is not numeric");
        }
    }

    /** Best effort for uncovered types (UUID, BINARY, ...): IN list wins, else a bounded token. */
    private static Object fallbackValue(ColumnMeta column, Random random, CheckRange checkRange) {
        if (checkRange instanceof CheckRange.InList inList) {
            Object picked = inList.values().get(random.nextInt(inList.values().size()));
            return picked instanceof BigDecimal number ? number : String.valueOf(picked);
        }
        if (column.sqlType() == JDBCType.OTHER) {
            // PG uuid and similar OTHER-mapped types: a UUID string is the safest common token.
            return new UUID(random.nextLong(), random.nextLong()).toString();
        }
        return stringValue(column, random, null);
    }
}