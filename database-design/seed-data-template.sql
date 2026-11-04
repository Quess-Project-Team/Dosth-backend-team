-- ============================================================
-- DOSTH MVP - SEED DATA TEMPLATE
-- STATUS: DRAFT - NOT APPROVED FOR EXECUTION
--
-- This file is a planning template, NOT a Flyway migration.
-- Do not rename this to V2__... or execute it.
-- Replace placeholders only after business approval.
-- ============================================================


-- 1. DEVELOPMENT ADMIN ACCOUNT
-- Required confirmation:
--   Admin phone number (development/test number)
--
-- users has no password column. Authentication follows the
-- project's OTP flow. Never insert a plaintext OTP.
--
-- INSERT INTO users (phone, role, status)
-- VALUES ('<ADMIN_PHONE_TO_CONFIRM>', 'ADMIN', 'ACTIVE');


-- 2. SERVICE CATEGORIES
-- Required confirmation:
--   Approved category names (MVP expects 2-3 categories)
--   Category descriptions, if applicable
--
-- INSERT INTO categories (name, description, active)
-- VALUES ('<CATEGORY_NAME>', '<CATEGORY_DESCRIPTION>', TRUE);


-- 3. TASKS UNDER EACH CATEGORY
-- Required confirmation:
--   Approved task names for each category
--   Task descriptions, if applicable
--
-- The category must already exist.
--
-- INSERT INTO tasks (category_id, name, description, active)
-- SELECT id, '<TASK_NAME>', '<TASK_DESCRIPTION>', TRUE
-- FROM categories
-- WHERE name = '<CATEGORY_NAME>';


-- 4. CATEGORY RATE CONFIGURATION
-- Required confirmation:
--   Hourly rate (INR)
--   Minimum billable hours
--   Commission percentage
--   Effective start date/time
--
-- effective_to can remain NULL for the currently active rate.
-- Historical rate records must not be overwritten.
--
-- INSERT INTO category_rates (
--     category_id,
--     hourly_rate,
--     minimum_hours,
--     commission_percent,
--     effective_from,
--     effective_to
-- )
-- SELECT
--     id,
--     <HOURLY_RATE>,
--     <MINIMUM_HOURS>,
--     <COMMISSION_PERCENT>,
--     TIMESTAMPTZ '<EFFECTIVE_FROM_TIMESTAMP>',
--     NULL
-- FROM categories
-- WHERE name = '<CATEGORY_NAME>';


-- ============================================================
-- APPROVAL CHECKLIST
-- ============================================================
-- [ ] Development admin phone number confirmed
-- [ ] Category names approved
-- [ ] Category descriptions confirmed (if required)
-- [ ] Tasks approved under each category
-- [ ] Hourly rates approved
-- [ ] Minimum billable hours approved
-- [ ] Commission percentages approved
-- [ ] Effective date/time approved
-- [ ] Seed data reviewed by project lead
--
-- After approval:
-- 1. Replace placeholders with approved values.
-- 2. Validate category/task relationships.
-- 3. Review duplicate and unique-key risks.
-- 4. Prepare a proper Flyway V2 migration.
-- 5. Test V2 against the development database.
-- ============================================================
