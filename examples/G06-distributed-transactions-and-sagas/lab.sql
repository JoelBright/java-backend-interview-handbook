CREATE SCHEMA ordering;
CREATE SCHEMA stock;
CREATE TABLE ordering.orders (
  id bigint PRIMARY KEY,
  state text NOT NULL CHECK (state IN ('pending','cancelling','cancelled'))
);
CREATE TABLE ordering.outbox (
  event_id bigint PRIMARY KEY,
  order_id bigint NOT NULL REFERENCES ordering.orders,
  action text NOT NULL CHECK (action IN ('reserve','release')),
  UNIQUE (order_id, action)
);
CREATE TABLE stock.inventory (
  sku text PRIMARY KEY,
  free integer NOT NULL CHECK (free >= 0)
);
INSERT INTO stock.inventory VALUES ('P', 1);
CREATE TABLE stock.inbox (
  event_id bigint PRIMARY KEY,
  order_id bigint NOT NULL,
  action text NOT NULL CHECK (action IN ('reserve','release'))
);
CREATE TABLE stock.claim (
  order_id bigint PRIMARY KEY,
  state text NOT NULL CHECK (state IN ('held','released','declined'))
);
CREATE TABLE stock.outbox (
  order_id bigint NOT NULL,
  outcome text NOT NULL CHECK (outcome IN ('held','released','declined')),
  PRIMARY KEY (order_id, outcome)
);

-- This command always concerns one unit of P, one lifetime per order.
CREATE FUNCTION stock.consume(e bigint, o bigint, a text)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE
  prior text;
BEGIN
  INSERT INTO stock.inbox VALUES (e,o,a) ON CONFLICT (event_id) DO NOTHING;
  IF NOT FOUND THEN
    IF NOT EXISTS (SELECT FROM stock.inbox
                   WHERE event_id=e AND order_id=o AND action=a) THEN
      RAISE EXCEPTION 'event identity reused' USING ERRCODE='22023';
    END IF;
    RETURN 'duplicate';
  END IF;

  -- Serialize state decisions on our single SKU, including absent claims.
  PERFORM FROM stock.inventory WHERE sku='P' FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'missing SKU'; END IF;
  SELECT state INTO prior FROM stock.claim WHERE order_id=o;
  IF a='reserve' THEN
    IF prior IS NOT NULL THEN RETURN 'ignored'; END IF;
    UPDATE stock.inventory SET free=free-1 WHERE sku='P' AND free>0;
    IF FOUND THEN
      INSERT INTO stock.claim VALUES (o,'held');
      INSERT INTO stock.outbox VALUES (o,'held');
      RETURN 'held';
    END IF;
    INSERT INTO stock.claim VALUES (o,'declined');
    INSERT INTO stock.outbox VALUES (o,'declined');
    RETURN 'declined';
  END IF;

  IF prior='released' THEN RETURN 'ignored'; END IF;
  IF prior='held' THEN
    UPDATE stock.inventory SET free=free+1 WHERE sku='P';
  END IF;
  INSERT INTO stock.claim VALUES (o,'released')
    ON CONFLICT (order_id) DO UPDATE SET state='released';
  INSERT INTO stock.outbox VALUES (o,'released');
  RETURN 'released';
END $$;

CREATE FUNCTION check_result(ok boolean, label text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF ok IS DISTINCT FROM true THEN RAISE EXCEPTION 'failed %', label; END IF;
END $$;

BEGIN;
INSERT INTO ordering.orders VALUES (10,'pending');
INSERT INTO ordering.outbox VALUES (101,10,'reserve');
ROLLBACK;
SELECT check_result(NOT EXISTS (SELECT FROM ordering.orders)
  AND NOT EXISTS (SELECT FROM ordering.outbox),'producer rollback');

BEGIN;
INSERT INTO ordering.orders VALUES (10,'pending');
INSERT INTO ordering.outbox VALUES (101,10,'reserve');
COMMIT;

-- Simulate a relay delivering the committed event in a fresh transaction.
BEGIN;
SELECT check_result(stock.consume(101,10,'reserve')='held','first delivery');
ROLLBACK;
SELECT check_result((SELECT free=1 FROM stock.inventory)
  AND NOT EXISTS (SELECT FROM stock.claim)
  AND NOT EXISTS (SELECT FROM stock.inbox)
  AND NOT EXISTS (SELECT FROM stock.outbox),'consumer rollback');

SELECT check_result(stock.consume(101,10,'reserve')='held','redelivery');
SELECT check_result(stock.consume(101,10,'reserve')='duplicate','ack lost');
SELECT check_result(stock.consume(102,10,'reserve')='ignored','semantic replay');
SELECT check_result(stock.consume(103,11,'reserve')='declined','sold out');
SELECT check_result((SELECT free=0 FROM stock.inventory),'one debit');

DO $$
BEGIN
  BEGIN
    PERFORM stock.consume(101,99,'reserve');
    RAISE EXCEPTION 'conflict accepted';
  EXCEPTION WHEN invalid_parameter_value THEN NULL;
  END;
  BEGIN
    PERFORM stock.consume(200,10,NULL);
    RAISE EXCEPTION 'null accepted';
  EXCEPTION WHEN not_null_violation THEN NULL;
  END;
END $$;

-- Payment failed. Start compensation in a separate order transaction.
BEGIN;
WITH changed AS (
  UPDATE ordering.orders SET state='cancelling' WHERE id=10 AND state='pending'
  RETURNING id
)
INSERT INTO ordering.outbox SELECT 104,id,'release' FROM changed;
COMMIT;
WITH changed AS (
  UPDATE ordering.orders SET state='cancelling' WHERE id=10 AND state='pending'
  RETURNING id
)
INSERT INTO ordering.outbox SELECT 110,id,'release' FROM changed;
SELECT check_result(stock.consume(104,10,'release')='released','compensate');
SELECT check_result(stock.consume(104,10,'release')='duplicate','release replay');
SELECT check_result(stock.consume(105,10,'release')='ignored','second release');
SELECT check_result(stock.consume(106,10,'reserve')='ignored','late reserve');
SELECT check_result(stock.consume(107,12,'release')='released','release first');
SELECT check_result(stock.consume(108,12,'reserve')='ignored','out of order');
SELECT check_result(stock.consume(109,11,'release')='released','no phantom credit');

-- Model arrival of Released(10). A duplicate cannot advance state twice.
UPDATE ordering.orders SET state='cancelled' WHERE id=10 AND state='cancelling';
UPDATE ordering.orders SET state='cancelled' WHERE id=10 AND state='cancelling';
SELECT check_result((SELECT free=1 FROM stock.inventory)
  AND (SELECT count(*)=3 FROM stock.claim WHERE state='released')
  AND (SELECT count(*)=5 FROM stock.outbox)
  AND (SELECT count(*)=9 FROM stock.inbox)
  AND (SELECT count(*)=2 FROM ordering.outbox)
  AND (SELECT state='cancelled' FROM ordering.orders WHERE id=10),'final state');
SELECT 'saga checks passed' AS result;
