-- GrocerFlow Phase 1 (P1-D2): Order lifecycle state machine, optimistic locking version, updated_at, and history actor audit.
-- Cross-module reference actor_id -> identity.users has no DDL foreign key (ADR-003).

ALTER TABLE orders
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE orders
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

UPDATE orders
SET updated_at = COALESCE(placed_at, created_at);

DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    SELECT tc.conname INTO constraint_name
    FROM pg_constraint tc
    WHERE tc.conrelid = 'orders'::regclass
      AND tc.contype = 'c'
      AND pg_get_constraintdef(tc.oid) LIKE '%status%'
    LIMIT 1;

    IF constraint_name IS NOT NULL THEN
        EXECUTE 'ALTER TABLE orders DROP CONSTRAINT ' || quote_ident(constraint_name);
    END IF;
END $$;

ALTER TABLE orders
    ADD CONSTRAINT chk_orders_status CHECK (
        status IN ('PENDING', 'CONFIRMED', 'PICKING', 'PACKED', 'OUT_FOR_DELIVERY', 'DELIVERED', 'CANCELLED')
    );

DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    SELECT tc.conname INTO constraint_name
    FROM pg_constraint tc
    WHERE tc.conrelid = 'order_status_history'::regclass
      AND tc.contype = 'c'
      AND pg_get_constraintdef(tc.oid) LIKE '%status%'
    LIMIT 1;

    IF constraint_name IS NOT NULL THEN
        EXECUTE 'ALTER TABLE order_status_history DROP CONSTRAINT ' || quote_ident(constraint_name);
    END IF;
END $$;

ALTER TABLE order_status_history
    ADD CONSTRAINT chk_order_status_history_status CHECK (
        status IN ('PENDING', 'CONFIRMED', 'PICKING', 'PACKED', 'OUT_FOR_DELIVERY', 'DELIVERED', 'CANCELLED')
    );

ALTER TABLE order_status_history
    ADD COLUMN actor_id BIGINT NULL;

ALTER TABLE order_status_history
    ADD COLUMN actor_role VARCHAR(20) NULL;

ALTER TABLE order_status_history
    ADD CONSTRAINT chk_order_status_history_actor_role CHECK (
        actor_role IS NULL OR actor_role IN ('CUSTOMER', 'ADMIN', 'SYSTEM')
    );
