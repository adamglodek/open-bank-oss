#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
"""Walk the customer journey against the running demo stack, through the customer edge only.

Two customers onboard. The first gets a session, an open current account and the welcome bonus,
then approves a payment to the second with a device key. Every step prints what the bank answered;
the script exits non-zero at the first step that does not hold.

One step stands in for the phone app: it asks Keycloak for the customer's session with the edge's
own client, the way WebAuthnKeycloakClient does after a passkey ceremony.

Usage: python3 journey.py        (needs python3 and openssl, no packages)
"""

import base64
from decimal import Decimal
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

DEMO = Path(__file__).resolve().parent
EDGE = os.environ.get("DEMO_EDGE_URL", "http://localhost:8128") + "/customer/v1"
KEYCLOAK = os.environ.get("DEMO_KEYCLOAK_URL", "http://localhost:8080")
REALM = "openbank-customers"
WAIT_SECONDS = 120
AMOUNT = Decimal("250.00")
WELCOME_BONUS = Decimal("100000.00")

# Local calls must not go through an outbound proxy configured on the machine.
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def call(method, url, body=None, token=None, form=False, headers=None):
    headers = dict(headers or {})
    data = None
    if body is not None:
        data = (urllib.parse.urlencode(body) if form else json.dumps(body)).encode()
        headers["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with OPENER.open(request, timeout=30) as response:
            status, raw, reply_headers = response.status, response.read(), response.headers
    except urllib.error.HTTPError as error:
        status, raw, reply_headers = error.code, error.read(), error.headers
    try:
        parsed = json.loads(raw) if raw else None
    except ValueError:
        parsed = raw.decode(errors="replace")
    return status, parsed, reply_headers


def expect(result, *statuses):
    status, body, _ = result
    if status not in statuses:
        raise SystemExit(f"FAILED: expected HTTP {statuses}, got {status}: {body}")
    return body


def wait_for(what, probe):
    """Poll until probe returns a truthy value. The bank opens accounts and books money by event."""
    started = time.monotonic()
    while time.monotonic() - started < WAIT_SECONDS:
        found = probe()
        if found:
            print(f"   {what} after {time.monotonic() - started:.1f} s")
            return found
        time.sleep(1)
    raise SystemExit(f"FAILED: no {what} within {WAIT_SECONDS} s")


def edge_client_secret():
    for line in (DEMO / "generated" / "demo.env").read_text().splitlines():
        if line.startswith("EDGE_WEBAUTHN_CLIENT_SECRET="):
            return line.split("=", 1)[1]
    raise SystemExit("FAILED: run prepare.py first")


def session(party_id, name, email):
    """Create the customer's login and mint an openbank-app session for it."""
    client = {"client_id": "openbank-edge-webauthn", "client_secret": edge_client_secret()}
    token_url = f"{KEYCLOAK}/realms/{REALM}/protocol/openid-connect/token"
    grant = {"grant_type": "client_credentials", "scope": "kc-admin-api"}
    admin = expect(call("POST", token_url, client | grant, form=True), 200)["access_token"]
    first, last = name.split(" ", 1)
    user = {
        "username": email, "email": email, "emailVerified": True, "enabled": True,
        "firstName": first, "lastName": last, "attributes": {"party_id": [party_id]},
    }
    created = call("POST", f"{KEYCLOAK}/admin/realms/{REALM}/users", user, admin)
    expect(created, 201)
    exchange = {
        "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange",
        "requested_subject": created[2]["Location"].rsplit("/", 1)[1],
        "audience": "openbank-app",
        # The scopes the app asks for on top of the client's defaults.
        "scope": "offline_access sca:enroll-device sca:decide",
    }
    return expect(call("POST", token_url, client | exchange, form=True), 200)["access_token"]


def onboard(name, run):
    email = f"{name.split()[0].lower()}-{run}@example.com"
    draft_id = str(uuid.uuid4())
    draft = {"step": "AGREEMENT", "noticeVersion": "journey", "legalName": name, "email": email}
    expect(call("PUT", f"{EDGE}/onboarding/drafts/{draft_id}", draft), 204)
    body = {"partyType": "INDIVIDUAL", "legalName": name, "email": email, "draftId": draft_id}
    party_id = expect(call("POST", f"{EDGE}/onboarding/start", body), 201)["partyId"]
    print(f"   {name} registered as customer {party_id}")
    expect(call("PUT", f"{EDGE}/onboarding/drafts/{draft_id}", draft), 410)
    token = session(party_id, name, email)
    answers = {
        "purpose": ["EVERYDAY_BANKING"], "incomeSources": ["EMPLOYMENT"], "occupation": "EMPLOYED",
        "expectedMonthlyTurnover": "UP_TO_30K", "cashIntensive": False, "pep": {"isPep": False},
        "taxResidencies": ["CZ"], "usPerson": False, "truthful": True,
    }
    expect(call("PUT", f"{EDGE}/me/aml-profile", answers, token), 200)

    def active_current_account():
        body = expect(call("GET", f"{EDGE}/accounts", token=token), 200)
        accounts = body if isinstance(body, list) else body.get("data") or body.get("accounts") or []
        return next((a for a in accounts if a["accountType"] == "CURRENT" and a["status"] == "ACTIVE"), None)

    account = wait_for("active current account", active_current_account)
    print(f"   {account['accountNumber']}")
    return party_id, token, account


def booked(token, account):
    body = expect(call("GET", f"{EDGE}/balances/{account['id']}", token=token), 200, 404)
    rows = (body or {}).get("balances", [])
    return next((Decimal(str(r["bookedAmount"])) for r in rows if r["currency"] == "CZK"), None)


def czech_number(iban):
    """CZkk BBBB PPPPPP NNNNNNNNNN as the "prefix-number/bank" form a Czech payer types."""
    bank, prefix, number = iban[4:8], iban[8:14].lstrip("0"), iban[14:].lstrip("0")
    return f"{prefix}-{number}/{bank}" if prefix else f"{number}/{bank}"


class DeviceKey:
    """The P-256 key an iPhone keeps in the Secure Enclave, held in a temporary file here."""

    def __init__(self, directory):
        self.key = Path(directory) / "device.pem"
        self.credential_id = f"demo-{uuid.uuid4()}"
        self._openssl("ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", str(self.key))

    @staticmethod
    def _openssl(*args, stdin=None):
        return subprocess.run(["openssl", *args], input=stdin, check=True, capture_output=True).stdout

    def public_key(self):
        return base64.b64encode(self._openssl("ec", "-in", str(self.key), "-pubout", "-outform", "DER")).decode()

    def sign(self, payload):
        return base64.b64encode(self._openssl("dgst", "-sha256", "-sign", str(self.key), stdin=payload)).decode()


def approve(token, device, linking):
    """Raise a challenge bound to this amount and payee, and sign it on the device."""
    body = {"purpose": "PAYMENT_INITIATION", "preferredMethod": "PUSH_NOTIFICATION", "dynamicLinkingData": linking}
    challenge = expect(call("POST", f"{EDGE}/sca/challenges", body, token), 200, 201)["id"]
    fields = [challenge, "APPROVED", linking["amount"], linking["currency"], linking["creditorIban"], linking["reference"]]
    decision = {
        "credentialId": device.credential_id, "decision": "APPROVED",
        "signature": device.sign("|".join(fields).encode()),
    }
    expect(call("POST", f"{EDGE}/sca/challenges/{challenge}/decision", decision, token), 200, 201, 204)
    return challenge


def main():
    run = uuid.uuid4().hex[:8]
    print("1. Onboard two customers")
    party, token, account = onboard("Jana Novotná", run)
    _, payee_token, payee_account = onboard("Petr Dvořák", run)

    print("2. Welcome bonus")
    wait_for("welcome bonus", lambda: booked(token, account) == WELCOME_BONUS)
    wait_for("payee's welcome bonus", lambda: booked(payee_token, payee_account) == WELCOME_BONUS)

    print("3. Pay from the first customer to the second")
    creditor = czech_number(payee_account["accountNumber"])
    payment = {
        "debtorAccountId": account["id"], "amount": str(AMOUNT), "currency": "CZK",
        "creditorAccountNumber": creditor, "creditorName": "Petr Dvořák", "reference": "Demo dinner",
    }
    refused = call("POST", f"{EDGE}/domestic-payments", payment, token, headers={"Idempotency-Key": str(uuid.uuid4())})
    expect(refused, 403)
    print("   refused without a device approval, as it should be")
    with tempfile.TemporaryDirectory() as directory:
        device = DeviceKey(directory)
        enrol = {"credentialId": device.credential_id, "publicKey": device.public_key(), "algorithm": "ES256"}
        expect(call("POST", f"{EDGE}/sca/parties/{party}/devices", enrol, token), 200, 201)
        challenge = approve(token, device, {
            "amount": str(AMOUNT), "currency": "CZK", "creditorIban": creditor,
            "creditorName": "Petr Dvořák", "reference": "Demo dinner",
        })
    headers = {"Idempotency-Key": str(uuid.uuid4()), "X-SCA-Challenge-Id": challenge}
    created = expect(call("POST", f"{EDGE}/domestic-payments", payment, token, headers=headers), 201)
    print(f"   payment {created['id']} accepted as {created['status']}")

    def settled():
        status = expect(call("GET", f"{EDGE}/domestic-payments/{created['id']}", token=token), 200)["status"]
        if status in {"REJECTED", "FAILED", "CANCELLED"}:
            raise SystemExit(f"FAILED: payment ended {status}")
        return status == "SETTLED"

    wait_for("settlement", settled)

    print("4. Check the money moved")
    wait_for("payer's new balance", lambda: booked(token, account) == WELCOME_BONUS - AMOUNT)
    wait_for("payee's new balance", lambda: booked(payee_token, payee_account) == WELCOME_BONUS + AMOUNT)
    print("PASSED")


if __name__ == "__main__":
    main()
