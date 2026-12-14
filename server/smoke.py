"""Exercise role boundaries over HTTP against a fresh local server.

Build with ./gradlew :server:installDist, then run python3 server/smoke.py.
The test creates its own encryption key, owner code, accounts and loopback listener.
"""

import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
from datetime import datetime, timedelta, timezone
from uuid import uuid4


LAUNCHER = Path(__file__).resolve().parent / "build/install/shag/bin/shag"
MOSCOW = timezone(timedelta(hours=3))


class LocalServer:
    def __init__(self, directory):
        self.directory = directory
        self.owner_code = secrets.token_urlsafe(32)
        self.password = secrets.token_urlsafe(20)
        (directory / "key").write_bytes(secrets.token_bytes(32))
        (directory / "owner.sha256").write_text(hashlib.sha256(self.owner_code.encode()).hexdigest())
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            self.port = listener.getsockname()[1]
        self.process = None

    def start(self):
        self.process = subprocess.Popen(
            [LAUNCHER], env=dict(os.environ, SHAG_DATA=str(self.directory), SHAG_PORT=str(self.port)),
            stdout=subprocess.DEVNULL,
        )
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise RuntimeError(f"Server exited with status {self.process.returncode}")
            try:
                self.request("GET", "/health")
                return
            except (ConnectionError, TimeoutError):
                time.sleep(0.1)
        raise RuntimeError("Local server startup timed out")

    def stop(self):
        if self.process and self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()

    def request(self, method, path, *, token=None, data=None, status=200, headers=None):
        headers = dict(headers or {})
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if isinstance(data, dict):
            headers["Content-Type"] = "application/json"
            data = json.dumps(data).encode()
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            connection.request(method, path, body=data, headers=headers)
            response = connection.getresponse()
            raw = response.read()
            if status != response.status:
                detail = raw.decode(errors="replace") if response.status >= 400 else ""
                raise AssertionError(f"{method} {path}: expected {status}, got {response.status} {detail}")
            assert response.getheader("Cache-Control") == "no-store"
            if response.getheader("Content-Type", "").startswith("application/json"):
                result = json.loads(raw)
                if status >= 400:
                    assert set(result) == {"error"}, (method, path)
                return result
            return raw
        finally:
            connection.close()

    def action(self, action, token=None, *, expected=200, **fields):
        return self.request("POST", "/api/" + action, token=token, data=fields, status=expected)


def rows(snapshot, kind):
    return {key: data for row_kind, key, owner, data in snapshot["rows"] if row_kind == kind}


def register(server, username, role, code=""):
    return server.action("register", username=username, name=username, role=role, code=code,
                         password=server.password)


def specialist_application(server, admin, username):
    name = f"{uuid4()}.pdf"
    path = "/files/credential/" + name
    document = b"%PDF-1.4\nSynthetic credential fixture"
    server.request("PUT", path, data=document)
    receipt = server.action("submitApplication", name=username, username=username,
                            contact=username + "@example.invalid", specialty="Therapy",
                            education="Example school", notes="", document=name)["value"]
    progress = server.action("applicationProgress", receipt=receipt)["value"]
    assert progress == {"status": "PENDING", "feedback": "", "activated": False}
    server.request("GET", path, status=401)
    server.action("issueSpecialistCode", admin, id=receipt, expected=403)
    assert server.request("GET", path, token=admin) == document
    server.action("decideApplication", admin, id=receipt, status="APPROVED", feedback="")
    code = server.action("issueSpecialistCode", admin, id=receipt)["value"]
    server.action("redeemSpecialistCode", username=username + "x", password=server.password, code=code, expected=403)
    session = server.action("redeemSpecialistCode", username=username, password=server.password, code=code)["session"]
    server.action("redeemSpecialistCode", username=username, password=server.password, code=code, expected=403)
    server.request("GET", path, token=session, status=403)
    return session, path


