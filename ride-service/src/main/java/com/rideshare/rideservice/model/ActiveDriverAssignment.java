package com.rideshare.rideservice.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "active_driver_assignments")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ActiveDriverAssignment {

    @Id
    @Column(name = "driver_id", nullable = false, updatable = false)
    private String driverId;

    @Column(name = "ride_id", nullable = false, unique = true, updatable = false)
    private String rideId;
}
