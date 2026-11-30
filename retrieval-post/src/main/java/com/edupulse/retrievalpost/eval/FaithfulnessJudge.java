package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.util.List;

/**
 * LLM-as-judge for answer faithfulness: splits an answer into factual claims and checks each one against the
 * passages the answer was generated from. Implementations throw {@link FaithfulnessJudgeException} when the judge
 * call fails or its verdict cannot be parsed.
 */
public interface FaithfulnessJudge {

    Verdict judge(String question, String answer, List<StitchedPassage> passages);

    /**
     * @param claims          factual claims found in the answer
     * @param supported       claims fully supported by the passages
     * @param unsupported     text of the claims that are not supported (for debugging the answer)
     */
    record Verdict(int claims, int supported, List<String> unsupported) {

        public Verdict {
            unsupported = unsupported == null ? List.of() : List.copyOf(unsupported);
        }

        /** Share of supported claims, {@code 0..1}. */
        public double score() {
            return claims == 0 ? 0.0 : (double) supported / claims;
        }
    }
}
