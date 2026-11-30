package com.edupulse.retrievalpre.multiquery;

import java.util.List;

/**
 * Produces alternative phrasings of a search query (implemented with Gemini).
 * Kept as an interface so the timeout/fallback logic can be tested without an LLM.
 */
public interface QueryVariantGenerator {

    /** Returns raw variant lines; the caller cleans, de-duplicates and limits them. */
    List<String> generate(String query, int count);
}
