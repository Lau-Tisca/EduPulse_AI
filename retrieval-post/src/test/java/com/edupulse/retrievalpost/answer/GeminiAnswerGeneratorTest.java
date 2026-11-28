package com.edupulse.retrievalpost.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

class GeminiAnswerGeneratorTest {

    private final ChatModel chatModel = mock(ChatModel.class);
    private final GeminiAnswerGenerator generator = new GeminiAnswerGenerator(chatModel, "gemini-3.5-flash-lite");

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void sendsSystemAndUserMessagesAndReturnsTrimmedText() {
        when(chatModel.call(any(Prompt.class))).thenReturn(response("  A Pod is ... [1].  \n"));

        String answer = generator.generate(new AnswerPrompt("system rules", "Sources: {x}\nQuestion: q"));

        assertThat(answer).isEqualTo("A Pod is ... [1].");
        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        assertThat(captor.getValue().getInstructions())
                .extracting(message -> message.getMessageType())
                .containsExactly(MessageType.SYSTEM, MessageType.USER);
        assertThat(captor.getValue().getInstructions().get(1).getText()).isEqualTo("Sources: {x}\nQuestion: q");
        assertThat(generator.modelName()).isEqualTo("gemini-3.5-flash-lite");
    }

    @Test
    void wrapsModelErrors() {
        when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("429 quota"));

        assertThatThrownBy(() -> generator.generate(new AnswerPrompt("s", "u")))
                .isInstanceOf(AnswerGenerationException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    void emptyAnswerIsAFailure() {
        when(chatModel.call(any(Prompt.class))).thenReturn(response("   "));

        assertThatThrownBy(() -> generator.generate(new AnswerPrompt("s", "u")))
                .isInstanceOf(AnswerGenerationException.class)
                .hasMessageContaining("empty");
    }

    @Test
    void missingResultIsAFailure() {
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of()));

        assertThatThrownBy(() -> generator.generate(new AnswerPrompt("s", "u")))
                .isInstanceOf(AnswerGenerationException.class);
    }
}
