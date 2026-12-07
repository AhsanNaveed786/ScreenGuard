import qrcode
import base64
import secrets
from contextlib import asynccontextmanager
from datetime import timedelta
from fastapi import BackgroundTasks, FastAPI, HTTPException, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from sqlalchemy import delete, select, text
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.exc import IntegrityError
import bcrypt
from . import fcm, schemas as s
from .config import CORS_ORIGINS, ROOT
from .models import (
    Base,
    CallRule,
    Command,
    Device,
    NotificationLog,
    PairingCode,
    Parent,
    engine,
    now,
)
from .security import (
    DB,
    Child,
    Owner,
    digest,
    dummy_hash,
    issue,
    keyed,
    limit,
    owned,
    peer,
)


@asynccontextmanager
async def lifespan(app):
    with engine.begin() as conn:
        conn.execute(text("SELECT pg_advisory_xact_lock(742215)"))
        Base.metadata.create_all(conn)
    fcm.initialize()
    yield
    engine.dispose()


app = FastAPI(title="ScreenGuard", version="1.0", lifespan=lifespan)
app.add_middleware(
    CORSMiddleware,
    allow_origins=CORS_ORIGINS,
    allow_methods=["GET", "POST", "PUT", "DELETE"],
    allow_headers=["Authorization", "Content-Type", "X-Device-Token"],
)
static = ROOT / "app" / "static"
app.mount("/static", StaticFiles(directory=static), name="static")


@app.middleware("http")
async def headers(req: Request, call_next):
    res = await call_next(req)
    res.headers["Cache-Control"] = "no-store"
    res.headers["X-Content-Type-Options"] = "nosniff"
    if req.url.scheme == "https":
        res.headers["Strict-Transport-Security"] = "max-age=31536000"
    if req.url.path == "/":
        res.headers["Content-Security-Policy"] = (
            "default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'"
        )
    return res


@app.exception_handler(RequestValidationError)
async def invalid(request, exc):
    return JSONResponse(
        status_code=422,
        content={
            "detail": [
                {"field": ".".join(map(str, e["loc"])), "message": e["msg"]}
                for e in exc.errors()
            ]
        },
    )


@app.get("/", include_in_schema=False)
def dashboard():
    return FileResponse(static / "index.html")


@app.get("/health")
def health(db: DB):
    db.execute(text("SELECT 1"))
    return {"status": "ok", "database": "connected"}


@app.post("/auth/register", response_model=s.ParentOut, status_code=201)
def register(body: s.Credentials, request: Request, db: DB):
    limit(db, "register:" + peer(request), 10, 600)
    password = body.password.encode()
    if len(password) > 72:
        raise HTTPException(422, "Password exceeds 72 UTF-8 bytes")
    parent = Parent(
        email=str(body.email).casefold(),
        password_hash=bcrypt.hashpw(password, bcrypt.gensalt()).decode(),
    )
    db.add(parent)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(409, "This email is already registered")
    return parent


@app.post("/auth/login", response_model=s.Token)
def login(body: s.Credentials, request: Request, db: DB):
    limit(db, "login:" + peer(request), 45, 300)
    email = str(body.email).casefold()
    limit(db, "account:" + email, 12, 300)
    parent = db.scalar(select(Parent).where(Parent.email == email))
    password = body.password.encode()
    valid = len(password) <= 72 and bcrypt.checkpw(
        password, parent.password_hash.encode() if parent else dummy_hash
    )
    if not parent or not valid:
        raise HTTPException(401, "Incorrect email or password")
    return s.Token(access_token=issue(parent))


@app.get("/auth/me", response_model=s.ParentOut)
def me(owner: Owner):
    return owner


def initial_recovery(code, expiry):
    material = keyed(f"recovery:{code}:{expiry.timestamp():.6f}")
    return base64.b32encode(bytes.fromhex(material)).decode()[:12]


