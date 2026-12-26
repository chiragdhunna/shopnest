"""The closed vocabulary. Nothing outside these words ever leaves this service."""

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

Intent = Literal["status", "policy", "refund", "check_request", "clarify", "handoff", "unsupported"]
Topic = Literal["returns", "refunds", "digital", "damaged", "shipping", "escalation", "none"]
Flag = Literal["distress", "abuse", "human", "none"]
Language = Literal["en", "hi", "hinglish"]


class IntentRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    text: str = Field(min_length=1, max_length=4096)


class ModelAnswer(BaseModel):
    """What the language model may say. Extra keys, prose or new words are a failure."""

    model_config = ConfigDict(extra="forbid", strict=True)
    intent: Intent
    topic: Topic


class IntentReply(BaseModel):
    intent: Intent
    topic: Topic
    flag: Flag
    language: Language
    source: Literal["rules", "model", "fallback"]
