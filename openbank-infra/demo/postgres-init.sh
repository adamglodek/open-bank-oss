#!/bin/sh
# One database per service, on one server.
set -eu
for name in accounts aml audit balances documents domestic_payments fraud keycloak kyc ledger loyalty \
  notifications onboarding parties products sanctions sca transactions; do
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres -c "CREATE DATABASE openbank_${name}"
done
