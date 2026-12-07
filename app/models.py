from datetime import datetime, timezone
from sqlalchemy import (
    DateTime,
    ForeignKey,
    JSON,
    String,
    UniqueConstraint,
    create_engine,
)
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column, sessionmaker
from .config import DATABASE_URL


def now():
    return datetime.now(timezone.utc)


engine = create_engine(
    DATABASE_URL,
    pool_pre_ping=True,
    pool_size=3,
    max_overflow=2,
    connect_args={"prepare_threshold": None},
)
Session = sessionmaker(engine, expire_on_commit=False)


class Base(DeclarativeBase):
    type_annotation_map = {datetime: DateTime(timezone=True), dict: JSON}


class Parent(Base):
    __tablename__ = "parents"
    id: Mapped[int] = mapped_column(primary_key=True)
    email: Mapped[str] = mapped_column(String(320), unique=True)
    password_hash: Mapped[str]


class Device(Base):
    __tablename__ = "devices"
    id: Mapped[int] = mapped_column(primary_key=True)
    owner: Mapped[int] = mapped_column(
        ForeignKey("parents.id", ondelete="CASCADE"), index=True
    )
    name: Mapped[str]
    device_token: Mapped[str] = mapped_column(unique=True)
    fcm_token: Mapped[str | None]
    is_online: Mapped[bool] = mapped_column(default=True)
    last_seen: Mapped[datetime] = mapped_column(default=now)
    last_contact: Mapped[datetime] = mapped_column(default=now)
    state_reported_at: Mapped[datetime | None]
    battery: Mapped[int | None]
    lock_state: Mapped[bool] = mapped_column(default=False)
    internet_blocked: Mapped[bool] = mapped_column(default=False)
    call_mode: Mapped[str] = mapped_column(default="off")
    uninstall_protected: Mapped[bool] = mapped_column(default=False)
    device_owner_active: Mapped[bool] = mapped_column(default=False)
    recovery_verifier_hash: Mapped[str | None]
    recovery_version: Mapped[int] = mapped_column(default=0)
    recovery_installed: Mapped[int] = mapped_column(default=0)
    block_safe_boot: Mapped[bool] = mapped_column(default=False)
    block_factory_reset: Mapped[bool] = mapped_column(default=False)
    block_add_user: Mapped[bool] = mapped_column(default=False)


class Command(Base):
    __tablename__ = "commands"
    id: Mapped[int] = mapped_column(primary_key=True)
    device: Mapped[int] = mapped_column(
        ForeignKey("devices.id", ondelete="CASCADE"), index=True
    )
    type: Mapped[str]
    payload: Mapped[dict]
    status: Mapped[str] = mapped_column(default="pending")
    created_at: Mapped[datetime] = mapped_column(default=now)
    sent_at: Mapped[datetime | None]
    completed_at: Mapped[datetime | None]
    detail: Mapped[str | None]


class PairingCode(Base):
    __tablename__ = "pairing_codes"
    code: Mapped[str] = mapped_column(primary_key=True)
    parent: Mapped[int] = mapped_column(
        ForeignKey("parents.id", ondelete="CASCADE"), index=True
    )
    expires_at: Mapped[datetime]
    used: Mapped[bool] = mapped_column(default=False)


class CallRule(Base):
    __tablename__ = "call_rules"
    __table_args__ = (UniqueConstraint("device", "phone_number"),)
    id: Mapped[int] = mapped_column(primary_key=True)
    device: Mapped[int] = mapped_column(
        ForeignKey("devices.id", ondelete="CASCADE"), index=True
    )
    phone_number: Mapped[str]
    rule_type: Mapped[str]


class NotificationLog(Base):
    __tablename__ = "notification_logs"
    id: Mapped[int] = mapped_column(primary_key=True)
    device: Mapped[int] = mapped_column(
        ForeignKey("devices.id", ondelete="CASCADE"), index=True
    )
    message: Mapped[str]
    created_at: Mapped[datetime] = mapped_column(default=now)
    event_id: Mapped[str | None]
    __table_args__ = (UniqueConstraint("device", "event_id"),)


class RateWindow(Base):
    __tablename__ = "rate_windows"
    key: Mapped[str] = mapped_column(primary_key=True)
    bucket: Mapped[int]
    count: Mapped[int]


def db_session():
    with Session() as session:
        yield session
