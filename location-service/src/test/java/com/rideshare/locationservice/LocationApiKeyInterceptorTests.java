package com.rideshare.locationservice;

import com.rideshare.locationservice.config.LocationApiKeyInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocationApiKeyInterceptorTests {

    private static final String API_KEY = "test-api-key-that-is-at-least-32-characters";

    @Test
    void allowsRequestWithValidApiKey() throws Exception {
        LocationApiKeyInterceptor interceptor = new LocationApiKeyInterceptor(API_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", API_KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
    }

    @Test
    void rejectsMissingOrInvalidApiKey() throws Exception {
        LocationApiKeyInterceptor interceptor = new LocationApiKeyInterceptor(API_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertTrue(response.isCommitted());
        assertEquals(401, response.getStatus());
    }

    @Test
    void rejectsIncorrectApiKey() throws Exception {
        LocationApiKeyInterceptor interceptor = new LocationApiKeyInterceptor(API_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", "incorrect-api-key-that-is-at-least-32-characters");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
    }

    @Test
    void rejectsWeakApiKeyAtStartup() {
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new LocationApiKeyInterceptor("short"));
    }
}
