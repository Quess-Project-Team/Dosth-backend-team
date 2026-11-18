-- V7__create_payments_and_ledger_schema.sql
-- Add payment gateway metadata and fee columns to payments table
ALTER TABLE "payments"
    ADD COLUMN IF NOT EXISTS "fee_amount" NUMERIC(12,2),
    ADD COLUMN IF NOT EXISTS "fee_tax_amount" NUMERIC(12,2),
    ADD COLUMN IF NOT EXISTS "fee_source" TEXT CHECK (fee_source IN ('ESTIMATED','ACTUAL')),
    ADD COLUMN IF NOT EXISTS "method" TEXT,
    ADD COLUMN IF NOT EXISTS "failure_reason" TEXT,
    ADD COLUMN IF NOT EXISTS "provider" TEXT;

-- Guarantee at most one SUCCESS payment per booking (partial unique index allowing retries for failed/pending attempts)
CREATE UNIQUE INDEX IF NOT EXISTS "uq_payments_booking_success"
    ON "payments" ("booking_id")
    WHERE status = 'SUCCESS';

-- Payment webhook events table: stores verified webhook payloads for idempotent event processing
CREATE TABLE IF NOT EXISTS "payment_webhook_events" (
    "id" BIGSERIAL PRIMARY KEY,
    "provider" TEXT NOT NULL,
    "event_id" TEXT NOT NULL,
    "event_type" TEXT NOT NULL,
    "payload" JSONB NOT NULL,
    "status" TEXT NOT NULL CHECK (status IN ('RECEIVED','PROCESSED','IGNORED','FAILED')),
    "error" TEXT,
    "received_at" TIMESTAMPTZ NOT NULL DEFAULT now(),
    "processed_at" TIMESTAMPTZ,
    CONSTRAINT "uq_payment_webhook_events_provider_event" UNIQUE ("provider", "event_id")
);

-- Ledger entries table: immutable financial audit trail
CREATE TABLE IF NOT EXISTS "ledger_entries" (
    "id" BIGSERIAL PRIMARY KEY,
    "payment_id" BIGINT NOT NULL REFERENCES "payments"("id"),
    "booking_id" BIGINT NOT NULL REFERENCES "bookings"("id"),
    "entry_type" TEXT NOT NULL CHECK (entry_type IN ('CUSTOMER_PAYMENT','PLATFORM_COMMISSION','GATEWAY_FEE','GATEWAY_FEE_TAX','HELPER_EARNING','ADJUSTMENT')),
    "beneficiary" TEXT NOT NULL CHECK (beneficiary IN ('CUSTOMER','PLATFORM','GATEWAY','HELPER')),
    "user_id" BIGINT REFERENCES "users"("id"),
    "amount" NUMERIC(12,2) NOT NULL CHECK (amount >= 0),
    "fee_source" TEXT,
    "created_at" TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Partial unique index ensuring exactly one entry per entry_type per payment (except ADJUSTMENT)
CREATE UNIQUE INDEX IF NOT EXISTS "uq_ledger_entries_payment_entry_type"
    ON "ledger_entries" ("payment_id", "entry_type")
    WHERE entry_type <> 'ADJUSTMENT';

CREATE INDEX IF NOT EXISTS "idx_ledger_entries_booking" ON "ledger_entries" ("booking_id");
CREATE INDEX IF NOT EXISTS "idx_ledger_entries_user" ON "ledger_entries" ("user_id");
CREATE INDEX IF NOT EXISTS "idx_ledger_entries_payment" ON "ledger_entries" ("payment_id");