def exercise_file(server, admin, therapist, patient, patient_id, relative, outsider):
    """A private report stays within its patient's circle across all file access paths."""
    filename = f"{uuid4()}.png"
    library_path = "/files/library/" + filename
    content = b"synthetic library fixture"
    server.request("PUT", library_path, token=patient, data=content, status=403)
    server.request("PUT", library_path, token=admin, data=content)
    server.action("saveLibraryCategory", admin, name="Test category")
    exercise = dict(id="sample", title="Test exercise", category="Test category", description="", steps="",
                    equipment="", difficulty="", minutes=3, repetitions=1, notes="", video=filename,
                    demo=False, publication="DRAFT", version=1)
    server.action("saveExercise", admin, exercise=exercise)
    server.request("GET", library_path, token=patient, status=403)
    server.action("saveExercise", admin, exercise=dict(exercise, publication="PUBLISHED"))
    assert server.request("GET", library_path, token=patient) == content
    for selected, expected in [("0-2", content[:3]), ("4-", content[4:]), ("-3", content[-3:]),
                               ("6-10000000", content[6:])]:
        assert server.request("GET", library_path, token=patient, status=206,
                              headers={"Range": "bytes=" + selected}) == expected
    for bad in ["bytes=5-1", "bytes=999999-", "bytes=0-2,4-5", "bytes=-0"]:
        server.request("GET", library_path, token=patient, status=416, headers={"Range": bad})
    server.action("savePatient", patient, profile=dict(rows(server.action("sync", patient), "patient")[patient_id], age=51))
    server.action("saveAssessment", patient, patient=patient_id, scores={str(i): 2 for i in range(1, 32)},
                  aids={}, reason="", confirmed=False, unavailable=[], templateId="rivermead-adl",
                  templateVersion=1, conclusion="")
    date = datetime.now(MOSCOW).date().isoformat()
    entry = dict(exerciseId="sample", days=list(range(1, 8)), repetitions=1, minutes=3, instructions="")
    plan = server.action("savePlan", therapist, patient=patient_id, entries=[entry], start=date)["value"]
    report_name = f"{uuid4()}.png"
    report_path = "/files/report/" + report_name
    evidence = b"synthetic private report fixture"
    server.request("PUT", report_path, token=therapist, data=evidence, status=403)
    server.request("PUT", report_path, token=patient, data=evidence)
    report = dict(patient=patient_id, date=date, key=f'{plan["id"]}/{date}/sample', difficulty="Normal",
                  note="Fixture note", media=report_name)
    server.action("report", outsider, **report, expected=403)
    server.action("report", patient, **report)
    for actor in (patient, relative, therapist):
        assert server.request("GET", report_path, token=actor) == evidence
    for actor in (outsider, admin):
        server.request("GET", report_path, token=actor, status=403, headers={"Range": "bytes=0-3"})
        server.request("GET", report_path, token=actor, status=403)
        server.request("GET", report_path, token=actor, status=403, headers={"If-None-Match": f'"{report_name}"'})
    server.request("GET", report_path, status=401)
    return report_path, evidence


