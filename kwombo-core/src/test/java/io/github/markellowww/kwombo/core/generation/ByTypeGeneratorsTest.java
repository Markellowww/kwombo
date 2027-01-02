package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.model.ColumnMeta;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.check;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.column;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.integer;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.varchar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ByTypeGenerators: type dispatch by sqlType (lesson №12), size/scale limits,
 * CHECK-narrowed domains per type, fail-fast on impossible domains.
 */
class ByTypeGeneratorsTest {

    private static GenerationContext context(long seed) {
        return new DefaultGenerationContext(new GenerationPolicy(false, false, false,
                io.github.markellowww.kwombo.core.spi.ParentRowStrategy.ONE_SHARED, java.util.Map.of(), seed));
    }

    @Test
    void integerStaysInDefaultDomainWithoutCheck() {
        GenerationContext ctx = context(1L);
        ColumnMeta age = integer("age");
        for (int i = 0; i < 500; i++) {
            int value = (Integer) ByTypeGenerators.generate(age, ctx, null);
            assertTrue(value >= ByTypeGenerators.DEFAULT_INT_MIN && value <= ByTypeGenerators.DEFAULT_INT_MAX);
        }
    }

    @Test
    void bigintDispatchesBySqlTypeNotNativeName() {
        // lesson №12: pgjdbc reports nativeTypeName "bigserial" while sqlType is BIGINT
        ColumnMeta id = new ColumnMeta("id", JDBCType.BIGINT, "bigserial", 19, 0, false, true, null, List.of());
        Object value = ByTypeGenerators.generate(id, context(1L), null);
        assertInstanceOf(Long.class, value);
    }

    @Test
    void smallintAndTinyintStayWithinTypeBounds() {
        GenerationContext ctx = context(2L);
        ColumnMeta small = column("s", JDBCType.SMALLINT, 5, 0);
        ColumnMeta tiny = column("t", JDBCType.TINYINT, 3, 0);
        for (int i = 0; i < 500; i++) {
            short s = (Short) ByTypeGenerators.generate(small, ctx, null);
            byte t = (Byte) ByTypeGenerators.generate(tiny, ctx, null);
            assertTrue(s >= Short.MIN_VALUE && s <= Short.MAX_VALUE);
            assertTrue(t >= Byte.MIN_VALUE && t <= Byte.MAX_VALUE);
        }
    }

    @Test
    void integerCheckRangeIsIntersectedWithTypeBounds() {
        // CHECK extends past SMALLINT max — generation must clamp to the type domain
        ColumnMeta small = column("s", JDBCType.SMALLINT, 5, 0, check("s >= 32760"));
        GenerationContext ctx = context(3L);
        for (int i = 0; i < 100; i++) {
            short value = (Short) ByTypeGenerators.generate(small, ctx,
                    SimpleCheckParser.parse("s >= 32760"));
            assertTrue(value >= 32760 && value <= Short.MAX_VALUE);
        }
    }

    @Test
    void impossibleCheckRangeFailsFast() {
        ColumnMeta tiny = column("t", JDBCType.TINYINT, 3, 0);
        GenerationContext ctx = context(4L);
        assertThrows(IllegalStateException.class, () -> ByTypeGenerators.generate(tiny, ctx,
                SimpleCheckParser.parse("t >= 1000")));
    }

    @Test
    void integerCheckBelowDefaultDomainStillHonored() {
        // CHECK entirely below the preferred [-10000, 10000] domain: CHECK wins
        ColumnMeta n = integer("n", check("n BETWEEN -50000 AND -40000"));
        GenerationContext ctx = context(21L);
        CheckRange range = SimpleCheckParser.parse("n BETWEEN -50000 AND -40000");
        for (int i = 0; i < 200; i++) {
            int value = (Integer) ByTypeGenerators.generate(n, ctx, range);
            assertTrue(value >= -50000 && value <= -40000, "n " + value + " outside CHECK domain");
        }
    }

    @Test
    void bigintCheckAboveDefaultDomainStaysWithinTypeBounds() {
        ColumnMeta big = column("big", JDBCType.BIGINT, 19, 0, check("big >= 9000000000000000000"));
        GenerationContext ctx = context(22L);
        CheckRange range = SimpleCheckParser.parse("big >= 9000000000000000000");
        for (int i = 0; i < 200; i++) {
            long value = (Long) ByTypeGenerators.generate(big, ctx, range);
            assertTrue(value >= 9000000000000000000L, "big " + value + " violates CHECK");
        }
    }

    @Test
    void bigintFullTypeRangeDoesNotOverflow() {
        // span wider than Long.MAX_VALUE must not overflow (BigInteger-based sampling)
        ColumnMeta big = column("big", JDBCType.BIGINT, 19, 0);
        GenerationContext ctx = context(23L);
        for (int i = 0; i < 200; i++) {
            assertInstanceOf(Long.class, ByTypeGenerators.generate(big, ctx, null));
        }
    }

