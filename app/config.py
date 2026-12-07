import os
from urllib.parse import urlsplit
from pathlib import Path
from dotenv import load_dotenv
from sqlalchemy.engine import make_url

ROOT = Path(__file__).resolve().parent.parent
load_dotenv(ROOT / ".env")
DATABASE_URL = make_url(os.environ["DATABASE_URL"])
if DATABASE_URL.get_backend_name() not in {"postgres", "postgresql"}:
    raise ValueError("DATABASE_URL must point to PostgreSQL")
DATABASE_URL = DATABASE_URL.set(drivername="postgresql+psycopg")
JWT_SECRET = os.environ["JWT_SECRET"]
if len(JWT_SECRET.encode()) < 32:
    raise ValueError("Generate a JWT_SECRET of at least 32 bytes")
FIREBASE_CREDENTIALS_PATH = os.getenv("FIREBASE_CREDENTIALS_PATH")
CORS_ORIGINS = [
    x.strip() for x in os.getenv("CORS_ORIGINS", "").split(",") if x.strip()
]

# The dashboard is served by FastAPI. Render provides its canonical HTTPS origin.
origin = os.getenv("DASHBOARD_ORIGIN") or os.getenv("RENDER_EXTERNAL_URL", "")
if not origin and CORS_ORIGINS:
    if len(CORS_ORIGINS) != 1:
        raise ValueError("Configure one exact dashboard origin")
    origin = CORS_ORIGINS[0]
if origin:
    url = urlsplit(origin)
    if (
        url.scheme != "https"
        or not url.hostname
        or "*" in origin
        or url.username is not None
        or url.password is not None
        or url.path not in {"", "/"}
        or url.query
        or url.fragment
    ):
        raise ValueError("DASHBOARD_ORIGIN must be a single HTTPS origin")
CORS_ORIGINS = [origin.rstrip("/")] if origin else []