def verify(server):
    assert server.action("sync") == {"canSetUpAdmin": True}
    server.action("setSpecialistNote", patient="unlinked", note="sample", expected=401)
    server.action("sync", secrets.token_urlsafe(32), expected=401)
    server.action("setUpAdmin", username="owner", name="Test owner", password=server.password,
                  code=secrets.token_urlsafe(32), expected=403)
    admin = server.action("setUpAdmin", username="owner", name="Test owner", password=server.password,
                          code=server.owner_code)["session"]
    assert server.action("sync") == {"canSetUpAdmin": False}
    server.action("setUpAdmin", username="second-owner", name="Another owner", password=server.password,
                  code=server.owner_code, expected=403)
    server.action("register", username="unapproved", name="Unapproved", role="SPECIALIST",
                  code="", password=server.password, expected=403)
    therapist, credential_path = specialist_application(server, admin, "therapist-one")
    successor, _ = specialist_application(server, admin, "therapist-two")
    alice = register(server, "patient-one", "PATIENT")
    bob = register(server, "patient-two", "PATIENT")
    patient, other = alice["session"], bob["session"]
    patient_id, = rows(alice, "patient")
    other_id, = rows(bob, "patient")
    assert patient_id != other_id
    server.request("GET", credential_path, token=patient, status=403)
    assert rows(server.action("sync", therapist), "patient") == {}
    server.action("attachSpecialist", other, patient=patient_id, username="therapist-one", expected=403)
    server.action("attachSpecialist", patient, patient=patient_id, username="therapist-one")
    assert set(rows(server.action("sync", therapist), "patient")) == {patient_id}
    server.action("setSpecialistNote", therapist, patient=other_id, note="Synthetic private note", expected=403)
    server.action("createRepresentativeInvite", other, patient=patient_id, expected=403)
    invite = server.action("createRepresentativeInvite", patient, patient=patient_id)["value"]
    rep_snapshot = register(server, "representative", "REPRESENTATIVE", invite)
    relative = rep_snapshot["session"]
    rep_key, = [key for key, account in rows(rep_snapshot, "account").items() if account["role"] == "REPRESENTATIVE"]
    assert set(rows(rep_snapshot, "patient")) == {patient_id}
    server.action("register", username="unused-relative", name="Other relative", role="REPRESENTATIVE",
                  password=server.password, code=invite, expected=403)

    private_note = "Therapist note fixture"
    server.action("setSpecialistNote", therapist, patient=patient_id, note=private_note)
    assert rows(server.action("sync", therapist), "patient")[patient_id]["specialistNote"] == private_note
    for actor in (patient, relative):
        snapshot = server.action("sync", actor)
        assert rows(snapshot, "patient")[patient_id].get("specialistNote", "") == "", "Therapist note exposed"
        assert private_note not in json.dumps(snapshot)

    patient_thread = dict(patient=patient_id)
    rep_thread = dict(patient=patient_id, representative=rep_key)
    sent = server.action("send", patient, **patient_thread, body="Patient thread fixture")
    message_id, = rows(sent, "message")
    server.action("send", relative, **rep_thread, body="Separate representative thread")
    assert [m["body"] for m in rows(server.action("sync", relative), "message").values()] == ["Separate representative thread"]
    assert set(rows(server.action("sync", patient), "message")) == {message_id}
    server.action("readMessages", relative, **patient_thread, expected=403)
    server.action("send", patient, **rep_thread, body="Wrong conversation", expected=403)
    server.action("send", relative, **rep_thread, body="Unrelated quote", replyTo=message_id, expected=403)
    server.action("forward", therapist, **patient_thread, id=message_id, target={"patient": other_id}, expected=403)
    server.action("forward", therapist, **patient_thread, id=message_id, target=rep_thread)
    relative_messages = rows(server.action("sync", relative), "message").values()
    assert any(m["forwarded"] and m["body"] == "Patient thread fixture" for m in relative_messages)
    assert not rows(server.action("sync", other), "message")
    assert not rows(server.action("sync", admin), "patient")
    assert not rows(server.action("sync", admin), "message")
    for token in (patient, relative, therapist, other):
        assert not rows(server.action("sync", token), "specialist_application")
    report_path, evidence = exercise_file(server, admin, therapist, patient, patient_id, relative, other)

    old_revision = server.action("sync", therapist)["revision"]
    assert "rows" not in server.action("sync", therapist, revision=old_revision)
    server.action("attachSpecialist", patient, patient=patient_id, username="therapist-two")
    assert not rows(server.action("sync", therapist, revision=old_revision), "patient")
    server.request("GET", report_path, token=therapist, status=403)
    new_snapshot = server.action("sync", successor)
    assert not rows(new_snapshot, "message")
    assert rows(new_snapshot, "patient")[patient_id]["specialistNote"] == "", "Previous therapist's note retained"
    server.action("send", successor, **patient_thread, body="Invalid old quote", replyTo=message_id, expected=403)
    server.action("send", successor, **patient_thread, body="New therapist thread")
    assert [m["body"] for m in rows(server.action("sync", patient), "message").values()] == ["New therapist thread"]
    assert server.request("GET", report_path, token=successor) == evidence

    account_key = next(k for k, a in rows(server.action("sync", admin), "account").items()
                       if a.get("login") == "therapist-two")
    server.action("setSpecialistStatus", admin, key=account_key, status="SUSPENDED")
    server.action("sync", successor, expected=401)
    server.request("GET", report_path, token=successor, status=401)
    server.action("login", username="therapist-two", password=server.password, expected=403)
    server.action("setSpecialistStatus", admin, key=account_key, status="ACTIVE")
    server.action("sync", successor, expected=401)
    fresh = server.action("login", username="therapist-two", password=server.password)["session"]
    server.action("logout", other)
    server.action("sync", other, expected=401)
    server.stop()
    server.start()
    server.action("sync", other, expected=401)
    server.action("sync", successor, expected=401)
    assert set(rows(server.action("sync", fresh), "patient")) == {patient_id}
    assert server.request("GET", report_path, token=patient) == evidence
    assert server.request("GET", report_path, token=relative) == evidence
    assert [m["body"] for m in rows(server.action("sync", patient), "message").values()] == ["New therapist thread"]


def main():
    if not __debug__:
        raise SystemExit("Run this check with Python assertions enabled")
    if not LAUNCHER.is_file():
        raise SystemExit("Build the server first with ./gradlew :server:installDist")
    with tempfile.TemporaryDirectory(prefix="shag-api-test-") as directory:
        server = LocalServer(Path(directory))
        try:
            server.start()
            verify(server)
        finally:
            server.stop()
    print("Passed API role, application, conversation, file access, revocation and restart checks.")


if __name__ == "__main__":
    main()
