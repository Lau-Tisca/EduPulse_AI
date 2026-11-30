package com.edupulse.retrievalpost.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.edupulse.retrievalpost.config.RetrievalPreProperties;
import java.net.SocketTimeoutException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class RetrievalPreClientTest {

    private static final String EXPAND_JSON = """
            {
              "raw": "Hi, how do I roll back K8s deployments?",
              "normalized": "how do I roll back K8s deployments",
              "expandedQuery": "how do I roll back K8s (Kubernetes) deployments",
              "variants": ["rollback a Kubernetes deployment", "undo a deployment rollout"],
              "multiQueryFallback": false,
              "retrievalQueries": ["how do I roll back K8s (Kubernetes) deployments",
                                   "rollback a Kubernetes deployment", "undo a deployment rollout"],
              "isLatestDefaultApplied": true,
              "results": [
                { "id": "c1", "text": "kubectl rollout undo deployment/frontend",
                  "metadata": { "doc_id": "kubectl-quick-reference", "page": 7, "chunk_index": 10, "is_latest": true },
                  "rrfScore": 0.049, "vectorScore": 0.81, "matchedQueries": 3 }
              ]
            }""";

    private MockRestServiceServer server;

    @SuppressWarnings("unchecked")
    private RetrievalPreClient client(String directUrl, LoadBalancerClient loadBalancer) {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        ObjectProvider<LoadBalancerClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(loadBalancer);
        return new RetrievalPreClient(builder.build(), provider,
                new RetrievalPreProperties(true, "retrieval-pre", directUrl, 8000));
    }

    @Test
    void postsQueryAndFiltersToTheEurekaInstanceAndReadsFusedCandidates() {
        LoadBalancerClient loadBalancer = mock(LoadBalancerClient.class);
        when(loadBalancer.choose("retrieval-pre")).thenReturn(
                new DefaultServiceInstance("pre-1", "retrieval-pre", "10.0.0.7", 8083, false));
        RetrievalPreClient client = client("", loadBalancer);
        server.expect(requestTo("http://10.0.0.7:8083/query/expand"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.query").value("Hi, how do I roll back K8s deployments?"))
                .andExpect(jsonPath("$.filters.doc_id").value("kubectl-quick-reference"))
                .andRespond(withSuccess(EXPAND_JSON, MediaType.APPLICATION_JSON));

        RetrievalPreClient.ExpandResponse response = client.expand("Hi, how do I roll back K8s deployments?",
                Map.of("doc_id", "kubectl-quick-reference"));

        server.verify();
        assertThat(response.expandedQuery()).contains("K8s (Kubernetes)");
        assertThat(response.retrievalQueries()).hasSize(3);
        assertThat(response.multiQueryFallback()).isFalse();
        RetrievalPreClient.Candidate candidate = response.results().getFirst();
        assertThat(candidate.id()).isEqualTo("c1");
        assertThat(candidate.vectorScore()).isEqualTo(0.81);
        assertThat(candidate.metadata()).containsEntry("doc_id", "kubectl-quick-reference");
    }

    @Test
    void directUrlSkipsEurekaAndOmitsEmptyFilters() {
        RetrievalPreClient client = client("http://localhost:8083", null);
        server.expect(requestTo("http://localhost:8083/query/expand"))
                .andExpect(content().json("{\"query\":\"q\"}"))
                .andRespond(withSuccess(EXPAND_JSON, MediaType.APPLICATION_JSON));

        assertThat(client.expand("q", Map.of()).results()).hasSize(1);
        server.verify();
    }

    @Test
    void badRequestIsRejectedWithTheRetrievalPreMessage() {
        RetrievalPreClient client = client("http://localhost:8083", null);
        server.expect(requestTo("http://localhost:8083/query/expand"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":400,\"error\":\"Bad Request\",\"message\":\"Unknown filter field: "
                                + "'password'\\n\",\"validFields\":[\"doc_id\"]}"));

        assertThatThrownBy(() -> client.expand("q", Map.of("password", "x")))
                .isInstanceOf(RetrievalPreRejectedException.class)
                .hasMessage("Unknown filter field: 'password'");
    }

    @Test
    void badRequestAcceptsProblemDetailAndFallsBackToAGenericMessage() {
        RetrievalPreClient client = client("http://localhost:8083", null);
        server.expect(requestTo("http://localhost:8083/query/expand"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"status\":400,\"detail\":\"query must not be blank\"}"));
        assertThatThrownBy(() -> client.expand(" ", null)).hasMessage("query must not be blank");

        RetrievalPreClient plain = client("http://localhost:8083", null);
        server.expect(requestTo("http://localhost:8083/query/expand"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("bad"));
        assertThatThrownBy(() -> plain.expand("q", null)).hasMessage("retrieval-pre rejected the request");
    }

    @Test
    void serverErrorTimeoutAndEmptyBodyAreUnavailable() {
        RetrievalPreClient client = client("http://localhost:8083", null);
        server.expect(requestTo("http://localhost:8083/query/expand")).andRespond(withServerError());
        assertThatThrownBy(() -> client.expand("q", null))
                .isInstanceOf(RetrievalPreUnavailableException.class)
                .hasMessageContaining("500");

        RetrievalPreClient timingOut = client("http://localhost:8083", null);
        server.expect(requestTo("http://localhost:8083/query/expand"))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));
        assertThatThrownBy(() -> timingOut.expand("q", null)).isInstanceOf(RetrievalPreUnavailableException.class);

        RetrievalPreClient emptyBody = client("http://localhost:8083", null);
        server.expect(requestTo("http://localhost:8083/query/expand"))
                .andRespond(withSuccess("{\"expandedQuery\":\"q\"}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> emptyBody.expand("q", null))
                .isInstanceOf(RetrievalPreUnavailableException.class)
                .hasMessageContaining("no results");
    }

    @Test
    void noRegisteredInstanceIsUnavailable() {
        LoadBalancerClient loadBalancer = mock(LoadBalancerClient.class);
        when(loadBalancer.choose("retrieval-pre")).thenReturn(null);

        assertThatThrownBy(() -> client("", loadBalancer).expand("q", null))
                .isInstanceOf(RetrievalPreUnavailableException.class)
                .hasMessageContaining("No retrieval-pre instance");
        assertThatThrownBy(() -> client("", null).expand("q", null))
                .isInstanceOf(RetrievalPreUnavailableException.class);
    }

    @Test
    void propertiesApplyDefaultsAndTrimTheUrl() {
        RetrievalPreProperties defaults = new RetrievalPreProperties(null, " ", null, -1);
        assertThat(defaults.enabled()).isTrue();
        assertThat(defaults.serviceId()).isEqualTo("retrieval-pre");
        assertThat(defaults.hasDirectUrl()).isFalse();
        assertThat(defaults.timeoutMs()).isEqualTo(RetrievalPreProperties.DEFAULT_TIMEOUT_MS);
        assertThat(new RetrievalPreProperties(true, null, " http://localhost:8083/ ", 100).url())
                .isEqualTo("http://localhost:8083");
    }
}
