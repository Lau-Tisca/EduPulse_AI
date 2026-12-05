package com.edupulse.retrievalpre.acronym;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Story 3 / Task 3 — expands Cloud/DevOps/Kubernetes acronyms loaded from an
 * external YAML file (default {@code classpath:acronyms.yml}).
 *
 * "How does K8s HPA work" -> "How does K8s (Kubernetes) HPA (HorizontalPodAutoscaler) work"
 *
 * - The acronym is kept and the long form is added after it, so both spellings
 *   can match the documents.
 * - Matching is on whole words and ignores case ("k8s" works too).
 * - Unknown words are never changed.
 * - An acronym is expanded only once, and not at all if its long form is already
 *   in the query, so running the expander twice gives the same result.
 */
@Component
public class AcronymExpander {

    private static final Logger log = LoggerFactory.getLogger(AcronymExpander.class);

    // A "word": letters and digits only. Simple character class -> no backtracking, ReDoS-safe.
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9]+");

    // Lower-case acronym -> long form, e.g. "k8s" -> "Kubernetes".
    private final Map<String, String> dictionary;

    @Autowired
    public AcronymExpander(ResourceLoader resourceLoader,
                           @Value("${app.acronyms-resource:classpath:acronyms.yml}") String location) {
        this.dictionary = load(resourceLoader.getResource(location), location);
        log.info("Acronym dictionary loaded: {} entries from {}", dictionary.size(), location);
    }

    /** Package-private: used by tests to build an expander without a file. */
    AcronymExpander(Map<String, String> entries) {
        this.dictionary = validate(entries, "test");
    }

    public String expand(String query) {
        if (query == null || query.isBlank() || dictionary.isEmpty()) {
            return query;
        }
        String lowerQuery = query.toLowerCase(Locale.ROOT);
        Set<String> alreadyExpanded = new HashSet<>();

        StringBuilder result = new StringBuilder(query.length() + 64);
        Matcher matcher = WORD.matcher(query);
        int last = 0;
        while (matcher.find()) {
            String word = matcher.group();
            String key = keyOf(word);
            String longForm = key == null ? null : dictionary.get(key);

            result.append(query, last, matcher.end());
            last = matcher.end();

            if (longForm != null
                    && !alreadyExpanded.contains(key)
                    && !lowerQuery.contains(longForm.toLowerCase(Locale.ROOT))) {
                result.append(" (").append(longForm).append(')');
                alreadyExpanded.add(key);
            }
        }
        result.append(query, last, query.length());

        String expanded = result.toString();
        if (!alreadyExpanded.isEmpty()) {
            log.info("Acronyms expanded: {} -> query='{}'", alreadyExpanded, forLog(expanded));
        }
        return expanded;
    }

    /**
     * The dictionary key for a word, or null if it is not an acronym we know.
     * Exact match first (any case: "k8s", "K8s"). Then the plural "PVCs" -> "PVC", but only
     * when the acronym part is written in capitals and only a lower-case "s" is added,
     * so ordinary words ending in "s" (e.g. "cas", "pods") are never treated as plurals.
     */
    private String keyOf(String word) {
        String key = word.toLowerCase(Locale.ROOT);
        if (dictionary.containsKey(key)) {
            return key;
        }
        if (word.length() > 2 && word.endsWith("s")) {
            String base = word.substring(0, word.length() - 1);
            if (base.equals(base.toUpperCase(Locale.ROOT))) {
                String baseKey = base.toLowerCase(Locale.ROOT);
                return dictionary.containsKey(baseKey) ? baseKey : null;
            }
        }
        return null;
    }

    public Map<String, String> dictionary() {
        return dictionary;
    }

    private static Map<String, String> load(Resource resource, String location) {
        if (!resource.exists()) {
            throw new IllegalStateException("Acronyms file not found: " + location);
        }
        Object root;
        try (InputStream in = resource.getInputStream()) {
            // SafeConstructor: plain maps/strings only, no arbitrary Java objects from YAML.
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot read acronyms file: " + location, e);
        }
        if (!(root instanceof Map<?, ?> rootMap) || !(rootMap.get("acronyms") instanceof Map<?, ?> entries)) {
            throw new IllegalStateException("Acronyms file must contain an 'acronyms:' map: " + location);
        }
        Map<String, String> raw = new LinkedHashMap<>();
        entries.forEach((k, v) -> raw.put(String.valueOf(k), v == null ? null : String.valueOf(v)));
        return validate(raw, location);
    }

    // Skips entries that could never match (not a single word) or have no long form.
    private static Map<String, String> validate(Map<String, String> entries, String location) {
        Map<String, String> result = new LinkedHashMap<>();
        entries.forEach((acronym, longForm) -> {
            if (acronym == null || !WORD.matcher(acronym).matches()) {
                log.warn("Skipping acronym '{}' in {}: must be letters/digits only", acronym, location);
            } else if (longForm == null || longForm.isBlank()) {
                log.warn("Skipping acronym '{}' in {}: empty long form", acronym, location);
            } else {
                result.put(acronym.toLowerCase(Locale.ROOT), longForm.trim());
            }
        });
        return Map.copyOf(result);
    }

    private static String forLog(String text) {
        return text.replace('\n', ' ').replace('\r', ' ');
    }
}
