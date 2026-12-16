package com.rideshare.locationservice;

import com.rideshare.locationservice.dto.DriverLocationRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DriverLocationRequestValidationTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void acceptsValidDriverLocation() {
        DriverLocationRequest request = new DriverLocationRequest("driver:1", 12.9716, 77.5946);

        assertTrue(validator.validate(request).isEmpty());
    }

    @Test
    void rejectsMissingDriverIdAndOutOfRangeCoordinates() {
        DriverLocationRequest request = new DriverLocationRequest("", 91.0, 181.0);

        assertEquals(3, validator.validate(request).size());
    }
}
