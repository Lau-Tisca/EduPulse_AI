package com.edupulse.retrievalpost.dto;

import java.util.List;

/**
 * Optional body of {@code POST /eval/run}.
 *
 * @param questionIds golden question ids to run (e.g. {@code ["kubectl-001", "oos-001"]}); {@code null} or empty
 *                    runs the whole golden set
 */
public record EvalRunRequest(List<String> questionIds) {
}
