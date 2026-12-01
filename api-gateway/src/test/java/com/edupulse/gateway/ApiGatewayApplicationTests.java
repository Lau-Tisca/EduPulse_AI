package com.edupulse.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "app.gateway.auth.api-key=unit-test-gateway-key-01"
})
class ApiGatewayApplicationTests {

    @Test
    void contextLoads() {
    }
}
