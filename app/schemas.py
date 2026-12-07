from datetime import datetime
from typing import Annotated, Literal
from uuid import UUID
from pydantic import BaseModel, ConfigDict, EmailStr, Field, model_validator


class Schema(BaseModel):
    model_config = ConfigDict(extra="forbid", from_attributes=True)


Name = Annotated[str, Field(min_length=1, max_length=80, pattern=r"\S")]
Message = Annotated[str, Field(min_length=1, max_length=500, pattern=r"\S")]
Mode = Literal["off", "block_list", "allow_only"]
FcmToken = Annotated[str, Field(min_length=1, max_length=4096)]


class Credentials(Schema):
    email: EmailStr
    password: str = Field(min_length=10, max_length=72)


class ParentOut(Schema):
    id: int
    email: EmailStr


class Token(Schema):
    access_token: str
    token_type: str = "bearer"


class PairOut(Schema):
    qr: list[list[bool]]
    recovery_code: str
    code: str
    expires_at: datetime


class Claim(Schema):
    code: str = Field(pattern=r"^[0-9]{6}$")
    device_name: Name
    fcm_token: FcmToken | None = None


class Claimed(Schema):
    recovery_code: str
    recovery_version: int
    parent_label: str
    id: int
    device_token: str


class Restrictions(Schema):
    block_safe_boot: bool
    block_factory_reset: bool
    block_add_user: bool


class State(Restrictions):
    lock_state: bool
    internet_blocked: bool
    call_mode: Mode
    uninstall_protected: bool
    device_owner_active: bool


class DeviceOut(State):
    id: int
    owner: int
    name: str
    is_online: bool
    last_seen: datetime
    last_contact: datetime
    state_reported_at: datetime | None
    battery: int | None
    recovery_version: int
    recovery_installed: int


class Heartbeat(Schema):
    battery: int = Field(ge=0, le=100)
    online: bool = True
    state: State
    fcm_token: FcmToken | None = None
    recovery_installed: int = Field(ge=0)


class Empty(Schema):
    pass


class SetMode(Schema):
    mode: Mode


class Notify(Schema):
    message: Message


class CommandIn(Schema):
    type: Literal[
        "LOCK",
        "UNLOCK",
        "INTERNET_BLOCK",
        "INTERNET_UNBLOCK",
        "CALL_MODE",
        "NOTIFY",
        "UNINSTALL_BLOCK",
        "UNINSTALL_ALLOW",
        "RELEASE_DEVICE_OWNER",
        "SET_RESTRICTIONS",
    ]
    payload: dict = Field(default_factory=dict)

    @model_validator(mode="after")
    def check_payload(self):
        schema = {
            "CALL_MODE": SetMode,
            "NOTIFY": Notify,
            "SET_RESTRICTIONS": Restrictions,
        }
        self.payload = (
            schema.get(self.type, Empty).model_validate(self.payload).model_dump()
        )
        return self


class CommandOut(Schema):
    id: int
    device: int
    type: str
    payload: dict
    status: str
    detail: str | None
    created_at: datetime
    sent_at: datetime | None
    completed_at: datetime | None


class Result(Schema):
    status: Literal["done", "failed"]
    detail: str = Field(default="", max_length=500)
    state: State


class RuleIn(Schema):
    phone_number: str = Field(pattern=r"^\+[1-9][0-9]{6,14}$")
    rule_type: Literal["block", "allow"]


class RuleOut(RuleIn):
    id: int
    device: int


class EventOut(Schema):
    id: int
    device: int
    message: str
    created_at: datetime


class RecoveryEvent(Schema):
    event_id: UUID
    reason: Literal["offline_code", "local_release", "deadline"]
    state: State


class RecoveryCode(Schema):
    code: str
    version: int


class Policy(Schema):
    recovery_version: int
    recovery_verifier_hash: str | None
    rules: list[RuleOut]


class BootReport(Schema):
    event_id: UUID
    reason: Literal["policy cleanup incomplete", "monitor restart unavailable"]


class ActivityReport(Schema):
    event_id: UUID
    kind: Literal["blocked_call", "admin_removal_requested"]
    occurred_at: datetime
    number: str | None = Field(default=None, pattern=r"^\+?[0-9]{1,32}$")

    @model_validator(mode="after")
    def validate_report(self):
        if self.occurred_at.utcoffset() is None:
            raise ValueError("Include a time zone")
        if (self.kind == "blocked_call") != (self.number is not None):
            raise ValueError(
                "A blocked call requires a number; an admin event has no number"
            )
        return self
