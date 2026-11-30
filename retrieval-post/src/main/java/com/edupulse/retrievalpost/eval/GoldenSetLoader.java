package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.config.RetrievalPostProperties;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads the golden set from {@code APP_EVAL_GOLDEN_SET_RESOURCE} (default {@code classpath:eval/golden-set.json})
 * and checks what the metrics rely on: non-empty unique ids and questions, and valid relevance labels (doc id and
 * positive pages) on every in-scope question. The file is read on every run, so a broken file fails the run instead of the service startup.
 */
@Component
public class GoldenSetLoader {

    private static final Logger log = LoggerFactory.getLogger(GoldenSetLoader.class);

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final ResourceLoader resourceLoader;
    private final String location;

    @Autowired
    public GoldenSetLoader(ResourceLoader resourceLoader, RetrievalPostProperties properties) {
        this(resourceLoader, properties.eval().goldenSetResource());
    }

    GoldenSetLoader(ResourceLoader resourceLoader, String location) {
        this.resourceLoader = resourceLoader;
        this.location = location;
    }

    public String location() {
        return location;
    }

    public GoldenSet load() {
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            throw new GoldenSetException("Golden set not found: " + location);
        }
        GoldenSet goldenSet;
        try (InputStream in = resource.getInputStream()) {
            goldenSet = MAPPER.readValue(in, GoldenSet.class);
        } catch (IOException | JacksonException ex) {
            throw new GoldenSetException("Golden set is not valid JSON: " + location, ex);
        }
        if (goldenSet == null) {
            throw new GoldenSetException("Golden set is empty: " + location);
        }
        validate(goldenSet);
        log.info("Golden set loaded: location={}, version={}, questions={}",
                location, goldenSet.version(), goldenSet.questions().size());
        return goldenSet;
    }

    private void validate(GoldenSet goldenSet) {
        if (goldenSet.questions().isEmpty()) {
            throw new GoldenSetException("Golden set has no questions: " + location);
        }
        Set<String> ids = new HashSet<>();
        for (GoldenSet.Question question : goldenSet.questions()) {
            if (question == null || isBlank(question.id()) || isBlank(question.question())) {
                throw new GoldenSetException("Golden set has a question without id or text: " + location);
            }
            if (!ids.add(question.id())) {
                throw new GoldenSetException("Duplicate golden question id: " + question.id());
            }
            if (question.inScope()) {
                validateRelevant(question);
            }
        }
    }

    /** Every label must be usable by {@link RetrievalMetrics}: a doc id and at least one positive 1-based page. */
    private static void validateRelevant(GoldenSet.Question question) {
        if (question.relevant().isEmpty()) {
            throw new GoldenSetException("In-scope golden question has no relevant pages: " + question.id());
        }
        for (GoldenSet.Relevant relevant : question.relevant()) {
            if (relevant == null || isBlank(relevant.docId()) || relevant.pages().isEmpty()
                    || relevant.pages().stream().anyMatch(page -> page == null || page < 1)) {
                throw new GoldenSetException("In-scope golden question has an invalid relevance label "
                        + "(blank docId, no pages or a page < 1): " + question.id());
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
