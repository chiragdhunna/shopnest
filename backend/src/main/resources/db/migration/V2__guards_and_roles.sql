-- The rules in this file hold even if the Java code above them is wrong or compromised.

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'shopnest_api') THEN
    CREATE ROLE shopnest_api LOGIN;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'shopnest_worker') THEN
    CREATE ROLE shopnest_worker LOGIN;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'shopnest_gateway') THEN
    CREATE ROLE shopnest_gateway LOGIN;
  END IF;
END $$;
ALTER ROLE shopnest_api PASSWORD '${api_password}';
ALTER ROLE shopnest_worker PASSWORD '${worker_password}';
ALTER ROLE shopnest_gateway PASSWORD '${gateway_password}';

-- 1. Refund state machine -----------------------------------------------------------------

CREATE FUNCTION guard_refund() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NOT ((NEW.route = 'AUTO' AND NEW.state = 'READY')
         OR (NEW.route = 'REVIEW' AND NEW.state = 'AWAIT_REVIEW')) THEN
      RAISE EXCEPTION 'refund % cannot start as %/%', NEW.id, NEW.route, NEW.state;
    END IF;
    RETURN NEW;
  END IF;

  IF (NEW.id, NEW.quote_id, NEW.customer_id, NEW.order_id, NEW.payment_id, NEW.amount_paise,
      NEW.route, NEW.idempotency_key, NEW.digest, NEW.policy_epoch)
     IS DISTINCT FROM
     (OLD.id, OLD.quote_id, OLD.customer_id, OLD.order_id, OLD.payment_id, OLD.amount_paise,
      OLD.route, OLD.idempotency_key, OLD.digest, OLD.policy_epoch) THEN
    RAISE EXCEPTION 'refund % terms are immutable', OLD.id;
  END IF;

  IF NEW.state = OLD.state THEN
    RETURN NEW;
  END IF;

  IF NOT (
       (OLD.state = 'AWAIT_REVIEW' AND NEW.state IN ('READY', 'CANCELLED'))
    OR (OLD.state = 'READY' AND NEW.state IN ('SENDING', 'CANCELLED'))
    OR (OLD.state = 'SENDING' AND NEW.state IN ('PENDING_PROVIDER', 'UNKNOWN', 'SUCCESS', 'FAILED_FINAL'))
    OR (OLD.state = 'PENDING_PROVIDER' AND NEW.state IN ('UNKNOWN', 'SUCCESS', 'FAILED_FINAL'))
    OR (OLD.state = 'UNKNOWN' AND NEW.state IN ('PENDING_PROVIDER', 'SUCCESS', 'FAILED_FINAL'))
  ) THEN
    RAISE EXCEPTION 'refund % cannot move from % to %', OLD.id, OLD.state, NEW.state;
  END IF;

  -- Only the payment worker may start a send or record what the provider said.
  IF NEW.state IN ('SENDING', 'PENDING_PROVIDER', 'UNKNOWN', 'SUCCESS', 'FAILED_FINAL')
     AND current_user <> 'shopnest_worker' THEN
    RAISE EXCEPTION 'role % may not move a refund to %', current_user, NEW.state;
  END IF;

  -- A reviewed refund needs a live approval, whatever the caller believes.
  IF OLD.state = 'AWAIT_REVIEW' AND NEW.state = 'READY'
     AND NOT EXISTS (SELECT 1 FROM ticket t WHERE t.refund_id = OLD.id AND t.state = 'APPROVED'
                       AND t.digest = OLD.digest) THEN
    RAISE EXCEPTION 'refund % has no approved ticket', OLD.id;
  END IF;
  IF NEW.state = 'SENDING' AND OLD.route = 'REVIEW'
     AND NOT EXISTS (SELECT 1 FROM ticket t WHERE t.refund_id = OLD.id AND t.state = 'CONSUMED') THEN
    RAISE EXCEPTION 'refund % approval was not consumed', OLD.id;
  END IF;

  NEW.updated_at := clock_timestamp();
  RETURN NEW;
END $$;
CREATE TRIGGER guard_refund BEFORE INSERT OR UPDATE ON refund
  FOR EACH ROW EXECUTE FUNCTION guard_refund();

-- 2. Ticket state machine -----------------------------------------------------------------

CREATE FUNCTION guard_ticket() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE approvals INT;
BEGIN
  IF (NEW.id, NEW.refund_id, NEW.required_votes, NEW.digest, NEW.expires_at)
     IS DISTINCT FROM (OLD.id, OLD.refund_id, OLD.required_votes, OLD.digest, OLD.expires_at) THEN
    RAISE EXCEPTION 'ticket % terms are immutable', OLD.id;
  END IF;
  IF NEW.state <> OLD.state THEN
    IF NOT (
         (OLD.state IN ('PENDING', 'PART_VOTED') AND NEW.state IN ('PART_VOTED', 'APPROVED', 'REJECTED', 'EXPIRED', 'INVALIDATED'))
      OR (OLD.state = 'APPROVED' AND NEW.state IN ('CONSUMED', 'EXPIRED', 'INVALIDATED'))
    ) THEN
      RAISE EXCEPTION 'ticket % cannot move from % to %', OLD.id, OLD.state, NEW.state;
    END IF;
    IF NEW.state = 'APPROVED' THEN
      SELECT count(*) INTO approvals FROM vote v
       WHERE v.ticket_id = OLD.id AND v.decision = 'APPROVE' AND v.digest = OLD.digest;
      IF approvals < OLD.required_votes THEN
        RAISE EXCEPTION 'ticket % has % of % votes', OLD.id, approvals, OLD.required_votes;
      END IF;
    END IF;
    IF NEW.state = 'CONSUMED' AND current_user <> 'shopnest_worker' THEN
      RAISE EXCEPTION 'role % may not consume an approval', current_user;
    END IF;
  END IF;
  NEW.version := OLD.version + 1;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_ticket BEFORE UPDATE ON ticket
  FOR EACH ROW EXECUTE FUNCTION guard_ticket();

