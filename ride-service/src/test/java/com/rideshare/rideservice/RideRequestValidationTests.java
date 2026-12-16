package com.rideshare.rideservice;

import com.rideshare.rideservice.dto.RideRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RideRequestValidationTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void acceptsValidRideRequest() {
        RideRequest request = new RideRequest(
                "rider:1", 12.9716, 77.5946, "MG Road",
                12.9352, 77.6245, "Koramangala");

        assertTrue(validator.validate(request).isEmpty());
    }

    @Test
    void rejectsMissingAddressAndOutOfRangeCoordinates() {
        RideRequest request = new RideRequest(
                "rider:1", 91.0, 77.5946, " ",
                12.9352, 181.0, "Koramangala");

        assertEquals(3, validator.validate(request).size());
    }
}
