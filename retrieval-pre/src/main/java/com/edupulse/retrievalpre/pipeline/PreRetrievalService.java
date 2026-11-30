package com.edupulse.retrievalpre.pipeline;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.edupulse.retrievalpre.acronym.AcronymExpander;
import com.edupulse.retrievalpre.filter.FilterParser;
import com.edupulse.retrievalpre.filter.ValidatedFilter;
import com.edupulse.retrievalpre.fusion.MultiQueryRetriever;
import com.edupulse.retrievalpre.fusion.RrfFusion;
import com.edupulse.retrievalpre.multiquery.MultiQueryExpander;
import com.edupulse.retrievalpre.normalize.QueryNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The whole Story 3 pipeline:
 * filters (Task 1) -> normalize (Task 2) -> acronyms (Task 3) -> variants + pgvector + RRF (Task 4).
 */
@Service
public class PreRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(PreRetrievalService.class);

    private final FilterParser filterParser;
    private final QueryNormalizer normalizer;
    private final AcronymExpander acronymExpander;
    private final MultiQueryExpander multiQueryExpander;
    private final MultiQueryRetriever retriever;

    public PreRetrievalService(FilterParser filterParser, QueryNormalizer normalizer,
                               AcronymExpander acronymExpander, MultiQueryExpander multiQueryExpander,
                               MultiQueryRetriever retriever) {
        this.filterParser = filterParser;
        this.normalizer = normalizer;
        this.acronymExpander = acronymExpander;
        this.multiQueryExpander = multiQueryExpander;
        this.retriever = retriever;
    }

    public record Result(String raw,
                         String normalized,
                         String expandedQuery,
                         List<String> variants,
                         boolean multiQueryFallback,
                         List<String> retrievalQueries,
                         ValidatedFilter filter,
                         boolean isLatestDefaultApplied,
                         List<RrfFusion.FusedDocument> results) {
    }

    public Result process(String rawQuery, Map<String, String> filters) {
        // Invalid filters fail first (400), before any LLM or vector call.
        ValidatedFilter filter = filterParser.parse(filters);

        // Trimmed first: the 1000-char limit is checked on the trimmed text, and the
        // normalizer truncates at 1000 before removing spaces.
        String normalized = normalizer.normalize(rawQuery.trim());
        String expanded = acronymExpander.expand(normalized);
        MultiQueryExpander.Expansion expansion = multiQueryExpander.expand(expanded);

        // The expanded query itself is always searched, plus every distinct variant.
        Set<String> queries = new LinkedHashSet<>();
        queries.add(expanded);
        queries.addAll(expansion.variants());
        List<String> retrievalQueries = List.copyOf(queries);

        List<RrfFusion.FusedDocument> results = retriever.retrieve(retrievalQueries, filter.toExpression());

        log.info("Pre-retrieval done: queries={}, fallback={}, results={}",
                retrievalQueries.size(), expansion.fallback(), results.size());
        return new Result(rawQuery, normalized, expanded, expansion.variants(), expansion.fallback(),
                retrievalQueries, filter, !clientChoseVersion(filters), results);
    }

    // True when the client itself sent is_latest or version; otherwise only latest versions are searched.
    private static boolean clientChoseVersion(Map<String, String> filters) {
        return filters != null && (filters.containsKey("is_latest") || filters.containsKey("version"));
    }
}
