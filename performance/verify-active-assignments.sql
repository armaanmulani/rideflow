SELECT 'duplicate_active_reservation_drivers' AS check_name, COUNT(*) AS count
FROM (
    SELECT driver_id
    FROM active_driver_assignments
    GROUP BY driver_id
    HAVING COUNT(*) > 1
) AS duplicate_assignments
UNION ALL
SELECT 'duplicate_active_ride_drivers' AS check_name, COUNT(*) AS count
FROM (
    SELECT driver_id
    FROM rides
    WHERE status IN ('ACCEPTED', 'DRIVER_ARRIVING', 'RIDE_STARTED')
      AND driver_id IS NOT NULL
    GROUP BY driver_id
    HAVING COUNT(*) > 1
) AS duplicate_active_rides;

SELECT driver_id, ride_id
FROM active_driver_assignments
ORDER BY driver_id;
