package com.flyck.support;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

import com.flyck.ai.service.EmbeddingService;
import com.flyck.support.service.SupportPolicyService;
import com.flyck.support.service.SupportPolicyService.PolicyHit;

class SupportPolicyEmbeddingBackfillTest {

    private static Map<String, Object> chunk(long id, String topic, String title, String content) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("topic", topic);
        row.put("title", title);
        row.put("content", content);
        return row;
    }

    @Test
    void backfillEmbedsOnlyNullRowsAndIsolatesPerRowFailures() {
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        EmbeddingService embedding = Mockito.mock(EmbeddingService.class);
        SupportPolicyService service = new SupportPolicyService(jdbc, embedding);

        Mockito.when(jdbc.queryForList(
                "SELECT id, topic, title, content FROM support_kb_chunks WHERE embedding IS NULL"))
                .thenReturn(List.of(
                        chunk(1L, "fees", "Delivery fees", "Free delivery over Rs 199"),
                        chunk(2L, "invoices", "GST invoices", "DEMO GSTIN invoices"),
                        chunk(3L, "restock", "Restock ETAs", "24 to 48 hours")));
        Mockito.when(embedding.embed(Mockito.anyString()))
                .thenReturn(new float[] { 0.1f, 0.2f })
                .thenThrow(new RuntimeException("embedding backend unavailable"))
                .thenReturn(new float[] { 0.3f, 0.4f });
        Mockito.when(embedding.toPgVectorLiteral(Mockito.any(float[].class)))
                .thenAnswer(inv -> "[0.1,0.2]");
        Mockito.when(jdbc.update(Mockito.anyString(), Mockito.any(Object[].class))).thenReturn(1);

        int updated = service.backfillEmbeddings();

        assertThat(updated).isEqualTo(2);
        Mockito.verify(jdbc, Mockito.times(2)).update(
                Mockito.contains("UPDATE support_kb_chunks SET embedding = CAST(? AS vector)"),
                Mockito.any(Object[].class));
        // The failed row (id=2) remains NULL and will be retried lazily on the next retrieval.
        Mockito.verify(jdbc, Mockito.times(2)).update(
                Mockito.anyString(), Mockito.any(Object[].class));
    }

    @Test
    void backfillIsNonBlockingWhenEmbeddingServiceIsUnavailable() {
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        SupportPolicyService service = new SupportPolicyService(jdbc, null);

        assertThat(service.backfillEmbeddings()).isZero();
        Mockito.verify(jdbc, Mockito.never()).queryForList(Mockito.anyString());
    }

    @Test
    void nullEmbeddingServiceStillServesLexicalPolicyHits() {
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        SupportPolicyService service = new SupportPolicyService(jdbc, null);

        List<PolicyHit> hits = service.retrieve("how long do refunds take?", 3);

        assertThat(hits).isNotEmpty();
        assertThat(hits).allSatisfy(hit -> assertThat(hit.retrievalMode()).isEqualTo("LEXICAL"));
        // Seed chunk fallback keeps support functional even if the table query returns nothing.
        assertThat(hits.get(0).title()).isNotBlank();
    }
}
