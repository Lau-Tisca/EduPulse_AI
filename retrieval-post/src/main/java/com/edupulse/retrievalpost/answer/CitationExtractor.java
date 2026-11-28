package com.edupulse.retrievalpost.answer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Finds inline citation markers ({@code [1]}, {@code [2, 3]}) in a generated answer, keeps only those that point to
 * a source that was actually given to the model, and rewrites them in the canonical form {@code [2][3]}.
 * Markers that reference no valid source are removed, so the answer never shows a citation we cannot resolve.
 * <p>
 * The pattern is ReDoS-safe: every quantifier is bounded and each repetition must consume a comma.
 */
@Component
public class CitationExtractor {

    /**
     * Longest model answer we accept. The model is asked for at most 6 sentences; anything longer is refused by
     * {@link AnswerService} (never truncated, so no partially returned answer).
     */
    public static final int MAX_ANSWER_CHARS = 8000;

    private static final Pattern MARKER =
            Pattern.compile("\\[(\\d{1,3}(?:[ \\t]{0,3},[ \\t]{0,3}\\d{1,3}){0,19})]");
    private static final Pattern SPLIT = Pattern.compile("[ \\t]*,[ \\t]*");
    private static final Pattern SPACE_BEFORE_PUNCTUATION = Pattern.compile("[ \\t]+([.,;:!?])");
    private static final Pattern REPEATED_SPACES = Pattern.compile("[ \\t]{2,}");

    /**
     * @param sourceCount number of numbered sources in the prompt (valid ids are {@code 1..sourceCount})
     */
    public Extraction extract(String answer, int sourceCount) {
        if (answer == null || answer.isBlank()) {
            return new Extraction("", List.of(), 0);
        }
        String text = answer;
        Set<Integer> cited = new LinkedHashSet<>();
        int invalid = 0;
        Matcher matcher = MARKER.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        while (matcher.find()) {
            StringBuilder replacement = new StringBuilder();
            for (String part : SPLIT.split(matcher.group(1))) {
                int id = Integer.parseInt(part);
                if (id >= 1 && id <= sourceCount) {
                    cited.add(id);
                    replacement.append('[').append(id).append(']');
                } else {
                    invalid++;
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement.toString()));
        }
        matcher.appendTail(out);
        String cleaned = REPEATED_SPACES.matcher(out).replaceAll(" ");
        cleaned = SPACE_BEFORE_PUNCTUATION.matcher(cleaned).replaceAll("$1").trim();
        return new Extraction(cleaned, new ArrayList<>(cited), invalid);
    }

    /**
     * @param text            answer with canonical, valid markers only
     * @param citedIds        distinct valid source ids in order of first appearance
     * @param invalidMarkers  marker ids that pointed to no source and were removed
     */
    public record Extraction(String text, List<Integer> citedIds, int invalidMarkers) {
        public Extraction {
            citedIds = List.copyOf(citedIds);
        }
    }
}
