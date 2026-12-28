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
| `DEMO_THROWAWAY_SIGNATURES=true` | Signing the framework agreement. The bank normally refuses to seal a document without a real signing certificate. This lets it use one it invents at start and forgets at stop, so the signed PDF proves nothing. |
| `DEMO_PASSKEY_DOMAIN` | Passkeys, for example `bank.example.com`. iOS also needs that domain to serve `/.well-known/apple-app-site-association` over https with the app's team and bundle IDs. |

An iPhone on the same Wi-Fi can use the bank over https. Put the computer's network name in
`DEMO_LAN_HOST` (on a Mac, `$(scutil --get LocalHostName).local`), run `python3 prepare.py` again, and
start with `DEMO_EDGE_BIND=0.0.0.0`. The app calls `https://<name>:8443/customer/v1` and must pin
`generated/tls/lan.crt`, because no public authority signed it. Everyone on that network can reach the
customer API, so do this only at home and with invented details. The admin console and Keycloak stay on
the computer itself.

## Seeing a sign-up that has only started

The console's Onboarding page lists customers, and a customer exists only after `POST /onboarding/start`.
The screens before that are on Onboarding, Conversion (`/onboarding/analytics`): the app reports each
step to `POST /onboarding/events`, and the analytics sink stores it in ClickHouse. A step is there about
a second later, but the page does not reload by itself, so press Refresh. The steps are anonymous; the
page counts sign-ups and does not name anyone.

## KYC after the questions

By default a customer is approved seconds after registering, before they answer anything. To see a case
wait and then move in the admin console, set both of these:

```bash
DEMO_KYC_AUTO_APPROVE=false
COMPOSE_PROFILES=kyc-after-answers
```

The accounts then stay pending until the customer sends the AML questions (`PUT /me/aml-profile`).
`kyc_after_answers.py` stands in for the member of staff who would check the identity document and the
address: it marks those two checks as passed and approves the case through the staff API, as
`demo-kyc-after-answers`. It is demo automation, not part of the bank, and it checks no document. Cases
that need enhanced due diligence, or that the bank's own screening did not pass, stay open. The admin
console shows them but has no button to approve them.

A bank started before this login existed needs a wipe (`down -v`) first, because Keycloak imports a
realm once.

## Size

The 26 containers of the first version together used about 7 GB of memory just after the journey, measured with
`docker stats` on a 16 GB machine. The analytics sink and ClickHouse add about 0.3 GB.

## How it differs from the platform

- **KYC and AML clear by themselves**, as in the sandbox, or after the questions (see above). Nobody
  checks a document. Use invented people only.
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
