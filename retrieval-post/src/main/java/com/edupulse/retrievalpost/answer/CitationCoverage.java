package com.edupulse.retrievalpost.answer;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Checks that every factual sentence of an answer carries at least one citation marker ({@code [n]}), as required
 * by the grounded-answer contract. Run on the text returned by {@link CitationExtractor}, so only valid markers
 * remain.
 * <p>
 * Segmentation rules (all regexes are bounded or linear, ReDoS-safe):
 * <ul>
 *   <li>Lines inside fenced code blocks ({@code ```}) are commands, not claims, and are skipped.</li>
 *   <li>List prefixes ({@code -}, {@code *}, {@code 1.}) are stripped; each list line is checked on its own.</li>
 *   <li>Sentences end at {@code . ! ?} followed by whitespace; common abbreviations ({@code e.g.}, {@code i.e.},
 *       {@code etc.}, {@code vs.}) do not end a sentence.</li>
 *   <li>Markers written right after the full stop ({@code Fact. [1]}) belong to the preceding sentence.</li>
 *   <li>Lead-in segments ending with {@code :} and segments without letters or digits are not claims.</li>
 * </ul>
 */
@Component
public class CitationCoverage {

    private static final Pattern MARKER = Pattern.compile("\\[\\d{1,3}]");
    private static final Pattern LEADING_MARKERS = Pattern.compile("^(?:\\[\\d{1,3}][ \\t]{0,3}){1,20}");
    private static final Pattern LIST_PREFIX = Pattern.compile("^[ \\t]{0,8}(?:[-*\\u2022]|\\d{1,2}[.)])[ \\t]+");
    private static final Pattern ABBREVIATION =
            Pattern.compile("\\b(e\\.g|i\\.e|etc|vs|approx|cf)\\.", Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])[ \\t]+");
    private static final Pattern HAS_WORD = Pattern.compile("[\\p{L}\\p{N}]");
    private static final char ABBREVIATION_DOT = '\u0000';

    /**
     * @return factual sentences that carry no citation marker (empty when the answer is fully cited)
     */
    public List<String> uncitedSentences(String answer) {
        List<String> uncited = new ArrayList<>();
        if (answer == null || answer.isBlank()) {
            return uncited;
        }
        boolean inFence = false;
        for (String rawLine : answer.split("\\R")) {
            if (rawLine.strip().startsWith("```")) {
                inFence = !inFence;
                continue;
            }
            if (inFence || rawLine.isBlank()) {
                continue;
            }
            String line = LIST_PREFIX.matcher(rawLine).replaceFirst("");
            line = protectAbbreviations(line);
            List<String> sentences = attachTrailingMarkers(SENTENCE_END.split(line.strip()));
            for (String sentence : sentences) {
                String restored = sentence.replace(ABBREVIATION_DOT, '.').strip();
                if (isClaim(restored) && !MARKER.matcher(restored).find()) {
                    uncited.add(restored);
                }
            }
        }
        return uncited;
    }

    private static String protectAbbreviations(String line) {
        Matcher matcher = ABBREVIATION.matcher(line);
        StringBuilder out = new StringBuilder(line.length());
        while (matcher.find()) {
            String protectedText = matcher.group(1).replace('.', ABBREVIATION_DOT) + ABBREVIATION_DOT;
            matcher.appendReplacement(out, Matcher.quoteReplacement(protectedText));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** Moves markers that open a segment ({@code "[1] Next…"}) to the end of the previous segment. */
    private static List<String> attachTrailingMarkers(String[] segments) {
        List<String> result = new ArrayList<>();
        for (String segment : segments) {
            Matcher leading = LEADING_MARKERS.matcher(segment);
            if (!result.isEmpty() && leading.find()) {
                int last = result.size() - 1;
                result.set(last, result.get(last) + " " + leading.group().strip());
                segment = segment.substring(leading.end());
            }
            if (!segment.isBlank()) {
                result.add(segment);
            }
        }
        return result;
    }

    private static boolean isClaim(String sentence) {
        String withoutMarkers = MARKER.matcher(sentence).replaceAll("").strip();
        return !withoutMarkers.endsWith(":") && HAS_WORD.matcher(withoutMarkers).find();
    }
}
