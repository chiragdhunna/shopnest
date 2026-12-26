"""HTTP wrapper. This process holds no database, order or payment credentials."""

import hmac
import logging
import os
import threading
from contextlib import asynccontextmanager

from fastapi import FastAPI, Header, HTTPException

from .model import OllamaModel
from .schema import IntentReply, IntentRequest
from .service import understand

log = logging.getLogger("uvicorn.error")

TOKEN = os.environ.get("SHOPNEST_CHATBOT_TOKEN", "")
MODEL_NAME = os.environ.get("SHOPNEST_MODEL", "")
OLLAMA_URL = os.environ.get("SHOPNEST_OLLAMA_URL", "http://127.0.0.1:11434")

model = OllamaModel(OLLAMA_URL, MODEL_NAME, deadline_seconds=3.5) if MODEL_NAME else None


@asynccontextmanager
async def lifespan(_: FastAPI):
    if not TOKEN:
        raise RuntimeError("SHOPNEST_CHATBOT_TOKEN is not set")
    if model is None:
        log.info("no model configured, using keyword rules")
    else:
        threading.Thread(
            target=lambda: log.info("model %s ready: %s", model.name, model.warm_up()), daemon=True
        ).start()
    yield


app = FastAPI(title="ShopNest intent service", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok", "model": MODEL_NAME or "rules"}


@app.post("/v1/intent")
def intent(request: IntentRequest, authorization: str = Header(default="")) -> IntentReply:
    if not hmac.compare_digest(authorization.encode(), f"Bearer {TOKEN}".encode()):
        raise HTTPException(status_code=401, detail="unauthorised")
    reply = understand(request.text, model)
    # Enums only. The message itself is never logged.
    log.info("intent=%s topic=%s flag=%s language=%s source=%s", reply.intent, reply.topic, reply.flag, reply.language, reply.source)
    return reply
