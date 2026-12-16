package com.rideshare.matchingservice.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

@FeignClient(name = "ride-assignment-service", url = "${ride-service.url:http://localhost:8083}")
public interface RideAssignmentClient {

    @PostMapping("/internal/rides/{rideId}/drivers/{driverId}/assignment")
    void reserveDriver(
            @PathVariable("rideId") String rideId,
            @PathVariable("driverId") String driverId);
}