@app.post("/pairing/code", response_model=s.PairOut)
def pair(owner: Owner, db: DB):
    limit(db, "pair:" + str(owner.id), 12, 600)
    db.execute(select(Parent.id).where(Parent.id == owner.id).with_for_update())
    db.execute(
        delete(PairingCode).where(
            (PairingCode.parent == owner.id) | (PairingCode.expires_at <= now())
        )
    )
    expiry = now() + timedelta(minutes=10)
    for _ in range(12):
        raw = f"{secrets.randbelow(1000000):06d}"
        stmt = insert(PairingCode).values(
            code=keyed("pair:" + raw), parent=owner.id, expires_at=expiry, used=False
        )
        if db.scalar(stmt.on_conflict_do_nothing().returning(PairingCode.code)):
            db.commit()
            qr = qrcode.QRCode(border=4)
            qr.add_data(raw)
            return s.PairOut(
                code=raw,
                expires_at=expiry,
                recovery_code=initial_recovery(raw, expiry),
                qr=qr.get_matrix(),
            )
    raise HTTPException(503, "Please generate a new code")


@app.post("/pairing/claim", response_model=s.Claimed, status_code=201)
def claim(body: s.Claim, request: Request, db: DB):
    limit(db, "claims-global", 100, 600)
    limit(db, "claim:" + peer(request), 10, 600)
    code = db.scalar(
        select(PairingCode)
        .where(PairingCode.code == keyed("pair:" + body.code))
        .with_for_update()
    )
    if not code or code.used or code.expires_at <= now():
        raise HTTPException(400, "Invalid or expired pairing code")
    token = secrets.token_urlsafe(32)
    recovery = initial_recovery(body.code, code.expires_at)
    parent_label = db.get(Parent, code.parent).email
    device = Device(
        recovery_version=1,
        recovery_verifier_hash=digest(recovery),
        owner=code.parent,
        name=body.device_name.strip(),
        device_token=digest(token),
        fcm_token=body.fcm_token,
    )
    code.used = True
    db.add(device)
    db.commit()
    return s.Claimed(
        id=device.id,
        device_token=token,
        parent_label=parent_label,
        recovery_code=recovery,
        recovery_version=1,
    )


def view(device):
    info = s.DeviceOut.model_validate(device)
    info.is_online = device.is_online and device.last_contact > now() - timedelta(
        minutes=2
    )
    return info


@app.get("/devices", response_model=list[s.DeviceOut])
def devices(owner: Owner, db: DB):
    return [
        view(d)
        for d in db.scalars(
            select(Device).where(Device.owner == owner.id).order_by(Device.id)
        )
    ]


@app.get("/devices/{device_id}", response_model=s.DeviceOut)
def detail(device_id: int, owner: Owner, db: DB):
    return view(owned(db, owner, device_id))


def restrictive(state):
    return (
        state.lock_state
        or state.internet_blocked
        or state.uninstall_protected
        or state.device_owner_active
        or state.block_safe_boot
        or state.block_factory_reset
        or state.block_add_user
        or state.call_mode != "off"
    )


def unfinished(db, device_id):
    return (
        select(Command)
        .where(Command.device == device_id, Command.status.in_(["pending", "sent"]))
        .order_by(Command.id)
    )


@app.delete("/devices/{device_id}", status_code=204)
def unlink(device_id: int, owner: Owner, db: DB):
    device = owned(db, owner, device_id)
    if restrictive(device) or db.scalar(unfinished(db, device.id).limit(1)):
        raise HTTPException(
            409, "Release active controls and finish queued commands before unlinking"
        )
    db.delete(device)
    db.commit()
    return Response(status_code=204)


@app.post("/devices/{device_id}/commands", response_model=s.CommandOut, status_code=201)
def enqueue(
    device_id: int, body: s.CommandIn, owner: Owner, db: DB, tasks: BackgroundTasks
):
    device = owned(db, owner, device_id)
    needs_exit = body.type in {"LOCK", "UNINSTALL_BLOCK", "INTERNET_BLOCK"} or (
        body.type == "SET_RESTRICTIONS" and any(body.payload.values())
    )
    if needs_exit and (
        not device.recovery_version
        or device.recovery_installed != device.recovery_version
    ):
        raise HTTPException(
            409,
            "Generate a recovery code and wait for the phone to confirm installation",
        )
    cmd = Command(device=device.id, **body.model_dump())
    db.add(cmd)
    db.commit()
    tasks.add_task(fcm.wake, device.fcm_token)
    return cmd


