package com.edupulse.retrievalpost.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.edupulse.retrievalpost.answer.AnswerService;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Guards the structure of {@code classpath:eval/golden-set.json} so edits cannot silently break the evaluation
 * harness (Task 4): size targets, unique ids, relevance labels for in-scope questions and the exact refusal string
 * for out-of-scope ones.
 */
class GoldenSetTest {

    private static JsonNode root;
    private static List<JsonNode> questions;

    @BeforeAll
    static void load() throws IOException {
        try (InputStream in = GoldenSetTest.class.getResourceAsStream("/eval/golden-set.json")) {
            assertThat(in).as("eval/golden-set.json on the classpath").isNotNull();
            root = JsonMapper.builder().build().readTree(in);
        }
        questions = root.get("questions").valueStream().toList();
    }

    @Test
    void meetsTheAgreedSizeTargets() {
        long outOfScope = questions.stream().filter(q -> !q.get("inScope").asBoolean()).count();

        assertThat(questions).hasSizeGreaterThanOrEqualTo(35);
        assertThat(outOfScope).isGreaterThanOrEqualTo(10);
    }

    @Test
    void idsAndQuestionsAreUniqueAndNonBlank() {
        Set<String> ids = new HashSet<>();
        Set<String> texts = new HashSet<>();
        for (JsonNode q : questions) {
            String id = q.get("id").asString();
            String text = q.get("question").asString();
            assertThat(id).isNotBlank();
            assertThat(text).isNotBlank();
            assertThat(ids.add(id)).as("duplicate id %s", id).isTrue();
            assertThat(texts.add(text.toLowerCase())).as("duplicate question %s", text).isTrue();
        }
    }

    @Test
    void inScopeQuestionsHaveRelevantPagesReferenceAnswerAndTopics() {
        Set<String> corpus = new HashSet<>();
        root.get("corpus").forEach(doc -> corpus.add(doc.asString()));

        questions.stream().filter(q -> q.get("inScope").asBoolean()).forEach(q -> {
            JsonNode relevant = q.get("relevant");
            assertThat(relevant).as("relevant of %s", q.get("id")).isNotNull();
            assertThat(relevant.isEmpty()).as("relevant of %s", q.get("id")).isFalse();
            relevant.forEach(r -> {
                assertThat(corpus).as("docId of %s", q.get("id")).contains(r.get("docId").asString());
                assertThat(r.get("pages").isEmpty()).isFalse();
                r.get("pages").forEach(page -> assertThat(page.asInt()).isPositive());
            });
            assertThat(q.get("referenceAnswer").asString()).isNotBlank();
            JsonNode topics = q.get("expectedTopics");
            assertThat(topics).as("expectedTopics of %s", q.get("id")).isNotNull();
            assertThat(topics.isArray() && !topics.isEmpty()).as("expectedTopics of %s is a non-empty array",
                    q.get("id")).isTrue();
            topics.forEach(topic -> assertThat(topic.isString() && !topic.asString().isBlank())
                    .as("topic %s of %s is a non-blank string", topic, q.get("id")).isTrue());
        });
    }

    @Test
    void outOfScopeQuestionsExpectTheExactRefusalString() {
        questions.stream().filter(q -> !q.get("inScope").asBoolean()).forEach(q -> {
            assertThat(q.get("expectedAnswer").asString()).isEqualTo(AnswerService.I_DONT_KNOW);
            assertThat(q.has("relevant")).as("out-of-scope %s has no relevant docs", q.get("id")).isFalse();
        });
    }
}
