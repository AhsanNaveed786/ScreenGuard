"""Black-box test of a running ScreenGuard API using disposable accounts and a simulated phone."""

import argparse
import hashlib
import json
import secrets
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def main(base):
    def api(method, path, body=None, headers=None, status=200):
        req = Request(
            base.rstrip("/") + path,
            method=method,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Content-Type": "application/json", **(headers or {})},
        )
        try:
            response = urlopen(req, timeout=90)
        except HTTPError as exc:
            response = exc
        with response:
            raw = response.read()
            assert response.status == status, (path, response.status, raw[:500])
            return json.loads(raw) if raw else None

    def parent():
        creds = {
            "email": uuid.uuid4().hex + "@example.org",
            "password": secrets.token_urlsafe(20),
        }
        api("POST", "/auth/register", creds, status=201)
        token = api("POST", "/auth/login", creds)["access_token"]
        headers = {"Authorization": "Bearer " + token}
        assert api("GET", "/auth/me", headers=headers)["email"] == creds["email"]
        return headers

    assert api("GET", "/health")["database"] == "connected"
    owner, stranger = parent(), parent()
    code = api("POST", "/pairing/code", headers=owner)["code"]
    claim = {"code": code, "device_name": "Simulated phone"}

    def race(_):
        try:
            return api("POST", "/pairing/claim", claim, status=201)
        except AssertionError as error:
            assert error.args[0][1] == 400

    with ThreadPoolExecutor(2) as pool:
        winners = [r for r in pool.map(race, range(2)) if r]
    assert len(winners) == 1
    device = winners[0]
    child = {"X-Device-Token": device["device_token"]}
    path = "/devices/" + str(device["id"])
    api("GET", path, headers=stranger, status=404)
    api("GET", "/device/policy", headers=owner, status=401)
    api("POST", path + "/commands", {"type": "LOCK"}, owner, 409)
    recovery = api("POST", path + "/recovery-code", headers=owner)
    policy = api("GET", "/device/policy", headers=child)
    assert (
        hashlib.sha256(recovery["code"].encode()).hexdigest()
        == policy["recovery_verifier_hash"]
    )
    flags = dict(block_safe_boot=False, block_factory_reset=False, block_add_user=False)
    state = dict(
        **flags,
        lock_state=False,
        internet_blocked=False,
        call_mode="off",
        uninstall_protected=False,
        device_owner_active=False,
    )
    heartbeat = dict(battery=91, state=state, recovery_installed=recovery["version"])
    api("POST", "/device/heartbeat", heartbeat, child)
    rule = {"phone_number": "+491234567890", "rule_type": "block"}
    row = api("POST", path + "/call-rules", rule, owner, 201)
    rule["rule_type"] = "allow"
    rp = path + "/call-rules/" + str(row["id"])
    api("PUT", rp, rule, owner)
    assert (
        api("GET", "/device/policy", headers=child)["rules"][0]["rule_type"] == "allow"
    )
    api("DELETE", rp, headers=owner, status=204)
    for kind, payload in [
        ("LOCK", {}),
        ("UNLOCK", {}),
        ("INTERNET_BLOCK", {}),
        ("INTERNET_UNBLOCK", {}),
        ("CALL_MODE", {"mode": "off"}),
        ("NOTIFY", {"message": "Test"}),
        ("UNINSTALL_BLOCK", {}),
        ("UNINSTALL_ALLOW", {}),
        ("RELEASE_DEVICE_OWNER", {}),
        ("SET_RESTRICTIONS", flags),
    ]:
        cmd = api(
            "POST", path + "/commands", dict(type=kind, payload=payload), owner, 201
        )
        assert cmd["status"] == "pending"
        for _ in range(2):
            sent = api("GET", "/device/commands/pending", headers=child)[0]
            assert sent["id"] == cmd["id"] and sent["status"] == "sent"
        state["lock_state"] = kind == "LOCK"
        result = dict(status="done", state=state)
        ack = "/device/commands/" + str(cmd["id"]) + "/result"
        for _ in range(2):
            assert api("POST", ack, result, child)["status"] == "done"
    cmd = api("POST", path + "/commands", {"type": "LOCK"}, owner, 201)
    event = dict(event_id=str(uuid.uuid4()), reason="offline_code", state=state)
    for _ in range(2):
        api("POST", "/device/recovery-events", event, child)
    assert api("GET", path + "/commands", headers=owner)[0]["status"] == "failed"
    assert len(api("GET", path + "/events", headers=owner)) == 2
    assert any(
        "Test" in e["message"] for e in api("GET", path + "/events", headers=owner)
    )
    when = "2026-12-01T18:35:11+00:00"
    report = dict(
        event_id=str(uuid.uuid4()),
        kind="blocked_call",
        number="+491234567890",
        occurred_at=when,
    )

    def submit(_):
        return api("POST", "/device/activity", report, child)

    with ThreadPoolExecutor(2) as pool:
        first, second = pool.map(submit, range(2))
    assert first["id"] == second["id"] and report["number"] in first["message"]
    from datetime import datetime

    assert datetime.fromisoformat(first["created_at"]) == datetime.fromisoformat(when)
    api("POST", "/device/activity", {**report, "number": None}, child, 422)
    api("POST", "/device/activity", report, owner, 401)
    api("GET", path + "/events", headers=stranger, status=404)
    admin = dict(
        event_id=str(uuid.uuid4()), kind="admin_removal_requested", occurred_at=when
    )
    assert (
        "removal requested" in api("POST", "/device/activity", admin, child)["message"]
    )
    assert len(api("GET", path + "/events", headers=owner)) == 4
    api("POST", "/device/heartbeat", {**heartbeat, "online": False}, child)
    assert not api("GET", path, headers=owner)["is_online"]
    api("DELETE", path, headers=owner, status=204)
    api("GET", "/device/policy", headers=child, status=401)
    api("POST", "/device/activity", report, child, 401)
    print(
        "PASS: auth, cross-account isolation, concurrent claims, recovery, rules, all commands, retries, events and revocation"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://127.0.0.1:8000")
    main(parser.parse_args().base)