@app.get("/devices/{device_id}/commands", response_model=list[s.CommandOut])
def history(device_id: int, owner: Owner, db: DB, before: int | None = None):
    owned(db, owner, device_id)
    query = select(Command).where(Command.device == device_id)
    if before is not None:
        query = query.where(Command.id < before)
    return db.scalars(query.order_by(Command.id.desc()).limit(100)).all()


def touch(device, online=True):
    device.last_contact = device.last_seen = now()
    device.is_online = online


def apply_state(device, state):
    device.state_reported_at = now()
    for key, value in state.model_dump().items():
        setattr(device, key, value)


@app.get("/device/commands/pending", response_model=list[s.CommandOut])
def pending(child: Child, db: DB):
    cmd = db.scalar(unfinished(db, child.id).limit(1))
    touch(child)
    if cmd and cmd.status == "pending":
        cmd.status = "sent"
        cmd.sent_at = now()
    db.commit()
    return [cmd] if cmd else []


@app.post("/device/commands/{command_id}/result", response_model=s.CommandOut)
def result(command_id: int, body: s.Result, child: Child, db: DB):
    cmd = db.scalar(
        select(Command).where(Command.id == command_id, Command.device == child.id)
    )
    if not cmd:
        raise HTTPException(404, "Command not found")
    if cmd.status in {"done", "failed"}:
        if cmd.status != body.status:
            raise HTTPException(409, "Command already finalized")
        return cmd
    if cmd.status != "sent":
        raise HTTPException(409, "Fetch the command first")
    cmd.status, cmd.detail, cmd.completed_at = body.status, body.detail, now()
    touch(child)
    apply_state(child, body.state)
    if cmd.type == "NOTIFY":
        db.add(
            NotificationLog(
                device=child.id,
                message=f"Notification {cmd.id} ({cmd.status}): {cmd.payload.get('message', '')}",
            )
        )
    db.commit()
    return cmd


@app.post("/device/heartbeat", response_model=s.DeviceOut)
def heartbeat(body: s.Heartbeat, child: Child, db: DB):
    if body.recovery_installed > child.recovery_version:
        raise HTTPException(409, "Unknown recovery version")
    touch(child, body.online)
    apply_state(child, body.state)
    child.battery, child.recovery_installed = body.battery, body.recovery_installed
    if "fcm_token" in body.model_fields_set:
        child.fcm_token = body.fcm_token
    db.commit()
    return view(child)


@app.post("/devices/{device_id}/recovery-code", response_model=s.RecoveryCode)
def recovery_code(device_id: int, owner: Owner, db: DB, tasks: BackgroundTasks):
    device = owned(db, owner, device_id)
    code = base64.b32encode(secrets.token_bytes(8)).decode()[:12]
    device.recovery_verifier_hash = digest(code)
    device.recovery_version += 1
    db.commit()
    tasks.add_task(fcm.wake, device.fcm_token)
    return s.RecoveryCode(code=code, version=device.recovery_version)


def rules(db, device_id):
    return db.scalars(
        select(CallRule).where(CallRule.device == device_id).order_by(CallRule.id)
    ).all()


@app.get("/device/policy", response_model=s.Policy)
def policy(child: Child, db: DB):
    return s.Policy(
        recovery_version=child.recovery_version,
        recovery_verifier_hash=child.recovery_verifier_hash,
        rules=rules(db, child.id),
    )


