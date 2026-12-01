package com.edupulse.gateway.security;

import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpMethod;

/**
 * Strict matcher for public routes that bypass gateway API-Key authentication:
 * <ul>
 *   <li>Gateway &amp; downstream {@code GET /actuator/health} endpoints (Docker healthchecks and monitoring)</li>
 *   <li>{@code POST /ingest-dynamic/ingest/dynamic/webhook} (authenticated downstream via {@code X-Hub-Signature-256} HMAC)</li>
 * </ul>
 * Any path containing traversal sequences, encoded slashes/dots, matrix parameters, or duplicate slashes
 * is never treated as public.
 */
public final class PublicRouteMatcher {

    public static final String WEBHOOK_PATH = "/ingest-dynamic/ingest/dynamic/webhook";

    private static final Set<String> PUBLIC_HEALTH_PATHS = Set.of(
            "/actuator/health",
            "/actuator/health/liveness",
            "/actuator/health/readiness",
            "/ingest-static/actuator/health",
            "/ingest-dynamic/actuator/health",
            "/retrieval-pre/actuator/health",
            "/retrieval-post/actuator/health"
    );

    private PublicRouteMatcher() {
    }

    public static boolean isPublic(HttpMethod method, String rawPath, String pathWithinApplication) {
        return routeAuthMode(method, rawPath, pathWithinApplication) != AuthMode.PROTECTED;
    }

    public static AuthMode routeAuthMode(HttpMethod method, String rawPath, String pathWithinApplication) {
        if (method == null || rawPath == null || pathWithinApplication == null) {
            return AuthMode.PROTECTED;
        }
        if (hasSuspiciousPathTokens(rawPath) || hasSuspiciousPathTokens(pathWithinApplication)) {
            return AuthMode.PROTECTED;
        }
        if (!rawPath.equals(pathWithinApplication)) {
            return AuthMode.PROTECTED;
        }
        if (HttpMethod.GET.equals(method) && PUBLIC_HEALTH_PATHS.contains(pathWithinApplication)) {
            return AuthMode.PUBLIC_HEALTH;
        }
        if (HttpMethod.POST.equals(method) && WEBHOOK_PATH.equals(pathWithinApplication)) {
            return AuthMode.PUBLIC_WEBHOOK_HMAC;
        }
        return AuthMode.PROTECTED;
    }

    private static boolean hasSuspiciousPathTokens(String path) {
        if (path.isEmpty() || !path.startsWith("/")) {
            return true;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.contains("..")
                || lower.contains("//")
                || lower.contains("\\")
                || lower.contains(";")
                || lower.contains("\0")
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c")
                || lower.contains("%00");
    }

    public enum AuthMode {
        PUBLIC_HEALTH,
        PUBLIC_WEBHOOK_HMAC,
        PROTECTED
    }
}
