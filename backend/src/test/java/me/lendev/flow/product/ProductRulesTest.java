package me.lendev.flow.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import me.lendev.flow.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ProductRulesTest {

    @Test
    void sameOrEarlierTimestampAdvancesTheSharedPriceBoundaryByOneMillisecond() {
        var previous = java.time.LocalDateTime.of(2026, 12, 12, 18, 0);
        var next = previous.plusNanos(1_000_000);
        assertThat(ProductPricing.nextStart(previous, previous)).isEqualTo(next);
        assertThat(ProductPricing.nextStart(previous, previous.minusSeconds(1))).isEqualTo(next);
        assertThat(ProductPricing.nextStart(previous, previous.plusSeconds(1))).isEqualTo(previous.plusSeconds(1));
    }

    @Test
    void inFlightDelistConflictsWithEveryPriceButPricesAreScopedBySku() {
        assertThat(ProductRules.conflicts("DELIST", null, "REPRICE", 33L)).isTrue();
        assertThat(ProductRules.conflicts("REPRICE", 33L, "DELIST", null)).isTrue();
        assertThat(ProductRules.conflicts("REPRICE", 33L, "REPRICE", 33L)).isTrue();
        assertThat(ProductRules.conflicts("REPRICE", 33L, "REPRICE", 34L)).isFalse();
    }

    @Test
    void editingPriceAloneCannotReplaceTheFullPriceGroup() {
        var data = new ProductData(new ObjectMapper(), null);
        var prior = data.read("{}");
        var patch = data.read("""
                {"prices":[{"skuKey":"small","priceType":"RETAIL","currency":"CNY","amount":"26.00"}]}
                """);
        var permissions = ProductData.recordPermissions(List.of(ProductData.PRICE));
        assertThrows(BadRequestException.class, () -> data.mergeRecords(prior, patch, permissions));
    }

    @Test
    void scalarPriceAppliesOnlyToMatchingStructuredDimension() {
        var data = new ProductData(new ObjectMapper(), null);
        var records = data.read("""
                {"skus":[{"key":"small","code":"S","specification":"小"},{"key":"large","code":"L","specification":"大"}],
                 "prices":[{"skuKey":"small","priceType":"RETAIL","currency":"CNY","amount":"26.00"},
                           {"skuKey":"large","priceType":"RETAIL","currency":"CNY","amount":"38.00"}]}
                """);
        var result = data.details(records, Map.of(ProductData.SKU, data.text("S"), ProductData.PRICE, data.text("25.00")), "件", true);
        assertThat(result.prices()).extracting(ProductData.PriceDraft::amount)
                .containsExactly(new BigDecimal("25.00"), new BigDecimal("38.00"));
    }
}
