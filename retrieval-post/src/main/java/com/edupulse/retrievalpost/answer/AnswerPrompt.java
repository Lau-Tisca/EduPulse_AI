package com.edupulse.retrievalpost.answer;

/**
 * The two messages sent to the chat model for one grounded answer.
 */
public record AnswerPrompt(String system, String user) {
}
