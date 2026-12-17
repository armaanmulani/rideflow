package com.rideshare.rideservice.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
@Profile("cloud")
public class CloudRideApiKeyInterceptor implements HandlerInterceptor {

    private final byte[] expectedApiKey;

    public CloudRideApiKeyInterceptor(@Value("${RIDE_API_KEY}") String apiKey) {
        if (apiKey.length() < 32) {
            throw new IllegalArgumentException("RIDE_API_KEY must be at least 32 characters");
        }
        this.expectedApiKey = apiKey.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler) throws Exception {
        String providedApiKey = request.getHeader("X-API-Key");
        if (providedApiKey != null && MessageDigest.isEqual(
                expectedApiKey, providedApiKey.getBytes(StandardCharsets.UTF_8))) {
            return true;
        }

        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Missing or invalid API key");
        return false;
    }
}
