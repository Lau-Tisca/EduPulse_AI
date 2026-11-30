package com.edupulse.retrievalpre.multiquery;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Story 3 / Task 4 — generates up to {@code APP_MULTI_QUERY_VARIANTS} query variants
 * within {@code APP_MULTI_QUERY_TIMEOUT_MS}.
 *
 * On timeout, LLM error or an empty/unusable answer it falls back to the single
 * input query, so retrieval always continues.
 */
@Component
public class MultiQueryExpander {

    private static final Logger log = LoggerFactory.getLogger(MultiQueryExpander.class);

    // Leading "1." / "2)" / "-" / "*" / "•" that LLMs like to add. Bounded and anchored -> ReDoS-safe.
    private static final Pattern LIST_MARKER = Pattern.compile("^(?:\\d{1,2}[.)]|[-*•])\\s*");
    private static final int MAX_VARIANT_LENGTH = 300;

    private final QueryVariantGenerator generator;
    private final int variants;
    private final long timeoutMs;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public MultiQueryExpander(QueryVariantGenerator generator,
                              @Value("${app.multi-query.variants:3}") int variants,
                              @Value("${app.multi-query.timeout-ms:1500}") long timeoutMs) {
        this.generator = generator;
        this.variants = variants;
        this.timeoutMs = timeoutMs;
    }

    /**
     * @param variants  the generated variants, or just {@code [query]} on fallback
     * @param fallback  true when the LLM could not be used
     */
    public record Expansion(List<String> variants, boolean fallback) {
    }

    public Expansion expand(String query) {
        if (variants <= 0) {
            return fallback(query, "multi-query disabled (variants=" + variants + ")");
        }
        long startedAt = System.nanoTime();
        CompletableFuture<List<String>> future =
                CompletableFuture.supplyAsync(() -> generator.generate(query, variants), executor);
        try {
            List<String> raw = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            List<String> cleaned = clean(raw, query);
            if (cleaned.isEmpty()) {
                return fallback(query, "LLM returned no usable variant");
            }
            log.info("Multi-query variants generated: count={}, latencyMs={}",
                    cleaned.size(), (System.nanoTime() - startedAt) / 1_000_000);
            return new Expansion(cleaned, false);
        } catch (TimeoutException e) {
            future.cancel(true);
            return fallback(query, "timeout after " + timeoutMs + " ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallback(query, "interrupted");
        } catch (ExecutionException e) {
            return fallback(query, "LLM error: " + e.getCause());
        }
    }

    // Trims, removes list markers/quotes, drops blanks, duplicates and copies of the query, keeps at most N.
    private List<String> clean(List<String> raw, String query) {
        if (raw == null) {
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        seen.add(query.trim().toLowerCase(Locale.ROOT));
        List<String> result = new ArrayList<>();
        for (String line : raw) {
            if (line == null) {
                continue;
            }
            String variant = LIST_MARKER.matcher(line.trim()).replaceFirst("").trim();
            variant = stripQuotes(variant);
            if (variant.isEmpty() || variant.length() > MAX_VARIANT_LENGTH) {
                continue;
            }
            if (seen.add(variant.toLowerCase(Locale.ROOT))) {
                result.add(variant);
            }
            if (result.size() == variants) {
                break;
            }
        }
        return result;
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private Expansion fallback(String query, String reason) {
        log.warn("Multi-query fallback to single query: {}", reason);
        return new Expansion(List.of(query), true);
    }
}
