SELECT COUNT(*) AS duplicate_active_driver_count
FROM (
    SELECT driver_id
    FROM active_driver_assignments
    GROUP BY driver_id
    HAVING COUNT(*) > 1
) AS duplicate_assignments;

SELECT driver_id, ride_id
FROM active_driver_assignments
ORDER BY driver_id;
