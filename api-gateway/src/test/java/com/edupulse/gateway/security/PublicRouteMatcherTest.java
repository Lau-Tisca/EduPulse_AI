package com.edupulse.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.edupulse.gateway.security.PublicRouteMatcher.AuthMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;

class PublicRouteMatcherTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "/actuator/health",
            "/actuator/health/liveness",
            "/actuator/health/readiness",
            "/ingest-static/actuator/health",
            "/ingest-dynamic/actuator/health",
            "/retrieval-pre/actuator/health",
            "/retrieval-post/actuator/health"
    })
    void publicHealthEndpointsMatchGetOnly(String path) {
        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.GET, path, path))
                .isEqualTo(AuthMode.PUBLIC_HEALTH);
        assertThat(PublicRouteMatcher.isPublic(HttpMethod.GET, path, path)).isTrue();
        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.POST, path, path))
                .isEqualTo(AuthMode.PROTECTED);
    }

    @Test
    void webhookEndpointMatchesPostOnly() {
        String path = "/ingest-dynamic/ingest/dynamic/webhook";
        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.POST, path, path))
                .isEqualTo(AuthMode.PUBLIC_WEBHOOK_HMAC);
        assertThat(PublicRouteMatcher.isPublic(HttpMethod.POST, path, path)).isTrue();

        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.GET, path, path))
                .isEqualTo(AuthMode.PROTECTED);
        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.PUT, path, path))
                .isEqualTo(AuthMode.PROTECTED);
        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.POST, path + "/extra", path + "/extra"))
                .isEqualTo(AuthMode.PROTECTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/actuator/info",
            "/ingest-static/actuator/info",
            "/ingest-static/ingest/static",
            "/ingest-dynamic/ingest/dynamic/url",
            "/ingest-dynamic/ingest/dynamic/versions/k8s-rbac",
            "/retrieval-pre/filters/validate",
            "/retrieval-pre/query/expand",
            "/retrieval-post/answer",
            "/retrieval-post/eval/run"
    })
    void businessAndNonHealthActuatorRoutesAreProtected(String path) {
        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.GET, path, path))
                .isEqualTo(AuthMode.PROTECTED);
        assertThat(PublicRouteMatcher.routeAuthMode(HttpMethod.POST, path, path))
                .isEqualTo(AuthMode.PROTECTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/ingest-dynamic/ingest/dynamic/webhook/../url",
            "/ingest-dynamic/ingest/dynamic/webhook%2f..%2furl",
            "/ingest-dynamic/ingest/dynamic/%2e%2e/url",
            "//actuator/health",
            "/actuator/health;jsessionid=123",
            "/actuator/health\\..\\info"
    })
    void traversalAndEncodedPathTricksNeverBypassAuth(String suspiciousPath) {
        assertThat(PublicRouteMatcher.isPublic(HttpMethod.GET, suspiciousPath, "/actuator/health")).isFalse();
        assertThat(PublicRouteMatcher.isPublic(HttpMethod.POST, suspiciousPath, PublicRouteMatcher.WEBHOOK_PATH)).isFalse();
        assertThat(PublicRouteMatcher.isPublic(HttpMethod.GET, suspiciousPath, suspiciousPath)).isFalse();
    }

    @Test
    void mismatchedRawAndNormalizedPathsAreProtected() {
        assertThat(PublicRouteMatcher.isPublic(
                HttpMethod.GET, "/actuator/./health", "/actuator/health")).isFalse();
        assertThat(PublicRouteMatcher.isPublic(null, "/actuator/health", "/actuator/health")).isFalse();
        assertThat(PublicRouteMatcher.isPublic(HttpMethod.GET, null, "/actuator/health")).isFalse();
    }
}
