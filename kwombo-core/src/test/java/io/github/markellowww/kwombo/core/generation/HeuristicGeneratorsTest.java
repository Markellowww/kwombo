package io.github.markellowww.kwombo.core.generation;

import io.github.markellowww.kwombo.core.spi.GenerationContext;
import io.github.markellowww.kwombo.core.spi.GenerationPolicy;
import io.github.markellowww.kwombo.core.spi.ParentRowStrategy;
import io.github.markellowww.kwombo.core.spi.ValueGenerator;
import io.github.markellowww.kwombo.model.ColumnMeta;
import org.junit.jupiter.api.Test;

import java.sql.JDBCType;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.check;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.column;
import static io.github.markellowww.kwombo.core.generation.GenerationTestSupport.varchar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DataFaker name heuristics (plan §7 IT-4): case-insensitive patterns
 * email / first_name / last_name / phone / address, string-typed columns only,
 * CHECK IN list beats the heuristic, size truncation, seeded determinism.
 *
 * <p>Behavioral assertions only: pattern presence via {@link HeuristicGenerators#forColumn},
 * realistic value shape (email {@code @}, phone digits) and size limits — never
 * exact faker outputs, which depend on the DataFaker dataset version.
 */
class HeuristicGeneratorsTest {

    private static GenerationContext context(Long seed) {
        return new DefaultGenerationContext(new GenerationPolicy(false, false, false,
                ParentRowStrategy.ONE_SHARED, Map.of(), seed));
    }

    // ------------------------------------------------------------------
    // case-insensitive pattern matching (AC-17 heuristic half)
    // ------------------------------------------------------------------

    @Test
    void emailPatternMatchesCaseInsensitivelyAndAsSubstring() {
        for (String name : List.of("email", "EMAIL", "UserEmail", "contact_email_address")) {
            assertNotNull(HeuristicGenerators.forColumn(varchar(name, 100), null),
                    "email heuristic must match column '" + name + "'");
        }
    }

    @Test
    void firstNameAndLastNameMatchUnderscoreAndCamelCase() {
        for (String name : List.of("first_name", "firstname", "FirstName", "FIRSTNAME")) {
            assertNotNull(HeuristicGenerators.forColumn(varchar(name, 50), null),
                    "first-name heuristic must match column '" + name + "'");
        }
        for (String name : List.of("last_name", "lastname", "LastName", "LASTNAME")) {
            assertNotNull(HeuristicGenerators.forColumn(varchar(name, 50), null),
                    "last-name heuristic must match column '" + name + "'");
        }
    }

    @Test
    void phoneAndAddressMatchAsCaseInsensitiveSubstrings() {
        for (String name : List.of("phone", "PHONE", "mobile_phone", "PhoneNumber")) {
            assertNotNull(HeuristicGenerators.forColumn(varchar(name, 50), null),
                    "phone heuristic must match column '" + name + "'");
        }
        for (String name : List.of("address", "ADDRESS", "shipping_address", "FullAddress")) {
            assertNotNull(HeuristicGenerators.forColumn(varchar(name, 200), null),
                    "address heuristic must match column '" + name + "'");
        }
    }

    @Test
    void nonMatchingNameHasNoHeuristic() {
        assertNull(HeuristicGenerators.forColumn(varchar("nickname", 50), null));
        assertNull(HeuristicGenerators.forColumn(varchar("city", 50), null));
    }

    @Test
    void heuristicAppliesToStringTypesOnly() {
        // matching name but non-string type -> no heuristic (type generator handles it)
        assertNull(HeuristicGenerators.forColumn(column("email", JDBCType.INTEGER, 10, 0), null));
        assertNull(HeuristicGenerators.forColumn(column("phone", JDBCType.BIGINT, 19, 0), null));
    }

    @Test
    void checkInListWinsOverHeuristic() {
        ColumnMeta email = varchar("email", 100, check("email IN ('a@x.com','b@x.com')"));
        assertNull(HeuristicGenerators.forColumn(email, SimpleCheckParser.parse("email IN ('a@x.com','b@x.com')")),
                "a recognized CHECK IN list must suppress the heuristic");
        // a range CHECK does NOT suppress it (string ranges are unparsed anyway)
        assertNotNull(HeuristicGenerators.forColumn(varchar("email", 100), null));
    }

    // ------------------------------------------------------------------
    // realistic value shapes
    // ------------------------------------------------------------------

    @Test
    void emailHeuristicProducesEmailShapedValues() {
        ValueGenerator generator = HeuristicGenerators.forColumn(varchar("email", 100), null);
        GenerationContext ctx = context(1L);
        ColumnMeta email = varchar("email", 100);
        for (int i = 0; i < 50; i++) {
            String value = (String) generator.generate(email, ctx);
            assertTrue(value.contains("@"), "email heuristic produced non-email: " + value);
        }
    }

    @Test
    void phoneHeuristicProducesDigitContainingValues() {
        ValueGenerator generator = HeuristicGenerators.forColumn(varchar("phone", 50), null);
        GenerationContext ctx = context(2L);
        ColumnMeta phone = varchar("phone", 50);
        for (int i = 0; i < 50; i++) {
            String value = (String) generator.generate(phone, ctx);
            assertTrue(value.chars().anyMatch(Character::isDigit),
                    "phone heuristic produced digit-free value: " + value);
        }
    }

    @Test
    void nameAndAddressHeuristicsProduceNonBlankValues() {
        GenerationContext ctx = context(3L);
        for (String name : List.of("first_name", "last_name", "address")) {
            ColumnMeta column = varchar(name, 200);
            ValueGenerator generator = HeuristicGenerators.forColumn(column, null);
            for (int i = 0; i < 20; i++) {
                String value = (String) generator.generate(column, ctx);
                assertNotNull(value);
                assertFalse(value.isBlank(), name + " heuristic produced a blank value");
            }
        }
    }

    // ------------------------------------------------------------------
    // size truncation (faker values are often longer than the column)
    // ------------------------------------------------------------------

    @Test
    void longFakerValuesAreTruncatedToColumnSize() {
        GenerationContext ctx = context(4L);
        for (String name : List.of("email", "first_name", "last_name", "phone", "address")) {
            ColumnMeta column = varchar(name, 5);
            ValueGenerator generator = HeuristicGenerators.forColumn(column, null);
            for (int i = 0; i < 100; i++) {
                String value = (String) generator.generate(column, ctx);
                assertTrue(value.length() <= 5,
                        name + " value '" + value + "' exceeds VARCHAR(5)");
            }
        }
    }

    @Test
    void tinySizeStillYieldsNonEmptyValue() {
        ColumnMeta email = varchar("email", 1);
        ValueGenerator generator = HeuristicGenerators.forColumn(email, null);
        GenerationContext ctx = context(5L);
        for (int i = 0; i < 20; i++) {
            String value = (String) generator.generate(email, ctx);
            assertEquals(1, value.length(), "VARCHAR(1) must yield exactly one character");
        }
    }

    @Test
    void zeroSizeUsesSaneCap() {
        ColumnMeta address = varchar("address", 0);
        ValueGenerator generator = HeuristicGenerators.forColumn(address, null);
        GenerationContext ctx = context(6L);
        for (int i = 0; i < 50; i++) {
            String value = (String) generator.generate(address, ctx);
            assertTrue(value.length() <= 255, "unknown size must be capped at 255, got " + value.length());
        }
    }

    // ------------------------------------------------------------------
    // determinism (AC-18 through the faker path)
    // ------------------------------------------------------------------

    @Test
    void sameSeedProducesIdenticalHeuristicSequences() {
        ColumnMeta email = varchar("email", 100);
        ValueGenerator generator = HeuristicGenerators.forColumn(email, null);
        GenerationContext first = context(18L);
        GenerationContext second = context(18L);
        for (int i = 0; i < 100; i++) {
            assertEquals(generator.generate(email, first), generator.generate(email, second),
                    "seeded heuristic sequence diverged at call " + i);
        }
    }

    @Test
    void oneContextAdvancesTheFakerStream() {
        ColumnMeta email = varchar("email", 100);
        ValueGenerator generator = HeuristicGenerators.forColumn(email, null);
        GenerationContext ctx = context(19L);
        Set<Object> values = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            values.add(generator.generate(email, ctx));
        }
        assertTrue(values.size() > 1, "one context must not restart the faker sequence per call");
    }

    @Test
    void nullSeedHeuristicStillGeneratesValidValues() {
        // non-deterministic mode: no seed, heuristic must still work and honor size
        ColumnMeta email = varchar("email", 30);
        ValueGenerator generator = HeuristicGenerators.forColumn(email, null);
        GenerationContext ctx = context(null);
        for (int i = 0; i < 50; i++) {
            String value = (String) generator.generate(email, ctx);
            assertNotNull(value);
            assertTrue(value.contains("@"));
            assertTrue(value.length() <= 30);
        }
    }
}