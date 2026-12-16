package com.rideshare.rideservice;

import com.rideshare.rideservice.event.RideRequestedEvent;
import com.rideshare.rideservice.exception.DriverAlreadyAssignedException;
import com.rideshare.rideservice.exception.InvalidRideStateException;
import com.rideshare.rideservice.exception.RideNotFoundException;
import com.rideshare.rideservice.model.ActiveDriverAssignment;
import com.rideshare.rideservice.model.Ride;
import com.rideshare.rideservice.model.RideStatus;
import com.rideshare.rideservice.repository.ActiveDriverAssignmentRepository;
import com.rideshare.rideservice.repository.RideRepository;
import com.rideshare.rideservice.service.RideService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class RideServiceLifecycleTests {

    private RideRepository rideRepository;
    private ActiveDriverAssignmentRepository assignmentRepository;
    private SimpleMeterRegistry meterRegistry;
    private RideService rideService;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        rideRepository = mock(RideRepository.class);
        assignmentRepository = mock(ActiveDriverAssignmentRepository.class);
        KafkaTemplate<String, RideRequestedEvent> kafkaTemplate = mock(KafkaTemplate.class);
        meterRegistry = new SimpleMeterRegistry();
        rideService = new RideService(
                rideRepository, assignmentRepository, kafkaTemplate, meterRegistry);
    }

    @Test
    void assignsDriverOnlyToRideBeingMatched() {
        Ride ride = rideWithStatus(RideStatus.MATCHING);
        ride.setCreatedAt(LocalDateTime.now().minusNanos(150_000_000));
        when(rideRepository.findById("ride-1")).thenReturn(Optional.of(ride));

        rideService.updateRideWithDriver("ride-1", "driver:1");

        assertEquals("driver:1", ride.getDriverId());
        assertEquals(RideStatus.ACCEPTED, ride.getStatus());
        verify(rideRepository).save(ride);
        verify(assignmentRepository).saveAndFlush(
                new ActiveDriverAssignment("driver:1", "ride-1"));
        assertEquals(1, meterRegistry.timer("rides.match.duration", "outcome", "accepted")
                .count());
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
    void databaseUniquenessConflictRejectsConcurrentDriverAssignment() {
        Ride ride = rideWithStatus(RideStatus.MATCHING);
        when(rideRepository.findById("ride-1")).thenReturn(Optional.of(ride));
        when(assignmentRepository.saveAndFlush(any(ActiveDriverAssignment.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate driver assignment"));

        assertThrows(DriverAlreadyAssignedException.class,
                () -> rideService.reserveDriverForRide("ride-1", "driver:1"));

        verify(rideRepository, never()).save(ride);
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
        verify(assignmentRepository).deleteByRideId("ride-1");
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
