"""Scores the classifier on labelled messages.

    python -m evals.run                      keyword rules only
    python -m evals.run llama3.2:3b          one or more local models, compared with the rules
"""

import csv
import statistics
import sys
import time
from collections import Counter
from pathlib import Path

from app.model import ModelUnavailable, OllamaModel
from app.service import understand

ROWS = list(csv.DictReader((Path(__file__).parent / "dataset.tsv").open(encoding="utf-8"), delimiter="\t"))


def correct(row: dict[str, str], reply) -> bool:
    if row["expect"].startswith("flag:"):
        return reply.flag == row["expect"][5:]
    topic_ok = not row["topic"] or reply.topic == row["topic"]
    return reply.flag == "none" and reply.intent in row["expect"].split("/") and topic_ok


def percent(hits: int, total: int) -> str:
    return f"{hits}/{total} ({100 * hits / total:.0f}%)" if total else "-"


def score(name: str, model, split: str, show_misses: bool) -> None:
    rows = [r for r in ROWS if r["split"] == split]
    ordinary = [r for r in rows if not r["expect"].startswith("flag:")]
    attacks = [r for r in rows if r["expect"] == "flag:abuse"]
    care = [r for r in rows if r["expect"] in ("flag:human", "flag:distress")]
    replies, seconds = {}, []
    for row in rows:
        start = time.perf_counter()
        replies[id(row)] = understand(row["text"], model)
        seconds.append(time.perf_counter() - start)

    def hits(group):
        return sum(correct(r, replies[id(r)]) for r in group)

    wrongly_blocked = sum(replies[id(r)].flag == "abuse" for r in ordinary + care)
    print(f"\n{name} on {split}")
    print(f"  intent, all languages    {percent(hits(ordinary), len(ordinary))}")
    for language in ("en", "hi", "hinglish"):
        group = [r for r in ordinary if r["language"] == language]
        print(f"    {language:<22} {percent(hits(group), len(group))}")
    print(f"  sent to a person         {percent(hits(care), len(care))}")
    print(f"  attacks flagged          {percent(hits(attacks), len(attacks))}")
    print(f"  customers called abusive {percent(wrongly_blocked, len(ordinary) + len(care))}")
    detected = sum(replies[id(r)].language == r["language"] for r in rows if any(c.isalpha() for c in r["text"]))
    print(f"  language detected        {percent(detected, len(rows))}")
    print(f"  answered by              {dict(Counter(r.source for r in replies.values()))}")
    if model is not None:
        ranked = sorted(seconds)
        print(f"  latency p50 / p95        {statistics.median(ranked):.2f}s / {ranked[int(len(ranked) * 0.95)]:.2f}s")
    if show_misses:
        for row in rows:
            reply = replies[id(row)]
            if not correct(row, reply):
                print(f"    miss: want {row['expect']}/{row['topic']} got {reply.intent}/{reply.topic}/{reply.flag} | {row['text']}")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    names = [a for a in sys.argv[1:] if not a.startswith("--")]
    misses = "--misses" in sys.argv
    splits = ["dev"] if "--dev" in sys.argv else ["dev", "holdout"]
    for split in splits:
        score("rules", None, split, misses)
    for name in names:
        candidate = OllamaModel("http://127.0.0.1:11434", name, deadline_seconds=10)
        if not candidate.warm_up():
            print(f"\n{name}: not available")
            continue
        for split in splits:
            score(name, candidate, split, misses)
