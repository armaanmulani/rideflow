package com.rideshare.matchingfeignconfig;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class LocationFeignConfiguration {

    @Bean
    RequestInterceptor locationApiKeyInterceptor(
            @Value("${LOCATION_API_KEY:}") String locationApiKey) {
        return requestTemplate -> {
            if (!locationApiKey.isBlank()) {
                requestTemplate.header("X-API-Key", locationApiKey);
            }
        };
    }
}
