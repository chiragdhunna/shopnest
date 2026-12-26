# Architecture

## Who can do what

| Process | Reads customer text | Holds | Can move money |
|---|---|---|---|
| `chatbot` | Yes, masked | Nothing but its own access token | No |
| `api` | Yes | Session, capture and webhook keys | No. It can reserve money and record decisions |
| `worker` | No | The refund key | Yes, once per approved refund |
| `gateway` | No | The pretend provider's own books | It is the provider |

Each process connects to PostgreSQL as its own role. The database refuses:

- `api` reading an order note. It may insert one at checkout and has no `SELECT` on that column.
- `api` moving a refund to `SENDING`, `SUCCESS` or any other state that belongs to the worker.
- Anyone marking a ticket approved without enough matching votes.
- Refunding or holding more than was paid, per item and per payment.
- Changing or deleting an audit entry. The owner can switch that trigger off, but the hash chain then shows the first edited row.

`DatabaseGuardsTest` runs these as raw SQL with the api's own credentials.

## One chat turn

1. `api` checks the session. The customer id comes from there and from nowhere else.
2. Order ids are pulled out in code. Emails, phone and card numbers, UPI ids and links are masked.
3. `chatbot` screens the text for attacks, distress and requests for a person. Flagged text never reaches the model.
4. Otherwise the model returns an intent and a topic. Unknown words, extra keys, prose or a late answer count as "unclear".
5. `api` looks up facts for that customer and answers with fixed sentences in English, Hindi or Hinglish. Model output is
   never shown.

Chat has no confirm action. The confirmation card holds a one-use nonce and calls a different endpoint, so typing "yes",
or making the model believe someone did, starts nothing.

## One refund

```
quote ──click──> READY ───────────────┐
           └──> AWAIT_REVIEW ──votes──┤
                                      ▼
                                   SENDING ──> SUCCESS
                                      ├──────> FAILED_FINAL
                                      ├──────> PENDING_PROVIDER ──> SUCCESS / FAILED_FINAL
                                      └──────> UNKNOWN ───────────> SUCCESS / FAILED_FINAL
```

**Admission** is one transaction. It locks control, customer, order, payment and items in that order, reads the clock,
rechecks consent, eligibility, balances and the rolling cap, and then saves the hold, the decision and the audit entry
together. Locking the customer row is what stops two different orders from both using the last of the ₹10,000.

**Sending** is two steps. The worker rechecks everything, commits `SENDING`, and only then calls the provider. If the
reply is lost or the worker dies, the refund is looked up by its reference and never sent again. "No record found" does
not release the hold, because a slow request might still land. After five inconclusive lookups it becomes a finance case.

**Stopping** takes the same control row for update, so it waits for any claim in progress. Nothing new is admitted or
sent after it commits. Lookups continue.

## Routing

| Condition | Route |
|---|---|
| Up to ₹5,000, and within ₹10,000 in the last 24 hours | Automatic |
| Above ₹5,000, or over the 24 hour cap | One approver |
| Above ₹10,000 | Two approvers |
| Third request in 7 days between 90% and 100% of the direct limit | Two approvers |
| The item was partly refunded before | One approver |

Limits come from a signed policy release that needs two people. Publishing one makes open quotes and unsent refunds
stale. If the signature does not verify, refunds stop.

Approvers are drawn at random, see facts and not names, and need a fresh one-time code for every vote.

## Known gaps

- A stolen, signed-in phone can confirm a refund. The money still goes to the original payment.
- Warehouse staff who confirm a false claim are trusted.
- Related accounts that each stay under the limits are not linked together.
- A bank dispute that has not reached the store yet cannot stop a refund already sent.
- Nobody can reassign a ticket. If an approver is away it expires after 72 hours and the customer asks again.
