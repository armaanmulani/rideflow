package com.rideshare.rideservice;

import com.rideshare.rideservice.event.RideRequestedEvent;
import com.rideshare.rideservice.exception.InvalidRideStateException;
import com.rideshare.rideservice.exception.RideNotFoundException;
import com.rideshare.rideservice.model.Ride;
import com.rideshare.rideservice.model.RideStatus;
import com.rideshare.rideservice.repository.RideRepository;
import com.rideshare.rideservice.service.RideService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class RideServiceLifecycleTests {

    private RideRepository rideRepository;
    private RideService rideService;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        rideRepository = mock(RideRepository.class);
        KafkaTemplate<String, RideRequestedEvent> kafkaTemplate = mock(KafkaTemplate.class);
        rideService = new RideService(rideRepository, kafkaTemplate);
    }

    @Test
    void assignsDriverOnlyToRideBeingMatched() {
        Ride ride = rideWithStatus(RideStatus.MATCHING);
        when(rideRepository.findById("ride-1")).thenReturn(Optional.of(ride));

        rideService.updateRideWithDriver("ride-1", "driver:1");

        assertEquals("driver:1", ride.getDriverId());
        assertEquals(RideStatus.ACCEPTED, ride.getStatus());
        verify(rideRepository).save(ride);
    }

    @Test
    void rejectsDuplicateDriverAssignment() {
        Ride ride = rideWithStatus(RideStatus.ACCEPTED);
        when(rideRepository.findById("ride-1")).thenReturn(Optional.of(ride));

        assertThrows(InvalidRideStateException.class,
                () -> rideService.updateRideWithDriver("ride-1", "driver:2"));

        verify(rideRepository, never()).save(any());
    }

    @Test
    void completesRideOnlyAfterItHasStarted() {
        Ride ride = rideWithStatus(RideStatus.RIDE_STARTED);
        ride.setEstimatedFare(125.5);
        when(rideRepository.findById("ride-1")).thenReturn(Optional.of(ride));

        rideService.completeRide("ride-1");

        assertEquals(RideStatus.COMPLETED, ride.getStatus());
        assertEquals(125.5, ride.getActualFare());
        assertNotNull(ride.getCompletedAt());
        verify(rideRepository).save(ride);
    }

    @Test
    void doesNotAllowCancellationAfterRideHasStarted() {
        Ride ride = rideWithStatus(RideStatus.RIDE_STARTED);
        when(rideRepository.findById("ride-1")).thenReturn(Optional.of(ride));

        assertThrows(InvalidRideStateException.class,
                () -> rideService.cancelRide("ride-1"));

        verify(rideRepository, never()).save(any());
    }

    @Test
    void marksRideWithoutAvailableDriversAsUnmatched() {
        Ride ride = rideWithStatus(RideStatus.MATCHING);
        when(rideRepository.findById("ride-1")).thenReturn(Optional.of(ride));

        rideService.markRideUnmatched("ride-1");

        assertEquals(RideStatus.NO_DRIVERS_AVAILABLE, ride.getStatus());
        verify(rideRepository).save(ride);
    }

    @Test
    void reportsMissingRideWithSpecificException() {
        when(rideRepository.findById("missing")).thenReturn(Optional.empty());

        assertThrows(RideNotFoundException.class,
                () -> rideService.startRide("missing"));
    }

    private Ride rideWithStatus(RideStatus status) {
        Ride ride = new Ride();
        ride.setId("ride-1");
        ride.setStatus(status);
        ride.setEstimatedFare(100.0);
        return ride;
    }
}
