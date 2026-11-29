-- Runs at every start (spring.sql.init.mode=always), so everything is IF NOT EXISTS.
-- Works on PostgreSQL and on H2 in PostgreSQL mode.

CREATE TABLE IF NOT EXISTS orders (
  order_id         VARCHAR(64)  PRIMARY KEY,
  user_id          VARCHAR(64)  NOT NULL,
  hold_id          VARCHAR(64)  NOT NULL,
  idempotency_key  VARCHAR(128) NOT NULL,
  charge_id        VARCHAR(64)  NOT NULL,
  amount           INTEGER      NOT NULL,
  seats            VARCHAR(64)  NOT NULL,
  created_at       BIGINT       NOT NULL,
  CONSTRAINT uq_orders_idem UNIQUE (idempotency_key),
  CONSTRAINT uq_orders_hold UNIQUE (hold_id)
);

-- seat_index is the primary key: even if every other safeguard failed, the database itself
-- refuses to sell one seat twice.
CREATE TABLE IF NOT EXISTS tickets (
  seat_index  INTEGER     PRIMARY KEY,
  order_id    VARCHAR(64) NOT NULL,
  user_id     VARCHAR(64) NOT NULL,
  created_at  BIGINT      NOT NULL
);

-- One row per payment attempt that really charged money. Unique per idempotency key,
-- so a retry can never charge twice.
CREATE TABLE IF NOT EXISTS charges (
  charge_id        VARCHAR(64)  PRIMARY KEY,
  idempotency_key  VARCHAR(128) NOT NULL,
  hold_id          VARCHAR(64)  NOT NULL,
  user_id          VARCHAR(64)  NOT NULL,
  amount           INTEGER      NOT NULL,
  status           VARCHAR(16)  NOT NULL,
  created_at       BIGINT       NOT NULL,
  CONSTRAINT uq_charges_idem UNIQUE (idempotency_key)
);
