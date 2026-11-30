package com.edupulse.retrievalpost.eval;

import java.util.List;

/**
 * The golden evaluation set ({@code classpath:eval/golden-set.json}), see {@link GoldenSetLoader}.
 *
 * @param corpus    doc ids the in-scope questions are grounded in
 * @param questions in-scope questions (with relevance labels) and out-of-scope questions (expecting a refusal)
 */
public record GoldenSet(
        int version,
        String description,
        List<String> corpus,
        List<Question> questions
) {

    public GoldenSet {
        corpus = corpus == null ? List.of() : List.copyOf(corpus);
        questions = questions == null ? List.of() : List.copyOf(questions);
    }

    /**
     * One golden question.
     *
     * @param relevant        in-scope only: documents and 1-based pages that contain the answer
     * @param referenceAnswer in-scope only: human-written answer (documentation for reviewers)
     * @param expectedTopics  in-scope only: key terms a correct answer mentions ({@code topicCoverage})
     * @param category        out-of-scope only: {@code general} or {@code near-domain}
     * @param expectedAnswer  out-of-scope only: exactly {@code "I don’t know."}
     */
    public record Question(
            String id,
            String question,
            boolean inScope,
            List<Relevant> relevant,
            String referenceAnswer,
            List<String> expectedTopics,
            String category,
            String expectedAnswer
    ) {
        public Question {
            relevant = relevant == null ? List.of() : List.copyOf(relevant);
            expectedTopics = expectedTopics == null ? List.of() : List.copyOf(expectedTopics);
        }
    }

    /** Pages of one document that contain the answer (same numbering as the {@code page} chunk metadata). */
    public record Relevant(String docId, List<Integer> pages) {
        public Relevant {
            pages = pages == null ? List.of() : List.copyOf(pages);
        }
    }
}
