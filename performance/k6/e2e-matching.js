import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const locationBase = __ENV.LOCATION_URL || 'http://localhost:8082';
const rideBase = __ENV.RIDE_URL || 'http://localhost:8083';
const vus = Number(__ENV.VUS || 5);
const driverCount = Number(__ENV.DRIVER_COUNT || vus);
const matchPollAttempts = Number(__ENV.MATCH_POLL_ATTEMPTS || 30);
const matchDuration = new Trend('ride_match_duration', true);
const acceptedRides = new Counter('rides_accepted');
const unmatchedRides = new Counter('rides_no_drivers_available');

export const options = {
  vus,
  duration: __ENV.DURATION || '1m',
  thresholds: {
    http_req_failed: ['rate<0.01'],
  },
};

export function setup() {
  const runId = __ENV.RUN_ID || `${Date.now()}-${Math.floor(Math.random() * 1000000)}`;
  for (let index = 0; index < driverCount; index += 1) {
    const response = http.post(
      `${locationBase}/api/v1/locations/drivers/update`,
      JSON.stringify({
        driverId: `k6-${runId}-driver-${index}`,
        latitude: 12.9716 + index * 0.0001,
        longitude: 77.5946,
      }),
      { headers: { 'Content-Type': 'application/json' } },
    );
    if (response.status !== 200) {
      throw new Error(`Could not seed driver ${index}: HTTP ${response.status}`);
    }
  }
  return { runId };
}

export default function (data) {
  const startedAt = Date.now();
  const request = http.post(
    `${rideBase}/api/v1/rides/request`,
    JSON.stringify({
      riderId: `k6-${data.runId}-rider-${__VU}-${__ITER}`,
      pickupLatitude: 12.9716,
      pickupLongitude: 77.5946,
      pickupAddress: 'K6 pickup',
      dropLatitude: 12.9352,
      dropLongitude: 77.6245,
      dropAddress: 'K6 drop',
    }),
    { headers: { 'Content-Type': 'application/json' }, tags: { name: 'ride_request' } },
  );

  if (!check(request, { 'ride request returns 201': (response) => response.status === 201 })) {
    return;
  }

  const rideId = request.json('id');
  if (!rideId) {
    check(null, { 'ride request has an id': () => false });
    return;
  }

  let status;
  for (let attempt = 0; attempt < matchPollAttempts; attempt += 1) {
    const response = http.get(`${rideBase}/api/v1/rides/${rideId}`);
    if (response.status !== 200) {
      continue;
    }
    status = response.json('status');
    if (status === 'ACCEPTED' || status === 'NO_DRIVERS_AVAILABLE') {
      break;
    }
    sleep(0.2);
  }

  if (status === 'NO_DRIVERS_AVAILABLE') {
    unmatchedRides.add(1);
    check(status, { 'ride reaches a terminal matching result': (value) => value === 'NO_DRIVERS_AVAILABLE' });
    return;
  }

  if (status !== 'ACCEPTED') {
    check(status, { 'ride is accepted before timeout': (value) => value === 'ACCEPTED' });
    return;
  }

  matchDuration.add(Date.now() - startedAt);
  acceptedRides.add(1);
  check(status, { 'ride is accepted': (value) => value === 'ACCEPTED' });

  const start = http.put(`${rideBase}/api/v1/rides/${rideId}/start`);
  check(start, { 'accepted ride starts': (response) => response.status === 200 });
  const complete = http.put(`${rideBase}/api/v1/rides/${rideId}/complete`);
  check(complete, { 'started ride completes': (response) => response.status === 200 });
}
