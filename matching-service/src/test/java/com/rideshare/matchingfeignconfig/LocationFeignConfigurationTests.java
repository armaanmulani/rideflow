package com.rideshare.matchingfeignconfig;

import feign.RequestTemplate;
import feign.RequestInterceptor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LocationFeignConfigurationTests {

    @Test
    void addsApiKeyHeaderToLocationRequests() {
        RequestInterceptor interceptor = new LocationFeignConfiguration()
                .locationApiKeyInterceptor("test-api-key");
        RequestTemplate request = new RequestTemplate();

        interceptor.apply(request);

        assertEquals(List.of("test-api-key"), request.headers().get("X-API-Key"));
    }

    @Test
    void omitsApiKeyHeaderWhenNoKeyIsConfigured() {
        RequestInterceptor interceptor = new LocationFeignConfiguration()
                .locationApiKeyInterceptor("");
        RequestTemplate request = new RequestTemplate();

        interceptor.apply(request);

        assertNull(request.headers().get("X-API-Key"));
    }
}