-- 3. Hash-chained, append-only audit ------------------------------------------------------
-- The advisory lock serialises appends so the chain has no forks. Callers append last in a
-- transaction to keep that window short.

CREATE FUNCTION chain_audit() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = public, pg_temp AS $$
DECLARE last RECORD;
BEGIN
  PERFORM pg_advisory_xact_lock(727001);
  SELECT a.seq, a.hash INTO last FROM audit_event a ORDER BY a.seq DESC LIMIT 1;
  NEW.seq := coalesce(last.seq, 0) + 1;
  NEW.at := clock_timestamp();
  NEW.prev_hash := coalesce(last.hash, 'genesis');
  NEW.hash := encode(sha256(convert_to(concat_ws(E'\x1f', NEW.seq, extract(epoch FROM NEW.at),
    NEW.actor, NEW.action, NEW.decision, coalesce(NEW.subject, ''), NEW.detail, NEW.prev_hash), 'UTF8')), 'hex');
  RETURN NEW;
END $$;
CREATE TRIGGER chain_audit BEFORE INSERT ON audit_event
  FOR EACH ROW EXECUTE FUNCTION chain_audit();

CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;
CREATE TRIGGER audit_append_only BEFORE UPDATE OR DELETE ON audit_event
  FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER audit_no_truncate BEFORE TRUNCATE ON audit_event
  FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
CREATE TRIGGER vote_append_only BEFORE UPDATE OR DELETE ON vote
  FOR EACH ROW EXECUTE FUNCTION refuse_change();

-- Returns the first broken sequence number, or NULL when the chain is intact.
CREATE FUNCTION audit_first_break() RETURNS BIGINT LANGUAGE sql STABLE SECURITY DEFINER
  SET search_path = public, pg_temp AS $$
  SELECT min(seq) FROM (
    SELECT seq, prev_hash, hash,
           lag(hash, 1, 'genesis') OVER (ORDER BY seq) AS expected_prev,
           row_number() OVER (ORDER BY seq) AS expected_seq,
           encode(sha256(convert_to(concat_ws(E'\x1f', seq, extract(epoch FROM at), actor, action, decision,
             coalesce(subject, ''), detail, prev_hash), 'UTF8')), 'hex') AS expected_hash
      FROM audit_event) c
   WHERE hash <> expected_hash OR prev_hash <> expected_prev OR seq <> expected_seq
$$;

-- 4. Least privilege ----------------------------------------------------------------------

GRANT USAGE ON SCHEMA public TO shopnest_api, shopnest_worker;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO shopnest_api, shopnest_worker;
GRANT EXECUTE ON FUNCTION audit_first_break() TO shopnest_api;

-- api: runs the store and records decisions.
GRANT SELECT ON customer, staff, product, coupon TO shopnest_api;
GRANT INSERT ON customer TO shopnest_api;
GRANT UPDATE (created_at) ON customer TO shopnest_api;      -- only so it may lock the row
GRANT UPDATE (stock) ON product TO shopnest_api;
GRANT SELECT, INSERT ON totp_use TO shopnest_api;
GRANT SELECT, INSERT, UPDATE ON session, conversation, support_case, return_case TO shopnest_api;
-- The note can be written at checkout but never read back: SELECT omits the column.
GRANT INSERT ON orders TO shopnest_api;
GRANT SELECT (id, customer_id, checkout_key, status, gross_paise, discount_paise, freight_paise, paid_paise, ship_to,
  dispute_open, placed_at, shipped_at, delivered_at, cancelled_at, version) ON orders TO shopnest_api;
GRANT UPDATE (status, dispute_open, shipped_at, delivered_at, cancelled_at, version) ON orders TO shopnest_api;
GRANT SELECT, INSERT ON order_unit, capture TO shopnest_api;
GRANT UPDATE (held_paise, activated_at) ON order_unit TO shopnest_api;
GRANT UPDATE (held_paise) ON capture TO shopnest_api;
GRANT SELECT, INSERT, UPDATE ON policy_bundle, control TO shopnest_api;
GRANT SELECT, INSERT ON policy_section TO shopnest_api;
GRANT SELECT, INSERT, UPDATE ON quote, refund, ticket TO shopnest_api;
GRANT SELECT, INSERT ON quote_line, refund_line, auto_debit, ticket_assignee, vote TO shopnest_api;
GRANT SELECT, INSERT ON provider_event, audit_event TO shopnest_api;

-- worker: moves money. It never sees names, contact details, addresses or notes.
GRANT SELECT (id) ON customer TO shopnest_worker;
GRANT UPDATE (created_at) ON customer TO shopnest_worker;   -- only so it may lock the row
GRANT SELECT (id, customer_id, status, paid_paise, dispute_open, delivered_at, version) ON orders TO shopnest_worker;
GRANT UPDATE (version) ON orders TO shopnest_worker;
GRANT SELECT, UPDATE ON order_unit, capture, refund, ticket, provider_event TO shopnest_worker;
GRANT SELECT ON refund_line, auto_debit, policy_bundle, policy_section, control, return_case, vote TO shopnest_worker;
GRANT SELECT (id, active, role) ON staff TO shopnest_worker;
GRANT UPDATE (changed_at) ON control TO shopnest_worker;    -- only so it may lock the row
GRANT SELECT, INSERT ON audit_event, support_case TO shopnest_worker;

-- gateway: its own schema and nothing else.
GRANT USAGE ON SCHEMA gateway TO shopnest_gateway;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA gateway TO shopnest_gateway;
