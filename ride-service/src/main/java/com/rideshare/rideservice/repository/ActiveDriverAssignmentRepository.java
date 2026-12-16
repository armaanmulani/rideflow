package com.rideshare.rideservice.repository;

import com.rideshare.rideservice.model.ActiveDriverAssignment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ActiveDriverAssignmentRepository
        extends JpaRepository<ActiveDriverAssignment, String> {

    void deleteByRideId(String rideId);
}
