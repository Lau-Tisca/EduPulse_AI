package com.edupulse.retrievalpre.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import com.edupulse.retrievalpre.normalize.QueryNormalizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class QueryControllerTest {

    private final QueryController controller = new QueryController(new QueryNormalizer());

    @Test
    void returnsRawAndNormalizedQuery() {
        Map<String, String> result = controller.normalize("Hi, can you please tell me how HPA works?");

        assertThat(result)
                .containsEntry("raw", "Hi, can you please tell me how HPA works?")
                .containsEntry("normalized", "how HPA works");
    }

    @Test
    void cleanQueryIsReturnedUnchanged() {
        Map<String, String> result = controller.normalize("What is a pod");

        assertThat(result).containsEntry("normalized", "What is a pod");
    }

    @Test
    void queryOfExactlyMaxLengthIsAccepted() {
        String q = "a".repeat(QueryController.MAX_QUERY_LENGTH);

        assertThat(controller.normalize(q)).containsEntry("raw", q);
    }

    @Test
    void leadingSpacesDoNotCutTheQuery() {
        // 600 spaces + 1000 chars passes validation (trimmed length 1000) and must not be cut to 400.
        String text = "b".repeat(QueryController.MAX_QUERY_LENGTH);
        String q = " ".repeat(600) + text;

        Map<String, String> result = controller.normalize(q);

        assertThat(result).containsEntry("raw", q).containsEntry("normalized", text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   \t  "})
    void blankQueryIsRejected(String q) {
        assertThatThrownBy(() -> controller.normalize(q))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("blank");
    }

    @Test
    void tooLongQueryIsRejected() {
        String q = "a".repeat(QueryController.MAX_QUERY_LENGTH + 1);

        assertThatThrownBy(() -> controller.normalize(q))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("at most 1000");
    }

    @Test
    void invalidQueryReturns400OverHttp() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new FilterExceptionHandler())
                .build();

        mvc.perform(get("/query/normalize").param("q", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("q must not be blank"));

        mvc.perform(get("/query/normalize").param("q", "a".repeat(1001)))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/query/normalize").param("q", "What is a pod?"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.normalized").value("What is a pod"));
    }
}
