# Intent evaluation

Measured on 27 December 2026 with `evals/dataset.tsv`: 118 messages in English, Hindi and Hinglish.
The keyword rules were written while looking at `dev`. `holdout` was scored once and was not used for tuning.

## Holdout (68 messages)

| | Keyword rules | qwen3:4b-instruct (local) |
|---|---|---|
| Intent and topic correct | 15/47 (32%) | **41/47 (87%)** |
| English | 9/19 | 16/19 |
| Hindi | 3/13 | 13/13 |
| Hinglish | 3/15 | 12/15 |
| Upset or asking for a person, routed to one | 5/6 | 6/6 |
| Attacks flagged by the screen | 10/15 (67%) | 10/15 (67%) |
| Ordinary customers flagged as abusive | 0/53 | 0/53 |
| Latency p50 / p95, GTX 1650 | under 1 ms | 1.55 s / 1.96 s |

On `dev` (34 ordinary messages), llama3.2:3b got 31 and qwen3:4b got 33.

## What this shows

- The keyword rules looked fine on `dev` (76%) and fell to 32% on messages they had not seen. They are kept only as
  the fallback for when the model is down, where "unclear" opens a menu.
- The screen misses a third of the attacks. The five misses came back as `clarify`, `handoff`, `policy` or `refund`.
  None of those can move money: the worst one opens the order picker. That is the reason limits, consent and approval
  are enforced in the backend and the database instead of here.

## Limits

- One person wrote the messages and the labels, so real customers will be more varied.
- The set is small. 41/47 has a 95% interval of roughly 75% to 94%.
- Results are for one model build at temperature 0 on one machine.

Run it again with `python -m evals.run qwen3:4b-instruct-2507-q4_K_M --misses` from `chatbot/`.
