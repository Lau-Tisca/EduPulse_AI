package com.edupulse.retrievalpost.answer;

/**
 * Calls the chat model for a grounded answer. Implementations throw {@link AnswerGenerationException} when the
 * model call fails or returns no text.
 */
public interface AnswerGenerator {

    String generate(AnswerPrompt prompt);

    /** Configured chat model name, reported in responses. */
    String modelName();
}
