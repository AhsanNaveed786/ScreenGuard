import hashlib
import hmac
import time
from datetime import timedelta
from typing import Annotated
import bcrypt
import jwt
from fastapi import Depends, HTTPException, Request
from fastapi.security import APIKeyHeader, HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import case, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session
from .config import JWT_SECRET
from .models import Device, Parent, RateWindow, db_session, now

DB = Annotated[Session, Depends(db_session)]
bearer = HTTPBearer(auto_error=False)
device_header = APIKeyHeader(name="X-Device-Token", auto_error=False)
dummy_hash = bcrypt.hashpw(b"invalid login", bcrypt.gensalt())


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def keyed(value):
    return hmac.new(JWT_SECRET.encode(), value.encode(), hashlib.sha256).hexdigest()


def limit(db, key, maximum, seconds):
    bucket = int(time.time() // seconds)
    stmt = insert(RateWindow).values(key=keyed(key), bucket=bucket, count=1)
    hits = db.scalar(
        stmt.on_conflict_do_update(
            index_elements=[RateWindow.key],
            set_={
                "bucket": bucket,
                "count": case(
                    (RateWindow.bucket == bucket, RateWindow.count + 1), else_=1
                ),
            },
        ).returning(RateWindow.count)
    )
    db.commit()
    if hits > maximum:
        raise HTTPException(429, "Too many attempts. Try again later.")


def peer(request: Request):
    return request.client.host if request.client else "local"


def issue(parent):
    return jwt.encode(
        {
            "sub": str(parent.id),
            "iat": now(),
            "exp": now() + timedelta(hours=8),
            "iss": "screenguard",
        },
        JWT_SECRET,
        algorithm="HS256",
    )


def get_current_parent(
    db: DB, auth: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)]
):
    try:
        claims = jwt.decode(
            auth.credentials if auth else "",
            JWT_SECRET,
            algorithms=["HS256"],
            issuer="screenguard",
            options={"require": ["sub", "exp", "iat"]},
        )
        parent = db.get(Parent, int(claims["sub"]))
    except (jwt.InvalidTokenError, ValueError):
        parent = None
    if parent is None:
        raise HTTPException(401, "Sign in to continue")
    return parent


def get_current_device(db: DB, token: Annotated[str | None, Depends(device_header)]):
    device = db.scalar(
        select(Device)
        .where(Device.device_token == digest(token or ""))
        .with_for_update()
    )
    if device is None:
        raise HTTPException(401, "Device token is invalid")
    return device


Owner = Annotated[Parent, Depends(get_current_parent)]
Child = Annotated[Device, Depends(get_current_device)]


def owned(db, owner, device_id):
    device = db.scalar(
        select(Device)
        .where(Device.id == device_id, Device.owner == owner.id)
        .with_for_update()
    )
    if device is None:
        raise HTTPException(404, "Device not found")
    return device
