import http from 'k6/http';
import { check } from 'k6';
import { Trend } from 'k6/metrics';

const locationBase = __ENV.LOCATION_URL || 'http://localhost:8082';
const geoLatency = new Trend('geo_search_duration', true);

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '1m',
  thresholds: {
    http_req_failed: ['rate<0.01'],
    checks: ['rate>0.99'],
  },
};

export default function () {
  const driverId = `k6-driver-${__VU}`;
  const latitude = 12.9716;
  const longitude = 77.5946;

  const update = http.post(
    `${locationBase}/api/v1/locations/drivers/update`,
    JSON.stringify({ driverId, latitude, longitude }),
    { headers: { 'Content-Type': 'application/json' }, tags: { name: 'driver_location_update' } },
  );
  check(update, { 'location update returns 200': (response) => response.status === 200 });

  const nearby = http.get(
    `${locationBase}/api/v1/locations/drivers/nearby?latitude=${latitude}&longitude=${longitude}&radiusInKm=5`,
    { tags: { name: 'nearby_driver_search' } },
  );
  geoLatency.add(nearby.timings.duration);
  check(nearby, {
    'nearby search returns 200': (response) => response.status === 200,
    'nearby search returns JSON array': (response) => {
      try {
        return Array.isArray(response.json());
      } catch (_) {
        return false;
      }
    },
  });
}
