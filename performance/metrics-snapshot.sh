#!/usr/bin/env bash
set -euo pipefail

ride_url="${RIDE_URL:-http://localhost:8083}"
location_url="${LOCATION_URL:-http://localhost:8082}"
matching_url="${MATCHING_URL:-http://localhost:8084}"

echo "== Docker resource snapshot =="
docker stats --no-stream --format 'table {{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}\t{{.MemPerc}}'

for service in "ride:$ride_url" "location:$location_url" "matching:$matching_url"; do
  name="${service%%:*}"
  url="${service#*:}"
  echo "== $name JVM heap used (MB) =="
  curl -fsS "$url/actuator/metrics/jvm.memory.used?tag=area:heap" |
    jq -r '.measurements[] | select(.statistic == "VALUE") | (.value / 1048576 | floor)'
  echo "== $name process CPU usage (0-1 ratio) =="
  curl -fsS "$url/actuator/metrics/process.cpu.usage" |
    jq -r '.measurements[] | select(.statistic == "VALUE") | .value'
done

echo "== Redis memory (bytes) =="
docker exec redis-geo redis-cli INFO memory | sed -n 's/^used_memory:/used_memory_bytes=/p'

echo "== Active assignment duplicate check (0 expected) =="
docker exec -i mysql-rideshare mysql -uroot -p"${MYSQL_PASSWORD:-root}" ride_db --batch --skip-column-names \
  < "$(dirname "$0")/verify-active-assignments.sql"
