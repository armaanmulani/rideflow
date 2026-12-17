package com.rideshare.rideservice.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@Profile("cloud")
public class CloudRideApiSecurityConfig implements WebMvcConfigurer {

    private final CloudRideApiKeyInterceptor apiKeyInterceptor;

    public CloudRideApiSecurityConfig(CloudRideApiKeyInterceptor apiKeyInterceptor) {
        this.apiKeyInterceptor = apiKeyInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(apiKeyInterceptor)
                .addPathPatterns("/api/v1/rides/**");
    }
}
