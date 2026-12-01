package com.edupulse.gateway.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GatewaySecurityPropertiesTest {

    @Test
    void rejectsEmptyOrBlankKeyWhenAuthEnabled() {
        GatewaySecurityProperties props = new GatewaySecurityProperties();
        props.setEnabled(true);
        props.setApiKey("   ");

        assertThatThrownBy(props::validateOnStartup)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GATEWAY_API_KEY is empty");
    }

    @ParameterizedTest
    @ValueSource(strings = {"your_gateway_api_key", "YOUR_GATEWAY_API_KEY", "changeme", "ChangeMe", "placeholder"})
    void rejectsKnownPlaceholderKeys(String placeholder) {
        GatewaySecurityProperties props = new GatewaySecurityProperties();
        props.setEnabled(true);
        props.setApiKey(placeholder);

        assertThatThrownBy(props::validateOnStartup)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("placeholder");
    }

    @Test
    void rejectsShortKeyUnder16Chars() {
        GatewaySecurityProperties props = new GatewaySecurityProperties();
        props.setEnabled(true);
        props.setApiKey("short-key-12345");

        assertThatThrownBy(props::validateOnStartup)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 16");
    }

    @Test
    void acceptsStrongKeyOfAtLeast16Chars() {
        GatewaySecurityProperties props = new GatewaySecurityProperties();
        props.setEnabled(true);
        props.setApiKey("strong-random-gateway-key-0123456789");

        assertThatCode(props::validateOnStartup).doesNotThrowAnyException();
    }

    @Test
    void allowsEmptyKeyWhenAuthExplicitlyDisabled() {
        GatewaySecurityProperties props = new GatewaySecurityProperties();
        props.setEnabled(false);
        props.setApiKey("");

        assertThatCode(props::validateOnStartup).doesNotThrowAnyException();
    }
}
