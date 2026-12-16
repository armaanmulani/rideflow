#!/usr/bin/env python3
"""Live integration smoke test for location -> Kafka matching -> ride lifecycle."""

import json
import os
import time
import urllib.error
import urllib.request
import uuid

LOCATION_URL = os.getenv("LOCATION_URL", "http://localhost:8082")
RIDE_URL = os.getenv("RIDE_URL", "http://localhost:8083")
TIMEOUT_SECONDS = float(os.getenv("MATCH_TIMEOUT_SECONDS", "30"))


def request(method, url, body=None):
    data = None if body is None else json.dumps(body).encode()
    headers = {} if body is None else {"Content-Type": "application/json"}
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            payload = response.read()
            if not payload:
                return response.status, None
            try:
                return response.status, json.loads(payload)
            except json.JSONDecodeError:
                return response.status, payload.decode(errors="replace")
    except urllib.error.HTTPError as error:
        detail = error.read().decode(errors="replace")
        raise RuntimeError(f"{method} {url} returned HTTP {error.code}: {detail}") from error


def main():
    run_id = uuid.uuid4().hex[:12]
    driver_id = f"integration-driver-{run_id}"
    rider_id = f"integration-rider-{run_id}"

    try:
        request("POST", f"{LOCATION_URL}/api/v1/locations/drivers/update", {
            "driverId": driver_id,
            "latitude": 12.9716,
            "longitude": 77.5946,
        })

        _, nearby = request(
            "GET",
            f"{LOCATION_URL}/api/v1/locations/drivers/nearby"
            "?latitude=12.9716&longitude=77.5946&radiusInKm=5",
        )
        nearby_driver_ids = {driver["driverId"] for driver in nearby}
        assert driver_id in nearby_driver_ids, (
            "Location service did not return the driver just registered"
        )

        started_at = time.perf_counter()
        _, ride = request("POST", f"{RIDE_URL}/api/v1/rides/request", {
            "riderId": rider_id,
            "pickupLatitude": 12.9716,
            "pickupLongitude": 77.5946,
            "pickupAddress": "Integration pickup",
            "dropLatitude": 12.9352,
            "dropLongitude": 77.6245,
            "dropAddress": "Integration drop",
        })
        ride_id = ride["id"]

        deadline = time.monotonic() + TIMEOUT_SECONDS
        while time.monotonic() < deadline:
            _, ride = request("GET", f"{RIDE_URL}/api/v1/rides/{ride_id}")
            if ride["status"] in ("ACCEPTED", "NO_DRIVERS_AVAILABLE"):
                break
            time.sleep(0.2)
        else:
            raise AssertionError(
                f"Ride {ride_id} did not reach a matching result: {ride['status']}"
            )

        assert ride["status"] == "ACCEPTED", f"Expected ACCEPTED, got {ride['status']}"
        assert ride["driverId"] in nearby_driver_ids, (
            f"Assigned driver was not returned by location service: {ride['driverId']}"
        )
        match_ms = (time.perf_counter() - started_at) * 1000
        _, match_metric = request("GET", f"{RIDE_URL}/actuator/metrics/rides.match.duration")

        request("PUT", f"{RIDE_URL}/api/v1/rides/{ride_id}/start")
        _, completed = request("PUT", f"{RIDE_URL}/api/v1/rides/{ride_id}/complete")
        assert completed["status"] == "COMPLETED", (
            f"Expected COMPLETED, got {completed['status']}"
        )

        print(json.dumps({
            "result": "PASS",
            "rideId": ride_id,
            "driverId": ride["driverId"],
            "matchDurationMs": round(match_ms, 2),
            "matchTimerCount": next(
                measurement["value"]
                for measurement in match_metric["measurements"]
                if measurement["statistic"] == "COUNT"
            ),
            "finalStatus": completed["status"],
        }, indent=2))
    finally:
        request("DELETE", f"{LOCATION_URL}/api/v1/locations/drivers/{driver_id}")


if __name__ == "__main__":
    main()
