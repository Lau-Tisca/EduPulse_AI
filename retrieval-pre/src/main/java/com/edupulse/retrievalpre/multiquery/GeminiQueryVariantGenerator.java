package com.edupulse.retrievalpre.multiquery;

import java.util.Arrays;
import java.util.List;

import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/**
 * Asks gemini-3.5-flash-lite (spring.ai.google.genai.chat.model) for query variants, one per line.
 */
@Component
public class GeminiQueryVariantGenerator implements QueryVariantGenerator {

    private static final String SYSTEM_PROMPT = """
            You rewrite search queries for a Cloud, DevOps and Kubernetes documentation search engine.
            Write exactly %d different phrasings of the user's query that could find relevant passages.
            Keep every technical term, command and resource name. Do not answer the query.
            Output only the queries, one per line, without numbering, quotes or explanations.""";

    private final ChatModel chatModel;

    public GeminiQueryVariantGenerator(ChatModel chatModel) {
        this.chatModel = chatModel;
    }

    @Override
    public List<String> generate(String query, int count) {
        ChatResponse response = chatModel.call(new Prompt(List.of(
                new SystemMessage(SYSTEM_PROMPT.formatted(count)),
                new UserMessage(query))));
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return List.of();
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? List.of() : Arrays.asList(text.split("\\R"));
    }
}
