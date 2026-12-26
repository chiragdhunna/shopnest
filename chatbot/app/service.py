"""Combines the screen, the model and the keyword fallback into one closed answer."""

from typing import Protocol

from . import rules
from .model import ModelUnavailable
from .schema import IntentReply, ModelAnswer


class Model(Protocol):
    def classify(self, text: str) -> ModelAnswer: ...


def understand(raw: str, model: Model | None) -> IntentReply:
    text = rules.normalise(raw)
    language = rules.detect_language(text)
    flag = rules.screen(text)
    if flag != "none":
        # Flagged text never reaches the model.
        return IntentReply(intent="handoff", topic="none", flag=flag, language=language, source="rules")

    source = "rules"
    if model is not None:
        try:
            answer = model.classify(text)
            if answer.intent == "refund" and rules.refuses_refund(text):
                # Small models miss "refund mat karo". A plain "don't refund" always wins.
                intent, topic = rules.classify(text)
                return IntentReply(intent=intent, topic=topic, flag="none", language=language, source="rules")
            topic = answer.topic if answer.intent == "policy" else "none"
            if answer.intent == "policy" and topic == "none":
                topic = rules.topic_of(text)
            flag = "human" if answer.intent == "handoff" else "none"
            return IntentReply(intent=answer.intent, topic=topic, flag=flag, language=language, source="model")
        except ModelUnavailable:
            source = "fallback"
    intent, topic = rules.classify(text)
    return IntentReply(intent=intent, topic=topic, flag="none", language=language, source=source)
