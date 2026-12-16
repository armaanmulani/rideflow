package com.rideshare.rideservice.exception;

public class DriverAlreadyAssignedException extends RuntimeException {

    public DriverAlreadyAssignedException(String driverId) {
        super("Driver is already assigned to an active ride: " + driverId);
    }
}
