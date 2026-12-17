package com.rideshare.rideservice;

import com.rideshare.rideservice.config.CloudRideApiKeyInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CloudRideApiKeyInterceptorTests {

    private static final String API_KEY = "test-api-key-that-is-at-least-32-characters";

    @Test
    void allowsRequestWithValidApiKey() throws Exception {
        CloudRideApiKeyInterceptor interceptor = new CloudRideApiKeyInterceptor(API_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", API_KEY);

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
    }

    @Test
    void rejectsMissingOrInvalidApiKey() throws Exception {
        CloudRideApiKeyInterceptor interceptor = new CloudRideApiKeyInterceptor(API_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
    }

    @Test
    void rejectsWeakApiKeyAtStartup() {
        assertThrows(IllegalArgumentException.class,
                () -> new CloudRideApiKeyInterceptor("short"));
    }
}