    @Test
    void decimalCheckBeyondDefaultDomainIsHonored() {
        // same clamp semantics as integralValue: default range is only a preference
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 12, 2, check("amount >= 20000"));
        GenerationContext ctx = context(24L);
        CheckRange range = SimpleCheckParser.parse("amount >= 20000");
        for (int i = 0; i < 200; i++) {
            BigDecimal value = (BigDecimal) ByTypeGenerators.generate(amount, ctx, range);
            assertTrue(value.compareTo(new BigDecimal("20000")) >= 0, "amount " + value + " violates CHECK");
            assertTrue(value.scale() <= 2);
        }
    }

    @Test
    void decimalCheckBetweenOutsideDefaultDomainIsHonored() {
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 12, 2,
                check("amount BETWEEN 20000 AND 20005"));
        GenerationContext ctx = context(25L);
        CheckRange range = SimpleCheckParser.parse("amount BETWEEN 20000 AND 20005");
        for (int i = 0; i < 200; i++) {
            BigDecimal value = (BigDecimal) ByTypeGenerators.generate(amount, ctx, range);
            assertTrue(value.compareTo(new BigDecimal("20000")) >= 0
                    && value.compareTo(new BigDecimal("20005")) <= 0, "amount " + value + " outside CHECK");
        }
    }

    @Test
    void decimalEmptyDomainAtColumnScaleFailsFast() {
        // (0.001, 0.002) contains no value representable at scale 2 -> fail fast
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 10, 2);
        assertThrows(IllegalStateException.class, () -> ByTypeGenerators.generate(amount, context(26L),
                new CheckRange.Range(new BigDecimal("0.001"), new BigDecimal("0.002"))));
    }

    @Test
    void decimalRespectsScaleAndCheckRange() {
        ColumnMeta price = column("price", JDBCType.NUMERIC, 10, 2, check("price BETWEEN 0 AND 100"));
        GenerationContext ctx = context(5L);
        CheckRange range = SimpleCheckParser.parse("price BETWEEN 0 AND 100");
        for (int i = 0; i < 1000; i++) {
            BigDecimal value = (BigDecimal) ByTypeGenerators.generate(price, ctx, range);
            assertTrue(value.scale() <= 2);
            assertTrue(value.compareTo(BigDecimal.ZERO) >= 0 && value.compareTo(new BigDecimal("100")) <= 0,
                    "price " + value + " outside [0, 100]");
        }
    }

    @Test
    void decimalInListPicksOnlyListedValues() {
        ColumnMeta rate = column("rate", JDBCType.NUMERIC, 5, 2);
        CheckRange range = SimpleCheckParser.parse("rate IN (0.05, 0.10, 0.20)");
        GenerationContext ctx = context(6L);
        for (int i = 0; i < 100; i++) {
            BigDecimal value = (BigDecimal) ByTypeGenerators.generate(rate, ctx, range);
            assertTrue(List.of(new BigDecimal("0.05"), new BigDecimal("0.10"), new BigDecimal("0.20"))
                    .stream().anyMatch(v -> v.compareTo(value) == 0), "unexpected rate " + value);
        }
    }

    @Test
    void varcharInListLongerThanSizeFailsFast() {
        ColumnMeta status = varchar("status", 3);
        CheckRange range = SimpleCheckParser.parse("status IN ('TOOLONG')");
        assertThrows(IllegalStateException.class,
                () -> ByTypeGenerators.generate(status, context(7L), range));
    }

    @Test
    void charIsFilledToExactSize() {
        ColumnMeta code = column("code", JDBCType.CHAR, 5, 0);
        GenerationContext ctx = context(8L);
        for (int i = 0; i < 50; i++) {
            assertEquals(5, ((String) ByTypeGenerators.generate(code, ctx, null)).length());
        }
    }

    @Test
    void zeroSizeMeansUnknownAndUsesSaneCap() {
        ColumnMeta text = column("body", JDBCType.LONGVARCHAR, 0, 0);
        String value = (String) ByTypeGenerators.generate(text, context(9L), null);
        assertNotNull(value);
        assertTrue(value.length() <= 255);
    }

    @Test
    void dateStaysWithinLastFiveYears() {
        ColumnMeta born = column("born", JDBCType.DATE, 13, 0);
        GenerationContext ctx = context(10L);
        LocalDate today = LocalDate.now();
        for (int i = 0; i < 200; i++) {
            LocalDate value = (LocalDate) ByTypeGenerators.generate(born, ctx, null);
            assertTrue(!value.isAfter(today) && !value.isBefore(today.minusYears(ByTypeGenerators.DATE_YEARS_BACK)));
        }
    }

    @Test
    void timestampIsGenerated() {
        ColumnMeta created = column("created", JDBCType.TIMESTAMP, 29, 6);
        assertInstanceOf(LocalDateTime.class, ByTypeGenerators.generate(created, context(11L), null));
    }

    @Test
    void booleanInListNarrowsToTruthyValue() {
        ColumnMeta flag = column("flag", JDBCType.BOOLEAN, 1, 0);
        CheckRange range = SimpleCheckParser.parse("flag IN (1)");
        GenerationContext ctx = context(12L);
        for (int i = 0; i < 20; i++) {
            assertEquals(Boolean.TRUE, ByTypeGenerators.generate(flag, ctx, range));
        }
    }

    @Test
    void otherTypeFallsBackToUuidToken() {
        ColumnMeta token = column("token", JDBCType.OTHER, 36, 0);
        Object value = ByTypeGenerators.generate(token, context(13L), null);
        assertInstanceOf(String.class, value);
        assertEquals(36, ((String) value).length(), "UUID string length");
    }

    @Test
    void sameSeedSameSequencePerType() {
        ColumnMeta amount = column("amount", JDBCType.NUMERIC, 10, 2);
        GenerationContext first = context(99L);
        GenerationContext second = context(99L);
        for (int i = 0; i < 100; i++) {
            assertEquals(ByTypeGenerators.generate(amount, first, null),
                    ByTypeGenerators.generate(amount, second, null));
        }
    }
}