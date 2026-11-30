package com.edupulse.retrievalpre.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.pgvector.PgVectorFilterExpressionConverter;

/**
 * Checks the Spring AI filter expression built from a ValidatedFilter, and the
 * JSONPath that pgvector really receives for it.
 */
class ValidatedFilterExpressionTest {

    private final FilterParser parser = new FilterParser();
    private final PgVectorFilterExpressionConverter converter = new PgVectorFilterExpressionConverter();

    private static Map<String, String> params(String... keyValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private String toJsonPath(Map<String, String> params) {
        return jsonPathOf(parser.parse(params).toExpression());
    }

    // The converter returns "metadata::jsonb @@ '<jsonpath>'::jsonpath"; keep only <jsonpath>.
    private String jsonPathOf(Filter.Expression expression) {
        String sql = converter.convertExpression(expression);
        assertThat(sql).startsWith("metadata::jsonb @@ '").endsWith("'::jsonpath");
        return sql.substring("metadata::jsonb @@ '".length(), sql.length() - "'::jsonpath".length());
    }

    // ---------- Typed values ----------

    @Test
    void typedValuesUseBooleanAndIntegerTypes() {
        ValidatedFilter filter = parser.parse(params("is_latest", "TRUE", "page", "3,4", "version", "2", "doc_id", "x"));

        assertThat(filter.conditions().get(0).typedValues()).containsExactly(Boolean.TRUE);
        assertThat(filter.conditions().get(1).typedValues()).containsExactly(3, 4);
        assertThat(filter.conditions().get(2).typedValues()).containsExactly(2);
        assertThat(filter.conditions().get(3).typedValues()).containsExactly("x");
    }

    @Test
    void numbersAndBooleansAreNotQuotedInPgvectorQuery() {
        String jsonPath = toJsonPath(params("page", "3", "is_latest", "false"));

        assertThat(jsonPath)
                .contains("$.\"page\" == 3")
                .contains("$.\"is_latest\" == false")
                .doesNotContain("\"3\"")
                .doesNotContain("\"false\"");
    }

    @Test
    void textValuesStayQuoted() {
        String jsonPath = toJsonPath(params("doc_id", "kubectl-quick-reference"));

        assertThat(jsonPath).contains("$.\"doc_id\" == \"kubectl-quick-reference\"");
    }

    // ---------- Default is_latest == true ----------

    @Test
    void noFilterSearchesOnlyLatestVersions() {
        Filter.Expression expression = ValidatedFilter.defaultFilter().toExpression();

        assertThat(jsonPathOf(expression)).isEqualTo("$.\"is_latest\" == true");
    }

    @Test
    void filterWithoutVersionIsWrappedWithIsLatestTrue() {
        Filter.Expression expression = parser.parse(params("doc_id", "kubectl-quick-reference")).toExpression();

        assertThat(expression.type()).isEqualTo(Filter.ExpressionType.AND);
        assertThat(jsonPathOf(expression))
                .isEqualTo("$.\"doc_id\" == \"kubectl-quick-reference\" && $.\"is_latest\" == true");
    }

    @Test
    void orFilterIsGroupedBeforeAddingIsLatest() {
        ValidatedFilter filter = parser.parse(params("doc_id", "kubectl-quick-reference", "page", "3,4", "logic", "OR"));

        // The client still sees its 2 conditions; is_latest is only added to the query.
        assertThat(filter.conditions()).hasSize(2);
        assertThat(jsonPathOf(filter.toExpression()))
                .isEqualTo("($.\"doc_id\" == \"kubectl-quick-reference\" || ($.\"page\" == 3 || $.\"page\" == 4))"
                        + " && $.\"is_latest\" == true");
    }

    @Test
    void explicitIsLatestIsNotOverridden() {
        String jsonPath = toJsonPath(params("doc_id", "x", "is_latest", "false"));

        assertThat(jsonPath).isEqualTo("$.\"doc_id\" == \"x\" && $.\"is_latest\" == false");
    }

    @Test
    void explicitVersionDoesNotAddIsLatest() {
        String jsonPath = toJsonPath(params("doc_id", "x", "version", "1"));

        assertThat(jsonPath)
                .isEqualTo("$.\"doc_id\" == \"x\" && $.\"version\" == 1")
                .doesNotContain("is_latest");
    }

    @Test
    void specifiesVersionDetectsVersionFields() {
        assertThat(parser.parse(params("version", "2")).specifiesVersion()).isTrue();
        assertThat(parser.parse(params("is_latest", "true")).specifiesVersion()).isTrue();
        assertThat(parser.parse(params("source", "a.pdf")).specifiesVersion()).isFalse();
        assertThat(new ValidatedFilter(
                List.of(new ValidatedFilter.Condition(FilterField.PAGE, FilterOperator.EQ, List.of("1"))),
                FilterOperator.AND).specifiesVersion()).isFalse();
    }
}
