package com.flyck.catalog;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

import com.flyck.catalog.service.PackSizeQueryParser;
import com.flyck.catalog.service.PackSizeQueryParser.ParsedQuery;

class PackSizeQueryParserTest {

    @Test
    void parsesAndStripsWeightAndVolumeTokens() {
        ParsedQuery potatoes = PackSizeQueryParser.parse("500 g baby potatoes");
        assertThat(potatoes.cleanedQuery()).isEqualTo("baby potatoes");
        assertThat(potatoes.packQuantity()).isEqualByComparingTo("500");
        assertThat(potatoes.packUnit()).isEqualTo("g");
        assertThat(potatoes.hasPackHint()).isTrue();

        ParsedQuery milk = PackSizeQueryParser.parse("1 l milk");
        assertThat(milk.cleanedQuery()).isEqualTo("milk");
        assertThat(milk.packQuantity()).isEqualByComparingTo("1");
        assertThat(milk.packUnit()).isEqualTo("l");

        ParsedQuery butter = PackSizeQueryParser.parse("250g butter");
        assertThat(butter.cleanedQuery()).isEqualTo("butter");
        assertThat(butter.packQuantity()).isEqualByComparingTo("250");
        assertThat(butter.packUnit()).isEqualTo("g");
    }

    @Test
    void leavesPlainQueriesUntouched() {
        ParsedQuery plain = PackSizeQueryParser.parse("amul butter");
        assertThat(plain.cleanedQuery()).isEqualTo("amul butter");
        assertThat(plain.hasPackHint()).isFalse();
        assertThat(PackSizeQueryParser.sqlPackMatchExpression(plain)).isEqualTo("1");
    }

    @Test
    void matchesSiblingPackSizeVariantsAcrossCompatibleUnits() {
        // 500 g hint matches a 500 g or 0.5 kg product.
        assertThat(PackSizeQueryParser.matchesPack(
                new BigDecimal("500"), "g", "500 g", new BigDecimal("500"), "g")).isTrue();
        assertThat(PackSizeQueryParser.matchesPack(
                new BigDecimal("0.5"), "kg", "500 g", new BigDecimal("500"), "g")).isTrue();
        // 1 l hint matches 1 l or 1000 ml.
        assertThat(PackSizeQueryParser.matchesPack(
                new BigDecimal("1"), "l", "1 L", new BigDecimal("1"), "l")).isTrue();
        assertThat(PackSizeQueryParser.matchesPack(
                new BigDecimal("1000"), "ml", "1 L", new BigDecimal("1"), "l")).isTrue();
        // Wrong pack size and incompatible unit family do not match.
        assertThat(PackSizeQueryParser.matchesPack(
                new BigDecimal("250"), "g", "250 g", new BigDecimal("500"), "g")).isFalse();
        assertThat(PackSizeQueryParser.matchesPack(
                new BigDecimal("500"), "g", "500 g", new BigDecimal("1"), "l")).isFalse();
    }

    @Test
    void sqlExpressionIsWhitelistedAndPrefersMatchingPack() {
        ParsedQuery parsed = PackSizeQueryParser.parse("500 g baby potatoes");
        String expr = PackSizeQueryParser.sqlPackMatchExpression(parsed);
        assertThat(expr).startsWith("CASE WHEN (");
        assertThat(expr).contains("p.unit_value");
        assertThat(expr).contains("'500 g'");
        assertThat(expr).doesNotContain("baby potatoes");
    }
}
