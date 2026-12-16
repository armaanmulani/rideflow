package com.rideshare.matchingservice.service;

import com.rideshare.matchingservice.client.LocationClient;
import com.rideshare.matchingservice.dto.NearByDriverResponse;
import com.rideshare.matchingservice.event.RideMatchedEvent;
import com.rideshare.matchingservice.event.RideRequestedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class MatchingService {

    private static final String RIDE_MATCHED_TOPIC = "ride.matched";
    private static final double SEARCH_RADIUS_KM = 5.0;

    private final LocationClient locationClient;
    private final KafkaTemplate<String, RideMatchedEvent> kafkaTemplate;

    @KafkaListener(topics = "ride.requested", groupId = "matching-service-group")
    public void handleRideRequest(RideRequestedEvent event) {
        log.info("Matching ride {} near lat={}, lon={}",
                event.getRideId(), event.getPickupLatitude(), event.getPickupLongitude());

        List<NearByDriverResponse> drivers = locationClient.findNearByDrivers(
                event.getPickupLatitude(),
                event.getPickupLongitude(),
                SEARCH_RADIUS_KM);

        if (drivers == null || drivers.isEmpty()) {
            log.warn("No nearby drivers found for ride {}", event.getRideId());
            return;
        }

        NearByDriverResponse bestDriver = drivers.stream()
                .min(Comparator.comparingDouble(NearByDriverResponse::getDistanceInKm))
                .orElseThrow();

        RideMatchedEvent matchedEvent = new RideMatchedEvent(
                event.getRideId(),
                event.getRiderId(),
                bestDriver.getDriverId(),
                bestDriver.getLatitude(),
                bestDriver.getLongitude(),
                bestDriver.getDistanceInKm());

        kafkaTemplate.send(RIDE_MATCHED_TOPIC, event.getRideId(), matchedEvent);
        log.info("Matched ride {} with driver {}",
                event.getRideId(), bestDriver.getDriverId());
    }
}
