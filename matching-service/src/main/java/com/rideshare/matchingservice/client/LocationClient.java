package com.rideshare.matchingservice.client;

import com.rideshare.matchingservice.dto.NearByDriverResponse;
import com.rideshare.matchingfeignconfig.LocationFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(
        name = "location-service",
        url = "${location-service.url:http://localhost:8082}",
        configuration = LocationFeignConfiguration.class)
public interface LocationClient {

    @GetMapping("/api/v1/locations/drivers/nearby")
    List<NearByDriverResponse> findNearByDrivers(
            @RequestParam("latitude") double latitude,
            @RequestParam("longitude") double longitude,
            @RequestParam("radiusInKm") double radiusInKm);
}
