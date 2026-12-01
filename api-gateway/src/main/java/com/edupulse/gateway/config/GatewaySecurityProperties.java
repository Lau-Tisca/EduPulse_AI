package com.edupulse.gateway.config;

import jakarta.annotation.PostConstruct;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Externalized security configuration for {@code api-gateway}.
 * Bound from {@code app.gateway.auth.*} ({@code APP_GATEWAY_AUTH_ENABLED},
 * {@code GATEWAY_API_KEY}, {@code APP_GATEWAY_API_KEY_HEADER}).
 */
@ConfigurationProperties(prefix = "app.gateway.auth")
public class GatewaySecurityProperties {

    private static final Logger log = LoggerFactory.getLogger(GatewaySecurityProperties.class);
    public static final String DEFAULT_HEADER_NAME = "X-API-Key";
    public static final int MIN_API_KEY_LENGTH = 16;

    private static final Set<String> DISALLOWED_PLACEHOLDERS = Set.of(
            "your_gateway_api_key",
            "changeme",
            "change-me",
            "placeholder",
            "secret"
    );

    private boolean enabled = true;
    private String apiKey = "";
    private String headerName = DEFAULT_HEADER_NAME;

    @PostConstruct
    void validateOnStartup() {
        if (headerName == null || headerName.isBlank()) {
            log.warn("app.gateway.auth.header-name is blank; falling back to '{}'", DEFAULT_HEADER_NAME);
            headerName = DEFAULT_HEADER_NAME;
        }
        if (!enabled) {
            log.warn("Gateway API-Key authentication is DISABLED (APP_GATEWAY_AUTH_ENABLED=false). Do not use in production.");
            return;
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "Gateway API-Key authentication is enabled but GATEWAY_API_KEY is empty. "
                            + "Set GATEWAY_API_KEY (min " + MIN_API_KEY_LENGTH + " chars, e.g. `openssl rand -hex 32`) "
                            + "or disable with APP_GATEWAY_AUTH_ENABLED=false.");
        }
        String trimmed = apiKey.trim();
        if (DISALLOWED_PLACEHOLDERS.contains(trimmed.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException(
                    "GATEWAY_API_KEY is set to a well-known placeholder value. "
                            + "Generate a unique secret (e.g. `openssl rand -hex 32`).");
        }
        if (trimmed.length() < MIN_API_KEY_LENGTH) {
            throw new IllegalStateException(
                    "GATEWAY_API_KEY must be at least " + MIN_API_KEY_LENGTH
                            + " characters long (generate with `openssl rand -hex 32`).");
        }
        log.info("Gateway API-Key authentication is ENABLED (header={})", headerName);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    public String getHeaderName() {
        return (headerName == null || headerName.isBlank()) ? DEFAULT_HEADER_NAME : headerName;
    }

    public void setHeaderName(String headerName) {
        this.headerName = headerName;
    }
}
