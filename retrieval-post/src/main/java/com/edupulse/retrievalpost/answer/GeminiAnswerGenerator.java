package com.edupulse.retrievalpost.answer;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * {@link AnswerGenerator} backed by the Google AI Studio chat model ({@code gemini-3.5-flash-lite} by default,
 * configured through {@code spring.ai.google.genai.chat.*}). Messages are sent as-is, without template rendering,
 * so braces in retrieved text cannot break the prompt.
 */
@Component
public class GeminiAnswerGenerator implements AnswerGenerator {

    private static final Logger log = LoggerFactory.getLogger(GeminiAnswerGenerator.class);

    private final ChatModel chatModel;
    private final String modelName;

    public GeminiAnswerGenerator(ChatModel chatModel,
                                 @Value("${spring.ai.google.genai.chat.model:gemini-3.5-flash-lite}") String modelName) {
        this.chatModel = chatModel;
        this.modelName = modelName;
    }

    @Override
    public String generate(AnswerPrompt prompt) {
        long startedAt = System.nanoTime();
        ChatResponse response;
        try {
            response = chatModel.call(new Prompt(List.of(
                    new SystemMessage(prompt.system()),
                    new UserMessage(prompt.user()))));
        } catch (RuntimeException ex) {
            log.warn("Answer generation failed: model={}, error={}", modelName, ex.toString());
            throw new AnswerGenerationException("Chat model call failed", ex);
        }
        String text = textOf(response);
        if (text == null || text.isBlank()) {
            log.warn("Answer generation returned no text: model={}", modelName);
            throw new AnswerGenerationException("Chat model returned an empty answer");
        }
        log.info("Answer generated: model={}, answerChars={}, latencyMs={}",
                modelName, text.length(), (System.nanoTime() - startedAt) / 1_000_000);
        return text.trim();
    }

    @Override
    public String modelName() {
        return modelName;
    }

    private static String textOf(ChatResponse response) {
        if (response == null) {
            return null;
        }
        Generation generation = response.getResult();
        if (generation == null) {
            return null;
        }
        AssistantMessage output = generation.getOutput();
        return output == null ? null : output.getText();
    }
}
