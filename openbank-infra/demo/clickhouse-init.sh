#!/bin/sh
# The analytics tables and views, from the service's own files, in version order. A plain directory
# mount would run V10 before V2.
set -eu
for file in $(ls /migrations/V*.sql | sort -t V -k 2 -V); do
  echo "applying ${file}"
  clickhouse-client --user "$CLICKHOUSE_USER" --password "$CLICKHOUSE_PASSWORD" --multiquery < "$file"
done
