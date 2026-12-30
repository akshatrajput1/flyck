package com.flyck.ai;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.ai.dto.AiCommerceDtos.ProductMatchDto;
import com.flyck.ai.service.EmbeddingService;
import com.flyck.ai.service.PgVectorSearchService;
import com.flyck.catalog.repository.ProductRepository;

class PgVectorFoodOnlyFallbackTest {

    private record Row(
            String sku,
            String name,
            String brand,
            String category,
            String categorySlug,
            String unit,
            BigDecimal mrp,
            BigDecimal sellingPrice,
            double protein,
            String dietary,
            int stock,
            boolean sponsored,
            String sponsorTag,
            String description) {
    }

    @SuppressWarnings("unchecked")
    @Test
    void foodOnlyFallbackExcludesNonFoodAndLexicallyIrrelevantSponsoredItemsBeforeBoost() throws Exception {
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        ProductRepository productRepo = Mockito.mock(ProductRepository.class);
        EmbeddingService embeddingService = Mockito.mock(EmbeddingService.class);
        Mockito.when(embeddingService.embed(Mockito.anyString()))
                .thenReturn(new float[]{1.0f, 0.0f});

        PgVectorSearchService service = new PgVectorSearchService(jdbc, productRepo, embeddingService);
        ReflectionTestUtils.setField(service, "pgVectorActive", false);

        List<Row> rows = List.of(
                new Row("SKU-PET", "Dog Milk Treats", "Pedigree", "Pet Care", "pet-care",
                        "200g", new BigDecimal("220"), new BigDecimal("199"), 10.0, "NA", 7,
                        true, "Sponsored", "milk treats for dogs"),
                new Row("SKU-CHOC", "Chocolate Cookies", "Britannia", "Snacks", "snacks",
                        "150g", new BigDecimal("60"), new BigDecimal("50"), 2.0, "VEG", 9,
                        true, "Sponsored", "chocolate cookies"),
                new Row("SKU-MILK", "Amul Milk", "Amul", "Dairy", "dairy",
                        "1L", new BigDecimal("68"), new BigDecimal("66"), 3.2, "VEG", 12,
                        false, null, "fresh milk"),
                new Row("SKU-MILK-SP", "Amul Milk Plus", "Amul", "Dairy", "dairy",
                        "1L", new BigDecimal("75"), new BigDecimal("72"), 3.5, "VEG", 8,
                        true, "Sponsored", "milk plus")
        );

        AtomicReference<String> sqlRef = new AtomicReference<>();
        AtomicReference<Object[]> argsRef = new AtomicReference<>();
        Mockito.when(jdbc.query(
                        Mockito.anyString(),
                        Mockito.any(RowMapper.class),
                        Mockito.any(Object[].class)))
                .thenAnswer(inv -> {
                    sqlRef.set(inv.getArgument(0));
                    RowMapper<ProductMatchDto> mapper = inv.getArgument(1);
                    Object[] allArgs = inv.getArguments();
                    Object[] args = new Object[allArgs.length - 2];
                    System.arraycopy(allArgs, 2, args, 0, args.length);
                    argsRef.set(args);
                    List<ProductMatchDto> mapped = new ArrayList<>();
                    int rowNum = 0;
                    for (Row row : rows) {
                        ResultSet rs = Mockito.mock(ResultSet.class);
                        Mockito.when(rs.getString("sku")).thenReturn(row.sku());
                        Mockito.when(rs.getString("name")).thenReturn(row.name());
                        Mockito.when(rs.getString("brand")).thenReturn(row.brand());
                        Mockito.when(rs.getString("category")).thenReturn(row.category());
                        Mockito.when(rs.getString("category_slug")).thenReturn(row.categorySlug());
                        Mockito.when(rs.getString("unit")).thenReturn(row.unit());
                        Mockito.when(rs.getBigDecimal("mrp")).thenReturn(row.mrp());
                        Mockito.when(rs.getBigDecimal("selling_price")).thenReturn(row.sellingPrice());
                        Mockito.when(rs.getDouble("protein_grams")).thenReturn(row.protein());
                        Mockito.when(rs.getString("dietary_type")).thenReturn(row.dietary());
                        Mockito.when(rs.getInt("available_stock")).thenReturn(row.stock());
                        Mockito.when(rs.getString("image_url")).thenReturn(null);
                        Mockito.when(rs.getBoolean("is_sponsored")).thenReturn(row.sponsored());
                        Mockito.when(rs.getString("sponsor_tag")).thenReturn(row.sponsorTag());
                        Mockito.when(rs.getString("description")).thenReturn(row.description());
                        mapped.add(mapper.mapRow(rs, rowNum++));
                    }
                    return mapped;
                });

        List<ProductMatchDto> results = service.searchFoodProducts(2L, "milk", null, null, 10);

        assertThat(results).extracting(ProductMatchDto::sku)
                .containsExactly("SKU-MILK-SP", "SKU-MILK");
        assertThat(results).extracting(ProductMatchDto::sku)
                .doesNotContain("SKU-PET", "SKU-CHOC");

        ProductMatchDto sponsoredMilk = results.get(0);
        assertThat(sponsoredMilk.sponsored()).isTrue();
        assertThat(sponsoredMilk.baseSimilarity()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(sponsoredMilk.finalScore()).isCloseTo(
                PgVectorSearchService.SPONSORED_COSINE_BOOST + 1.0,
                org.assertj.core.data.Offset.offset(1e-6));

        ProductMatchDto regularMilk = results.get(1);
        assertThat(regularMilk.sponsored()).isFalse();
        assertThat(regularMilk.finalScore()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));

        assertThat(sqlRef.get()).contains("category_slug").contains("pet-care");
        assertThat(argsRef.get()[5]).isEqualTo(Boolean.TRUE);
    }
}
