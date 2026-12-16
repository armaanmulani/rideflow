package com.rideshare.matchingservice.service;

import com.rideshare.matchingservice.client.LocationClient;
import com.rideshare.matchingservice.client.RideAssignmentClient;
import com.rideshare.matchingservice.dto.NearByDriverResponse;
import com.rideshare.matchingservice.event.RideMatchFailedEvent;
import com.rideshare.matchingservice.event.RideMatchedEvent;
import com.rideshare.matchingservice.event.RideRequestedEvent;
import feign.FeignException;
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
    private static final String RIDE_MATCH_FAILED_TOPIC = "ride.match.failed";
    private static final double SEARCH_RADIUS_KM = 5.0;

    private final LocationClient locationClient;
    private final RideAssignmentClient rideAssignmentClient;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @KafkaListener(topics = "ride.requested", groupId = "${spring.kafka.consumer.group-id}")
    public void handleRideRequest(RideRequestedEvent event) {
        log.info("Matching ride {} near lat={}, lon={}",
                event.getRideId(), event.getPickupLatitude(), event.getPickupLongitude());

        List<NearByDriverResponse> drivers = locationClient.findNearByDrivers(
                event.getPickupLatitude(),
                event.getPickupLongitude(),
                SEARCH_RADIUS_KM);

        if (drivers == null) {
            throw new IllegalStateException(
                    "Location service returned no response for ride " + event.getRideId());
        }

        if (drivers.isEmpty()) {
            kafkaTemplate.send(RIDE_MATCH_FAILED_TOPIC, event.getRideId(),
                    new RideMatchFailedEvent(event.getRideId(), event.getRiderId(),
                            "No drivers found within " + SEARCH_RADIUS_KM + " km"));
            log.info("No nearby drivers found for ride {}; published match failure",
                    event.getRideId());
            return;
        }

        List<NearByDriverResponse> candidates = drivers.stream()
                .sorted(Comparator.comparingDouble(NearByDriverResponse::getDistanceInKm)
                        .thenComparing(NearByDriverResponse::getDriverId))
                .toList();

        for (NearByDriverResponse candidate : candidates) {
            try {
                rideAssignmentClient.reserveDriver(event.getRideId(), candidate.getDriverId());
            } catch (FeignException.Conflict ex) {
                log.info("Driver {} is already assigned; trying next candidate",
                        candidate.getDriverId());
                continue;
            }

            RideMatchedEvent matchedEvent = new RideMatchedEvent(
                    event.getRideId(),
                    event.getRiderId(),
                    candidate.getDriverId(),
                    candidate.getLatitude(),
                    candidate.getLongitude(),
                    candidate.getDistanceInKm());
            kafkaTemplate.send(RIDE_MATCHED_TOPIC, event.getRideId(), matchedEvent);
            log.info("Matched ride {} with driver {}",
                    event.getRideId(), candidate.getDriverId());
            return;
        }

        kafkaTemplate.send(RIDE_MATCH_FAILED_TOPIC, event.getRideId(),
                new RideMatchFailedEvent(event.getRideId(), event.getRiderId(),
                        "All nearby drivers are assigned to active rides"));
        log.info("No unassigned nearby drivers found for ride {}", event.getRideId());
    }
}
