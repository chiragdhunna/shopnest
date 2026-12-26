# Decisions

**Java for the backend, Python for the model.** Two languages mean more setup. In return, the process that talks to the
model shares no code, memory or credentials with the one that handles money. If the team were Python only, a second
FastAPI service with the same boundary would do.

**PostgreSQL, not a document store.** The rules span a customer, several orders and a payment. Row locks, partial unique
indexes, triggers and column permissions let the database hold them even when application code is wrong.

**A closed vocabulary, not a tool-calling agent.** The model gives up free-form answers. In return, prompt injection has
nothing to aim at: there is no tool to call and no text it can put in front of a customer.

**No vector search for policy.** There are six short sections. A lookup by topic always returns the reviewed text for the
active version, and cannot return a planted paragraph.

**A local model.** qwen3:4b runs on a 4 GB graphics card, costs nothing and keeps messages on the machine. It is slower
and weaker than a hosted model, which matters less when a mistake only opens the wrong menu.

**Polling the database, not a message broker.** The refund row is the queue entry, so there is no moment where one exists
without the other. Worth revisiting if polling becomes a measurable load.

**Never resend after a timeout.** Some customers wait longer. The alternative is sometimes paying twice.

**A cancelled, never-sent refund stops counting towards the cap.** The state machine only allows cancelling before
sending, so no money can have moved. A refund that failed at the provider still counts, to stay on the careful side.

**One repository.** The API contract, its two callers and the end-to-end check change together.
