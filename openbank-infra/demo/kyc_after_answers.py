#!/usr/bin/env python3
"""Demo automation, not part of the bank: approves KYC once the customer has answered the AML questions.

It stands in for the member of staff who would check the identity document and the address, and it
works through the same staff API, under its own login so the case shows who approved it. It leaves a
case open when the customer has not answered yet, when the answers need enhanced due diligence, or
when the bank's own sanctions and PEP screening is anything but passed.
"""

import json
import os
import time
import urllib.error
import urllib.parse
import urllib.request

KYC = os.environ["KYC_SERVICE_URL"] + "/api/v1/kyc/cases"
PARTIES = os.environ["PARTY_SERVICE_URL"] + "/api/v1/parties"
TOKEN_URL = os.environ["TOKEN_URL"]
CLIENT_ID = "demo-kyc-after-answers"
STAND_IN_CHECKS = {"IDENTITY", "ADDRESS"}
NOTE = "Demo automation: no document was checked"
PAGE_SIZE = 100


def login():
    form = {
        "grant_type": "client_credentials",
        "client_id": CLIENT_ID,
        "client_secret": os.environ["KYC_AFTER_ANSWERS_CLIENT_SECRET"],
    }
    with urllib.request.urlopen(TOKEN_URL, urllib.parse.urlencode(form).encode(), timeout=10) as response:
        return json.load(response)["access_token"]


def call(token, method, url, body=None):
    request = urllib.request.Request(url, method=method, data=None if body is None else json.dumps(body).encode())
    request.add_header("Authorization", f"Bearer {token}")
    request.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.load(response)


def waiting_cases(token):
    found = []
    # UNDER_REVIEW as well, so that a run stopped between the checks and the approval is finished.
    for status in ("OPEN", "UNDER_REVIEW"):
        page = 0
        while True:
            answer = call(token, "GET", f"{KYC}?status={status}&page={page}&size={PAGE_SIZE}")
            found += answer["items"]
            page += 1
            if page * PAGE_SIZE >= answer["total"]:
                break
    return found


def may_approve(case, profile):
    checks = {check["checkType"]: check["status"] for check in case["checks"]}
    return (
        profile is not None
        and profile["reviewStatus"] == "STANDARD"
        and STAND_IN_CHECKS <= checks.keys()
        and {"SANCTIONS_SCREENING", "PEP_SCREENING"} <= checks.keys()
        and all(
            status == "PASSED" or (kind in STAND_IN_CHECKS and status == "PENDING")
            for kind, status in checks.items()
        )
    )


def aml_profile(token, party_id):
    try:
        return call(token, "GET", f"{PARTIES}/{party_id}/aml-profile")
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise


def approve(token, case):
    for check in case["checks"]:
        if check["status"] == "PENDING":
            call(token, "PUT", f"{KYC}/{case['id']}/checks/{check['checkType']}", {"status": "PASSED", "result": NOTE})
    call(token, "POST", f"{KYC}/{case['id']}/approve", {"reason": NOTE})
    print(f"approved case {case['id']}", flush=True)


def main():
    while True:
        try:
            token = login()
            for case in waiting_cases(token):
                if may_approve(case, aml_profile(token, case["partyId"])):
                    approve(token, case)
        except (OSError, ValueError) as error:
            # The services may still be starting or restarting. Say so and try again.
            print(f"retrying: {error}", flush=True)
        time.sleep(3)


if __name__ == "__main__":
    main()
