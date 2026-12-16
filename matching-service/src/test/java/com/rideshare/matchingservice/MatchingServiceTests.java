package com.rideshare.matchingservice;

import com.rideshare.matchingservice.client.LocationClient;
import com.rideshare.matchingservice.dto.NearByDriverResponse;
import com.rideshare.matchingservice.event.RideMatchFailedEvent;
import com.rideshare.matchingservice.event.RideMatchedEvent;
import com.rideshare.matchingservice.event.RideRequestedEvent;
import com.rideshare.matchingservice.service.MatchingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class MatchingServiceTests {

    private LocationClient locationClient;
    private KafkaTemplate<String, Object> kafkaTemplate;
    private MatchingService matchingService;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        locationClient = mock(LocationClient.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        matchingService = new MatchingService(locationClient, kafkaTemplate);
    }

    @Test
    void choosesNearestDriverAndBreaksDistanceTiesByDriverId() {
        when(locationClient.findNearByDrivers(12.0, 77.0, 5.0))
                .thenReturn(List.of(
                        new NearByDriverResponse("driver:z", 12.1, 77.1, 1.2),
                        new NearByDriverResponse("driver:b", 12.2, 77.2, 0.8),
                        new NearByDriverResponse("driver:a", 12.3, 77.3, 0.8)));

        matchingService.handleRideRequest(rideRequest());

        verify(kafkaTemplate).send(eq("ride.matched"), eq("ride-1"),
                argThat(event -> event instanceof RideMatchedEvent matched
                        && matched.getDriverId().equals("driver:a")
                        && matched.getDistanceToPickupInKm() == 0.8));
        verify(kafkaTemplate, never()).send(eq("ride.match.failed"), anyString(), any());
    }

    @Test
    void publishesExplicitFailureWhenNoDriversAreNearby() {
        when(locationClient.findNearByDrivers(12.0, 77.0, 5.0)).thenReturn(List.of());

        matchingService.handleRideRequest(rideRequest());

        verify(kafkaTemplate).send(eq("ride.match.failed"), eq("ride-1"),
                argThat(event -> event instanceof RideMatchFailedEvent failed
                        && failed.getRideId().equals("ride-1")));
        verify(kafkaTemplate, never()).send(eq("ride.matched"), anyString(), any());
    }

    @Test
    void failsClearlyWhenLocationServiceReturnsNull() {
        when(locationClient.findNearByDrivers(12.0, 77.0, 5.0)).thenReturn(null);

        assertThrows(IllegalStateException.class,
                () -> matchingService.handleRideRequest(rideRequest()));

        verifyNoInteractions(kafkaTemplate);
    }

    private RideRequestedEvent rideRequest() {
        return new RideRequestedEvent("ride-1", "rider-1",
                12.0, 77.0, "Pickup", 13.0, 78.0, "Drop");
    }
}
