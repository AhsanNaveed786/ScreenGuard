import logging
import firebase_admin
from firebase_admin import credentials, messaging
from .config import FIREBASE_CREDENTIALS_PATH


def initialize():
    if not FIREBASE_CREDENTIALS_PATH:
        return
    try:
        firebase_admin.get_app()
    except ValueError:
        firebase_admin.initialize_app(
            credentials.Certificate(FIREBASE_CREDENTIALS_PATH), {"httpTimeout": 8}
        )


def wake(token):
    if not FIREBASE_CREDENTIALS_PATH or not token:
        return
    try:
        messaging.send(messaging.Message(token=token, data={"event": "sync"}))
    except Exception as error:
        logging.getLogger(__name__).warning(
            "FCM wake failed (%s). Polling remains available.", type(error).__name__
        )
