package com.edupulse.ingestdynamic.chunking;

import static org.assertj.core.api.Assertions.assertThat;

import com.edupulse.ingestdynamic.config.IngestDynamicProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

class StructureAwareChunkerTest {

    @Test
    void preservesTailTokensOfLastChunkWhileMaintainingOverlapAndMetadata() {
        IngestDynamicProperties props = new IngestDynamicProperties(
                64,
                16,
                IngestDynamicProperties.Watcher.defaults(),
                IngestDynamicProperties.Ingest.defaults(),
                new IngestDynamicProperties.Webhook("secret")
        );
        StructureAwareChunker chunker = new StructureAwareChunker(props);

        // Build multi-chunk text whose final chunk sits near the chunkSize boundary; previously
        // truncating the last chunk to (chunkSize - overlap) would lose the final sentinel tokens.
        StringBuilder body = new StringBuilder();
        for (int i = 1; i <= 95; i++) {
            body.append("Kubernetes controller reconciliation step ").append(i).append(". ");
        }
        body.append("FINAL_TAIL_MARKER_PRESERVED.");

        List<Document> chunks = chunker.chunk(
                List.of(new Document(body.toString(), Map.of("page", 2))),
                "k8s-doc",
                "https://kubernetes.io/docs/controllers/",
                "sha256-abc",
                3,
                false
        );

        assertThat(chunks.size()).isGreaterThanOrEqualTo(3);
        assertThat(chunks.getLast().getText()).contains("FINAL_TAIL_MARKER_PRESERVED.");
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).getMetadata())
                    .containsEntry("doc_id", "k8s-doc")
                    .containsEntry("version", 3)
                    .containsEntry("page", 2)
                    .containsEntry("chunk_index", i)
                    .containsEntry("is_latest", false);
        }
    }
}
