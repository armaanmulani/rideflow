package com.rideshare.rideservice.service;

import com.rideshare.rideservice.dto.RideRequest;
import com.rideshare.rideservice.dto.RideResponse;
import com.rideshare.rideservice.event.RideMatchedEvent;
import com.rideshare.rideservice.event.RideMatchFailedEvent;
import com.rideshare.rideservice.event.RideRequestedEvent;
import com.rideshare.rideservice.exception.InvalidRideStateException;
import com.rideshare.rideservice.exception.DriverAlreadyAssignedException;
import com.rideshare.rideservice.exception.RideNotFoundException;
import com.rideshare.rideservice.model.ActiveDriverAssignment;
import com.rideshare.rideservice.model.Ride;
import com.rideshare.rideservice.model.RideStatus;
import com.rideshare.rideservice.repository.ActiveDriverAssignmentRepository;
import com.rideshare.rideservice.repository.RideRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class RideService {

    private final RideRepository rideRepository;
    private final ActiveDriverAssignmentRepository activeDriverAssignmentRepository;
    private final KafkaTemplate<String, RideRequestedEvent> kafkaTemplate;
    private final MeterRegistry meterRegistry;

    private static final String RIDE_REQUESTED_TOPIC = "ride.requested";

    /*
     * create ride in DB with REQUESTED STATUS
     */

    public RideResponse requestRide(RideRequest rideRequest) {
        log.info("New ride request from rider: {}", rideRequest.getRiderId());

        // Step 1: save ride to database
        Ride ride = new Ride();
        ride.setId(UUID.randomUUID().toString());
        ride.setRiderId(rideRequest.getRiderId());
        ride.setPickupLatitude(rideRequest.getPickupLatitude());
        ride.setPickupLongitude(rideRequest.getPickupLongitude());
        ride.setPickupAddress(rideRequest.getPickupAddress());
        ride.setDropLatitude(rideRequest.getDropLatitude());
        ride.setDropLongitude(rideRequest.getDropLongitude());
        ride.setDropAddress(rideRequest.getDropAddress());
        ride.setStatus(RideStatus.MATCHING);
        ride.setEstimatedFare(calculateEstimatedFare(rideRequest));

        Ride savedRide = rideRepository.save(ride);

        // Step 2: publish event to kafka
        // matching service will consume this and find nearest driver

        RideRequestedEvent event = new RideRequestedEvent(
                savedRide.getId(),
                savedRide.getRiderId(),
                savedRide.getPickupLatitude(),
                savedRide.getPickupLongitude(),
                savedRide.getPickupAddress(),
                savedRide.getDropLatitude(),
                savedRide.getDropLongitude(),
                savedRide.getDropAddress()
        );

        kafkaTemplate.send(RIDE_REQUESTED_TOPIC, savedRide.getId(), event);
        log.info("RideRequestedEvent published to Kafka for ride: {}", savedRide.getId());

        return mapToResponse(savedRide);
    }

    @KafkaListener(topics = "ride.matched", groupId = "${spring.kafka.consumer.group-id}")
    @Transactional
    public void handleRideMatched(RideMatchedEvent event) {
        log.info("RideMatchedEvent received for ride: {}", event.getRideId());
        updateRideWithDriver(event.getRideId(), event.getDriverId());
    }

    @KafkaListener(topics = "ride.match.failed", groupId = "${spring.kafka.consumer.group-id}")
    public void handleRideMatchFailed(RideMatchFailedEvent event) {
        log.info("Ride match failed for ride {}: {}", event.getRideId(), event.getReason());
        markRideUnmatched(event.getRideId());
    }

    public void markRideUnmatched(String rideId) {
        Ride ride = findRide(rideId);
        if (ride.getStatus() != RideStatus.MATCHING) {
            throw new InvalidRideStateException(
                    "Ride cannot be marked unmatched. Current status: " + ride.getStatus());
        }

        ride.setStatus(RideStatus.NO_DRIVERS_AVAILABLE);
        rideRepository.save(ride);
    }

    @Transactional
    public void updateRideWithDriver(String rideId, String driverId) {
        reserveDriverForRide(rideId, driverId);
    }

    @Transactional
    public void reserveDriverForRide(String rideId, String driverId) {
        Ride ride = findRide(rideId);
        if (driverId == null || driverId.isBlank()) {
            throw new InvalidRideStateException("Driver Id is required to match a ride");
        }
        if (ride.getStatus() == RideStatus.ACCEPTED
                && driverId.equals(ride.getDriverId())) {
            return;
        }
        if (ride.getStatus() != RideStatus.MATCHING) {
            throw new InvalidRideStateException(
                    "Ride cannot be matched. Current status: " + ride.getStatus());
        }
        try {
            activeDriverAssignmentRepository.saveAndFlush(
                    new ActiveDriverAssignment(driverId, rideId));
        } catch (DataIntegrityViolationException ex) {
            throw new DriverAlreadyAssignedException(driverId);
        }

        ride.setDriverId(driverId);
        ride.setStatus(RideStatus.ACCEPTED);
        rideRepository.save(ride);
        if (ride.getCreatedAt() != null) {
            Duration matchDuration = Duration.between(ride.getCreatedAt(), LocalDateTime.now());
            if (!matchDuration.isNegative()) {
                meterRegistry.timer("rides.match.duration", "outcome", "accepted")
                        .record(matchDuration);
            }
        }
    }

    @Transactional
    public RideResponse startRide(String rideId) {
        Ride ride = findRide(rideId);
        if (ride.getStatus() != RideStatus.ACCEPTED) {
            throw new InvalidRideStateException(
                    "Ride cannot be started. Current status: " + ride.getStatus());
        }
        ride.setStatus(RideStatus.RIDE_STARTED);
        ride.setStartedAt(LocalDateTime.now());
        rideRepository.save(ride);
        return mapToResponse(ride);
    }

    @Transactional
    public RideResponse completeRide(String rideId) {
        Ride ride = findRide(rideId);
        if (ride.getStatus() != RideStatus.RIDE_STARTED) {
            throw new InvalidRideStateException(
                    "Ride cannot be completed. Current status: " + ride.getStatus());
        }
        ride.setStatus(RideStatus.COMPLETED);
        ride.setCompletedAt(LocalDateTime.now());
        ride.setActualFare(ride.getEstimatedFare());
        rideRepository.save(ride);
        activeDriverAssignmentRepository.deleteByRideId(rideId);
        return mapToResponse(ride);
    }

    @Transactional
    public RideResponse cancelRide(String rideId) {
        Ride ride = findRide(rideId);
        if (ride.getStatus() != RideStatus.REQUESTED
                && ride.getStatus() != RideStatus.MATCHING
                && ride.getStatus() != RideStatus.ACCEPTED
                && ride.getStatus() != RideStatus.DRIVER_ARRIVING) {
            throw new InvalidRideStateException(
                    "Ride cannot be cancelled. Current status: " + ride.getStatus());
        }
        ride.setStatus(RideStatus.CANCELLED);
        rideRepository.save(ride);
        activeDriverAssignmentRepository.deleteByRideId(rideId);
        return mapToResponse(ride);
    }

    public RideResponse getRideById(String rideId) {
        Ride ride = findRide(rideId);
        return mapToResponse(ride);
    }

    private Ride findRide(String rideId) {
        return rideRepository.findById(rideId)
                .orElseThrow(() -> new RideNotFoundException(rideId));
    }

    public List<RideResponse> getRidesByRiderId(String riderId) {
        return rideRepository.findByRiderIdOrderByCreatedAtDesc(riderId)
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    private double calculateEstimatedFare(RideRequest request) {
        // simplified haversine distance calculation
        double lat1 = Math.toRadians(request.getPickupLatitude());
        double lat2 = Math.toRadians(request.getDropLatitude());

        double lon1 = Math.toRadians(request.getPickupLongitude());
        double lon2 = Math.toRadians(request.getDropLongitude());

        double dLat = lat2 - lat1;
        double dLon = lon2 - lon1;

        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(lat1) * Math.cos(lat2)
                * Math.pow(Math.sin(dLon / 2), 2);

        double c = 2 * Math.asin(Math.sqrt(a));
        double distanceInKm = 6371 * c;

        // base fare: 50Rs + 12Rs / Km
        double fare = 50 + (distanceInKm * 12);
        return Math.round(fare * 100.0) / 100.0;
    }

    private RideResponse mapToResponse(Ride ride) {

        return new RideResponse(
                ride.getId(),
                ride.getRiderId(),
                ride.getDriverId(),
                ride.getPickupLatitude(),
                ride.getPickupLongitude(),
                ride.getPickupAddress(),
                ride.getDropLatitude(),
                ride.getDropLongitude(),
                ride.getDropAddress(),
                ride.getStatus(),
                ride.getEstimatedFare(),
                ride.getActualFare(),
                ride.getCreatedAt(),
                ride.getUpdatedAt(),
                ride.getStartedAt(),
                ride.getCompletedAt()
        );
    }

}
