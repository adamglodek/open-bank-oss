#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
#
# Build every service the demo compose file names, the admin console, and their images.
# Needs JDK 25, Node 22 or newer, and Docker. Run prepare.py first.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
root="$(cd ../.. && pwd)"

# The compose file is the only list of services: read the modules from their build contexts.
tasks=()
while IFS= read -r module; do
  tasks+=(":${module}:quarkusBuild")
done < <(grep -oE 'openbank-[a-z-]+/build/quarkus-app' docker-compose.yml | cut -d/ -f1 | sort -u)

SOURCE_COMMIT="$(git -C "$root" rev-parse HEAD)"
export SOURCE_COMMIT
# The payment worker registers under the commit it was built from, so record that commit.
sed -i.bak "s/^DEMO_BUILD_ID=.*/DEMO_BUILD_ID=${SOURCE_COMMIT}/" generated/demo.env && rm generated/demo.env.bak
# The analytics sink picks its warehouse when it is built; without this it only writes a log.
export ANALYTICS_SINK_TYPE=clickhouse
(cd "$root" && ./gradlew "${tasks[@]}" -Dquarkus.package.jar.type=fast-jar --max-workers=4)

(
  cd "$root/openbank-admin-ui"
  npm ci --legacy-peer-deps --no-audit --no-fund
  npm run prebuild:image
  for artifact in governance catalog service-graph security-graph; do
    node "scripts/generate-${artifact}.mjs" --repo "$root" --out "${artifact}.json"
  done
  # Next.js fixes NEXT_PUBLIC_* at build time. Without an error-report address the build falls back
  # to the upstream project's own server, so point it at a closed local port instead.
  NEXT_PUBLIC_GLITCHTIP_DSN=http://disabled@127.0.0.1:9/1 \
    NEXT_PUBLIC_KEYCLOAK_URL="${DEMO_KEYCLOAK_URL:-http://localhost:8080}" \
    NEXT_TELEMETRY_DISABLED=1 NEXT_STANDALONE=true npm run build --ignore-scripts
)

docker compose --env-file generated/demo.env build
