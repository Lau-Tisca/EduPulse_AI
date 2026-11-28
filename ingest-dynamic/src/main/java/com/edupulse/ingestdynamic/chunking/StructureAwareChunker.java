package com.edupulse.ingestdynamic.chunking;

import com.edupulse.ingestdynamic.config.IngestDynamicProperties;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.IntArrayList;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.stereotype.Service;

/**
 * Splits parsed documents using Spring AI's TokenTextSplitter (APP_CHUNK_SIZE, APP_CHUNK_OVERLAP)
 * with CL100K_BASE overlap matching {@code ingest-static}, and attaches all 7 mandatory metadata keys:
 * {@code doc_id}, {@code version}, {@code source}, {@code page}, {@code chunk_index}, {@code checksum},
 * and {@code is_latest}.
 */
@Service
public class StructureAwareChunker {

    private final IngestDynamicProperties properties;
    private final Encoding encoding = Encodings.newLazyEncodingRegistry()
            .getEncoding(EncodingType.CL100K_BASE);

    public StructureAwareChunker(IngestDynamicProperties properties) {
        this.properties = properties;
    }

    public List<Document> chunk(
            List<Document> pageDocuments,
            String docId,
            String source,
            String checksum,
            int version,
            boolean isLatest
    ) {
        // Split using (chunkSize - chunkOverlap) so prepending overlap keeps every chunk within
        // chunkSize without truncating tail tokens from the final chunk of a page/document.
        int baseChunkSize = Math.max(1, properties.chunkSize() - properties.chunkOverlap());
        TokenTextSplitter splitter = TokenTextSplitter.builder()
                .withChunkSize(baseChunkSize)
                .withMinChunkSizeChars(1)
                .withMinChunkLengthToEmbed(1)
                .withKeepSeparator(true)
                .build();

        List<Document> chunks = new ArrayList<>();
        int chunkIndex = 0;
        String previousChunkText = null;

        for (Document pageDoc : pageDocuments) {
            int pageNumber = resolvePageNumber(pageDoc.getMetadata());
            List<Document> splitDocs = splitter.apply(List.of(pageDoc));

            for (Document splitDoc : splitDocs) {
                String chunkText = splitDoc.getText();
                if (chunkText == null || chunkText.isBlank()) {
                    continue;
                }

                String finalText = applyOverlap(previousChunkText, chunkText, properties.chunkOverlap());
                previousChunkText = chunkText;

                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("doc_id", docId);
                metadata.put("version", version);
                metadata.put("source", source);
                metadata.put("page", pageNumber);
                metadata.put("chunk_index", chunkIndex);
                metadata.put("checksum", checksum);
                metadata.put("is_latest", isLatest);

                chunks.add(new Document(finalText, metadata));
                chunkIndex++;
            }
        }
        return chunks;
    }

    private String applyOverlap(String previousText, String currentText, int overlapTokens) {
        if (overlapTokens <= 0 || previousText == null || previousText.isBlank()) {
            return currentText.trim();
        }
        IntArrayList previousTokens = encoding.encodeOrdinary(previousText.trim());
        IntArrayList currentTokens = encoding.encodeOrdinary(currentText.trim());
        if (previousTokens.isEmpty() || currentTokens.isEmpty()) {
            return currentText.trim();
        }

        int overlapCount = Math.min(overlapTokens, previousTokens.size());
        int remaining = properties.chunkSize() - overlapCount;

        IntArrayList combined = new IntArrayList(properties.chunkSize());
        int previousStart = previousTokens.size() - overlapCount;
        for (int i = previousStart; i < previousTokens.size(); i++) {
            combined.add(previousTokens.get(i));
        }
        for (int i = 0; i < Math.min(Math.max(0, remaining), currentTokens.size()); i++) {
            combined.add(currentTokens.get(i));
        }
        return encoding.decode(combined).trim();
    }

    private int resolvePageNumber(Map<String, Object> metadata) {
        Object pageObj = metadata.get("page");
        if (pageObj instanceof Number num) {
            return Math.max(1, num.intValue());
        }
        return 1;
    }
}
