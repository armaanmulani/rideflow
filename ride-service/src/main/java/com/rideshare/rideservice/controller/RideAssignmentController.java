package com.rideshare.rideservice.controller;

import com.rideshare.rideservice.service.RideService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/rides")
@RequiredArgsConstructor
public class RideAssignmentController {

    private final RideService rideService;

    @PostMapping("/{rideId}/drivers/{driverId}/assignment")
    public ResponseEntity<Void> reserveDriver(
            @PathVariable String rideId,
            @PathVariable String driverId) {
        rideService.reserveDriverForRide(rideId, driverId);
        return ResponseEntity.noContent().build();
    }
}