@app.post("/device/recovery-events", response_model=s.EventOut)
def recovered(body: s.RecoveryEvent, child: Child, db: DB):
    event = db.scalar(
        select(NotificationLog).where(
            NotificationLog.device == child.id,
            NotificationLog.event_id == str(body.event_id),
        )
    )
    if event:
        return event
    for cmd in db.scalars(unfinished(db, child.id)):
        cmd.status, cmd.detail, cmd.completed_at = (
            "failed",
            "Cancelled by local recovery",
            now(),
        )
    touch(child)
    apply_state(child, body.state)
    event = NotificationLog(
        device=child.id,
        event_id=str(body.event_id),
        message="Local recovery: " + body.reason,
    )
    db.add(event)
    db.commit()
    db.refresh(event)
    return event


@app.get("/devices/{device_id}/events", response_model=list[s.EventOut])
def events(device_id: int, owner: Owner, db: DB):
    owned(db, owner, device_id)
    return db.scalars(
        select(NotificationLog)
        .where(NotificationLog.device == device_id)
        .order_by(NotificationLog.id.desc())
        .limit(100)
    ).all()


@app.get("/devices/{device_id}/call-rules", response_model=list[s.RuleOut])
def list_rules(device_id: int, owner: Owner, db: DB):
    owned(db, owner, device_id)
    return rules(db, device_id)


def save_rule(db, rule):
    db.add(rule)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(409, "This number already has a rule")
    return rule


@app.post("/devices/{device_id}/call-rules", response_model=s.RuleOut, status_code=201)
def add_rule(device_id: int, body: s.RuleIn, owner: Owner, db: DB):
    owned(db, owner, device_id)
    return save_rule(db, CallRule(device=device_id, **body.model_dump()))


def find_rule(db, device_id, rule_id):
    rule = db.scalar(
        select(CallRule).where(CallRule.device == device_id, CallRule.id == rule_id)
    )
    if not rule:
        raise HTTPException(404, "Call rule not found")
    return rule


@app.put("/devices/{device_id}/call-rules/{rule_id}", response_model=s.RuleOut)
def edit_rule(device_id: int, rule_id: int, body: s.RuleIn, owner: Owner, db: DB):
    owned(db, owner, device_id)
    rule = find_rule(db, device_id, rule_id)
    rule.phone_number, rule.rule_type = body.phone_number, body.rule_type
    return save_rule(db, rule)


@app.delete("/devices/{device_id}/call-rules/{rule_id}", status_code=204)
def remove_rule(device_id: int, rule_id: int, owner: Owner, db: DB):
    owned(db, owner, device_id)
    db.delete(find_rule(db, device_id, rule_id))
    db.commit()
    return Response(status_code=204)


@app.post("/device/unlock-request", response_model=s.EventOut)
def request_unlock(child: Child, db: DB):
    previous = db.scalar(
        select(NotificationLog).where(
            NotificationLog.device == child.id,
            NotificationLog.message == "Phone requested unlock",
            NotificationLog.created_at > now() - timedelta(minutes=1),
        )
    )
    if previous:
        return previous
    event = NotificationLog(device=child.id, message="Phone requested unlock")
    db.add(event)
    db.commit()
    db.refresh(event)
    return event


@app.post("/device/boot-report", response_model=s.EventOut)
def boot_report(body: s.BootReport, child: Child, db: DB):
    key = str(body.event_id)
    event = db.scalar(
        select(NotificationLog).where(
            NotificationLog.device == child.id, NotificationLog.event_id == key
        )
    )
    if event:
        return event
    event = NotificationLog(
        device=child.id, event_id=key, message="Restoration failed: " + body.reason
    )
    db.add(event)
    db.commit()
    db.refresh(event)
    return event


@app.post("/device/activity", response_model=s.EventOut)
def report_activity(body: s.ActivityReport, child: Child, db: DB):
    key = "activity:" + str(body.event_id)
    event = db.scalar(
        select(NotificationLog).where(
            NotificationLog.device == child.id, NotificationLog.event_id == key
        )
    )
    if event:
        return event
    message = (
        "Blocked call " + body.number
        if body.number
        else "Device admin removal requested on the phone"
    )
    event = NotificationLog(
        device=child.id, event_id=key, message=message, created_at=body.occurred_at
    )
    db.add(event)
    db.commit()
    db.refresh(event)
    return event
