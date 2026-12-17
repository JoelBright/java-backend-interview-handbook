CREATE TABLE payment (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  merchant text NOT NULL, request_key text NOT NULL, provider_ref text UNIQUE,
  cents bigint NOT NULL CHECK (cents > 0),
  currency text NOT NULL CHECK (currency = 'USD'),
  status text NOT NULL CHECK (status IN ('pending','unknown','captured')),
  UNIQUE (merchant, request_key)
);
CREATE TABLE outbox (
  payment_id bigint NOT NULL REFERENCES payment,
  action text NOT NULL CHECK (action IN ('capture_requested','capture_recorded')),
  PRIMARY KEY (payment_id, action)
);
CREATE TABLE inbox (
  event_id text PRIMARY KEY, provider_ref text NOT NULL, cents bigint NOT NULL
);
CREATE TABLE journal (
  payment_id bigint PRIMARY KEY REFERENCES payment,
  cents bigint NOT NULL CHECK (cents > 0),
  debit_account text NOT NULL, credit_account text NOT NULL,
  CHECK (debit_account <> credit_account)
);
CREATE VIEW postings AS
SELECT payment_id, debit_account AS account, cents AS signed_cents FROM journal
UNION ALL
SELECT payment_id, credit_account, -cents FROM journal;

CREATE FUNCTION accept(m text, k text, amount bigint)
RETURNS bigint LANGUAGE plpgsql AS $$
DECLARE p payment;
BEGIN
  INSERT INTO payment(merchant,request_key,cents,currency,status)
  VALUES (m,k,amount,'USD','pending')
  ON CONFLICT (merchant,request_key) DO NOTHING RETURNING * INTO p;
  IF FOUND THEN
    INSERT INTO outbox VALUES (p.id,'capture_requested');
  ELSE
    SELECT * INTO STRICT p FROM payment WHERE merchant=m AND request_key=k;
    IF p.cents IS DISTINCT FROM amount THEN
      RAISE EXCEPTION 'key reused with different amount' USING ERRCODE='22023';
    END IF;
  END IF;
  RETURN p.id;
END $$;

-- Called only after authentication and validation of a terminal provider fact.
CREATE FUNCTION apply_capture(e text, ref text, amount bigint)
RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE p payment;
BEGIN
  SELECT * INTO STRICT p FROM payment WHERE provider_ref=ref FOR UPDATE;
  IF p.cents IS DISTINCT FROM amount THEN
    RAISE EXCEPTION 'amount mismatch' USING ERRCODE='22023';
  END IF;
  INSERT INTO inbox VALUES (e,ref,amount) ON CONFLICT (event_id) DO NOTHING;
  IF NOT FOUND THEN
    IF NOT EXISTS (SELECT FROM inbox WHERE event_id=e AND provider_ref=ref AND cents=amount)
    THEN RAISE EXCEPTION 'conflicting event' USING ERRCODE='22023'; END IF;
    RETURN false;
  END IF;
  IF p.status='captured' THEN RETURN false; END IF;
  INSERT INTO journal VALUES (p.id,amount,'provider_receivable','merchant_payable');
  UPDATE payment SET status='captured' WHERE id=p.id;
  INSERT INTO outbox VALUES (p.id,'capture_recorded');
  RETURN true;
END $$;

CREATE FUNCTION check_result(ok boolean, label text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF ok IS DISTINCT FROM true THEN RAISE EXCEPTION 'failed %', label; END IF;
END $$;

BEGIN;
SELECT accept('shop','order-0',1200);
ROLLBACK;
SELECT check_result(NOT EXISTS (SELECT FROM payment)
  AND NOT EXISTS (SELECT FROM outbox),'accept rollback');
SELECT accept('shop','order-1',1200);
SELECT check_result(accept('shop','order-1',1200) =
  (SELECT id FROM payment WHERE merchant='shop'),'stable response');
SELECT accept('another','order-1',1200);
SELECT check_result((SELECT count(*)=2 FROM payment),'merchant scoped');
DO $$
BEGIN
  BEGIN
    PERFORM accept('shop','order-1',1210);
    RAISE EXCEPTION 'accepted changed amount';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
END $$;
UPDATE payment SET provider_ref='provider-51',status='unknown' WHERE merchant='shop';
UPDATE payment SET provider_ref='provider-52' WHERE merchant='another';

BEGIN;
SELECT check_result(apply_capture('event-1','provider-51',1200),'capture before rollback');
ROLLBACK;
SELECT check_result(NOT EXISTS (SELECT FROM journal)
  AND NOT EXISTS (SELECT FROM inbox)
  AND (SELECT status='unknown' FROM payment WHERE merchant='shop'),'capture rollback');
SELECT check_result(apply_capture('event-1','provider-51',1200),'capture committed');
SELECT check_result(NOT apply_capture('event-1','provider-51',1200),'delivery replay');
SELECT check_result(NOT apply_capture('event-2','provider-51',1200),'semantic replay');
DO $$
BEGIN
  BEGIN
    PERFORM apply_capture('event-1','provider-52',1200);
    RAISE EXCEPTION 'accepted conflicting provider event';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
  BEGIN
    PERFORM apply_capture('event-3','provider-51',999);
    RAISE EXCEPTION 'accepted wrong amount';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
END $$;
SELECT check_result((SELECT count(*)=1 FROM journal)
  AND (SELECT count(*)=2 AND sum(signed_cents)=0 FROM postings)
  AND (SELECT count(*)=2 FROM inbox)
  AND (SELECT count(*)=3 FROM outbox)
  AND (SELECT status='captured' FROM payment WHERE merchant='shop')
  AND (SELECT status='pending' FROM payment WHERE merchant='another'),'final invariant');
SELECT 'payment and ledger checks passed' AS result;
