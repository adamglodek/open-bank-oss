# Demo bank on one machine

The services behind the customer app, on Docker, without a Kubernetes cluster or a cloud account:
onboarding, a current account with an IBAN, a welcome bonus, payments approved on a device, and the
admin console.

## Run it

You need Docker, JDK 25, Node 22 or newer, and Python 3 with PyYAML.

```bash
cd openbank-infra/demo
python3 prepare.py      # secrets, login realms and policy, rendered into ./generated (gitignored)
./build.sh              # services, admin console and images; the first run downloads everything
docker compose --env-file generated/demo.env up -d
python3 journey.py      # walks the customer journey, ends with PASSED
```

| What | Where |
| --- | --- |
| Customer API (what the app calls) | http://localhost:8128/customer/v1 |
| Admin console | http://localhost:3000, user `admin@openbank.local`, password `ADMIN_USER_PASSWORD` in `generated/demo.env` |
| Keycloak | http://localhost:8080 |

`docker compose --env-file generated/demo.env down` stops the bank and keeps its data. Add `-v` to
wipe it, which is also needed after changing a realm template, because Keycloak imports a realm once.

## What the journey proves

`journey.py` uses only the customer API. Two customers onboard, their accounts open by themselves,
the welcome bonus arrives, a payment without a device approval is refused, the approved one settles,
and both balances change by the amount.

One step stands in for the app. After a passkey login the edge asks Keycloak for the customer's
session; the script makes that same call itself.

## Logging in from the app

Set these in the shell before `docker compose up`, or add them to `generated/demo.env`:

| Setting | Turns on |
| --- | --- |
| `DEMO_APPLE_BUNDLE_ID` | Sign in with Apple. Without it `/customer/v1/apple/*` answers 503. The bank must reach `appleid.apple.com`. |
| `DEMO_PASSKEY_DOMAIN` | Passkeys, for example `bank.example.com`. iOS also needs that domain to serve `/.well-known/apple-app-site-association` over https with the app's team and bundle IDs. |

An iPhone on the same Wi-Fi can use the bank when `DEMO_EDGE_BIND=0.0.0.0` is set. The app then calls
`http://<computer-name>.local:8128/customer/v1`. Everyone on that network can reach the customer API, and
the traffic is not encrypted, so use it only at home and with invented details. The admin console and
Keycloak stay on the computer itself.

## Size

All 26 containers together used about 7 GB of memory just after the journey, measured with
`docker stats` on a 16 GB machine.

## How it differs from the platform

- **KYC and AML clear by themselves**, as in the sandbox. Use invented people only.
- **Staff-side policy is advisory** (`AUTHZ_ENFORCE=false`). The customer edge enforces its own policy
  through OPA, and the services still ask for a valid token. The other services are not reachable
  from outside the compose network.
- **Calls between services are plain HTTP** inside that network, without mutual TLS.
- **No AI-assistant (MCP) access.** `prepare.py` leaves those clients out of the customer realm.
- **The admin console sends no error reports.** Its default address is the upstream project's server;
  `build.sh` replaces it.
- **The clearing scheme is the repository's simulator.** No payment leaves the machine.
- **Not running:** cards, SEPA, foreign exchange, lending, delegation and the other optional services.
  Their screens in the admin console show an error or stay empty.

Do not publish this stack to the internet as it is. It has no TLS and no rate limit in front of it.
