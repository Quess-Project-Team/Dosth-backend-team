# Payment Management Architecture & Specification

## 1. Overview & Business Flow

DOSTH implements an end-to-end payment lifecycle designed to support both local development via a high-fidelity **Mock Gateway** and production deployment via **Razorpay** with zero code changes.

### Sequence Flow Diagram

```
Customer                    Backend                    Payment Gateway
   |                           |                              |
   |-- 1. Helper completes job |                              |
   |                           |-- 2. Calculates Bill &       |
   |                           |      Snapshots Rates         |
   |-- 3. POST /payments/order |                              |
   |                           |-- 4. Creates Order --------->|
   |                           |<-- 5. Returns Order ID ------|
   |<-- 6. Returns Order Info -|                              |
   |                           |                              |
   |-- 7. Completes Checkout -------------------------------->|
   |                                                          |
   |                                  8. Webhook Delivery ----|
   |                           |<-------- (Signed Payload) ---|
   |                           |                              |
   |                           |-- 9. Verify Signature        |
   |                           |-- 10. Deduplicate Event ID   |
   |                           |-- 11. Match Amount & Currency|
   |                           |-- 12. Transition Payment     |
   |                           |       to SUCCESS             |
   |                           |-- 13. Transition Booking     |
   |                           |       to PAID                |
   |                           |-- 14. Record 5 Ledger Entries|
   |                           |-- 15. Return 200 OK -------->|
```

### Key Rules
- **Server Authority**: The client never specifies the payable amount. The payable amount is calculated server-side from `billing_records` and booking rate snapshots.
- **Webhook Trust**: Client checkout callbacks never mark any booking or payment as `PAID`. Only a cryptographically verified webhook from the payment gateway transitions state.

---

## 2. Money Split Model

Dosth takes a 10% platform commission on the customer bill. The payment gateway transaction fee and GST on the fee are then deducted, and the remainder belongs to the helper:

$$\text{commission} = \text{round}\left(\text{total} \times \frac{\text{commission\_percent}}{100}\right)$$

$$\text{gateway\_fee} = \text{actual fee from gateway if known, else } \text{round}\left(\text{total} \times \frac{\text{fee\_percent}}{100}\right)$$

$$\text{gateway\_tax} = \text{actual tax from gateway if known, else } \text{round}\left(\text{gateway\_fee} \times \frac{\text{gst\_percent}}{100}\right)$$

$$\text{helper\_earning} = \text{total} - \text{commission} - \text{gateway\_fee} - \text{gateway\_tax}$$

### Worked Example (Defaults: 10% Commission, 2% Gateway Fee, 18% GST on Fee)
- **Total Customer Bill**: ₹450.00
- **Platform Commission (10%)**: ₹45.00
- **Gateway Fee (2%)**: ₹9.00
- **Gateway GST (18% of ₹9.00)**: ₹1.62
- **Helper Earning**: ₹450.00 - ₹45.00 - ₹9.00 - ₹1.62 = **₹394.38**
- *(If GST on fee is 0% by configuration, Helper Earning is ₹396.00)*

### Invariant Guarantee
$$\text{CUSTOMER\_PAYMENT} = \text{PLATFORM\_COMMISSION} + \text{GATEWAY\_FEE} + \text{GATEWAY\_FEE\_TAX} + \text{HELPER\_EARNING}$$

If rounding or excessive gateway fees would cause helper earnings to become negative, helper earnings are floored at `0.00`, and the platform absorbs the shortfall by adjusting platform commission.

---

## 3. Configuration Reference

| Property | Environment Variable | Default Value | Description |
|---|---|---|---|
| `payment.gateway.provider` | `PAYMENT_GATEWAY_PROVIDER` | `mock` | Active gateway adapter (`mock` or `razorpay`) |
| `payment.gateway.currency` | — | `INR` | Three-letter currency code |
| `payment.razorpay.key-id` | `RAZORPAY_KEY_ID` | `""` | Razorpay API Key ID |
| `payment.razorpay.key-secret` | `RAZORPAY_KEY_SECRET` | `""` | Razorpay API Key Secret |
| `payment.razorpay.webhook-secret` | `RAZORPAY_WEBHOOK_SECRET` | `""` | Secret configured on Razorpay Webhook Dashboard |
| `payment.razorpay.base-url` | — | `https://api.razorpay.com/v1` | Razorpay API Base URL |
| `payment.razorpay.connect-timeout-ms` | — | `3000` | HTTP connection timeout in milliseconds |
| `payment.razorpay.read-timeout-ms` | — | `8000` | HTTP read timeout in milliseconds |
| `payment.mock.webhook-secret` | `PAYMENT_MOCK_WEBHOOK_SECRET` | `dosth_mock_webhook_secret_dev_only` | HMAC signing secret used by mock webhook simulator |
| `payment.commission.default-percent` | — | `10.00` | Default platform commission percentage |
| `payment.fee.estimate-percent` | — | `2.00` | Estimated gateway transaction fee percentage |
| `payment.fee.gst-percent-on-fee` | — | `18.00` | GST percentage charged on gateway transaction fee |

### Startup Fail-Fast Guarantees
1. If `payment.gateway.provider=razorpay` and any of `key-id`, `key-secret`, or `webhook-secret` is blank, application startup aborts with an `IllegalStateException` naming the missing property without exposing any secret values.
2. If `payment.gateway.provider=mock` and the active Spring profile is `prod` or `production`, application startup aborts immediately.

---

## 4. How to Switch to Razorpay When Credentials Arrive

Follow these numbered steps to activate Razorpay in production or staging environments:

1. **Obtain Razorpay API Keys**: Generate a Key ID and Key Secret from the Razorpay Dashboard (under Settings -> API Keys).
2. **Configure Environment Variables**:
   Export the following environment variables in your deployment environment (never commit these into Git or `.env` files):
   ```bash
   export PAYMENT_GATEWAY_PROVIDER=razorpay
   export RAZORPAY_KEY_ID="rzp_live_xxxxxxxxxxxxxx"
   export RAZORPAY_KEY_SECRET="your_live_key_secret"
   export RAZORPAY_WEBHOOK_SECRET="your_configured_webhook_secret"
   ```
3. **Restart the Application**: Restart the DOSTH backend service to load the new provider and validate configurations.
4. **Expose HTTPS Endpoint for Webhooks**: Ensure the webhook URL (`https://<domain>/api/v1/payments/webhook`) is publicly accessible over HTTPS (or use an HTTPS tunnel such as Cloudflare Tunnel / ngrok for staging/local testing).
5. **Register Webhook in Razorpay Dashboard**:
   - Go to Razorpay Dashboard -> Settings -> Webhooks -> Add New Webhook.
   - Webhook URL: `https://<domain>/api/v1/payments/webhook`
   - Secret: Enter the exact secret configured in `RAZORPAY_WEBHOOK_SECRET`.
   - Active Events:
     - `payment.captured`
     - `payment.failed`
     - `order.paid`
6. **Verify End-to-End**: Execute test payments using the Postman Collection's `Real Razorpay (after keys)` folder.

### Environment Passthrough for Docker Compose / CI Maintainers
The container environment must receive these variables from host/secrets:
```yaml
environment:
  - PAYMENT_GATEWAY_PROVIDER=${PAYMENT_GATEWAY_PROVIDER:-mock}
  - RAZORPAY_KEY_ID=${RAZORPAY_KEY_ID:-}
  - RAZORPAY_KEY_SECRET=${RAZORPAY_KEY_SECRET:-}
  - RAZORPAY_WEBHOOK_SECRET=${RAZORPAY_WEBHOOK_SECRET:-}
  - PAYMENT_MOCK_WEBHOOK_SECRET=${PAYMENT_MOCK_WEBHOOK_SECRET:-dosth_mock_webhook_secret_dev_only}
```

---

## 5. Idempotency, Concurrency & Security

1. **Webhook Deduplication**:
   Every incoming verified webhook is inserted into `payment_webhook_events` with `ON CONFLICT (provider, event_id) DO NOTHING`. If 0 rows are affected, it is recognized as a duplicate delivery and returns an immediate HTTP 200 no-op.
2. **Dual-Event Concurrency Protection**:
   If a gateway delivers both `order.paid` and `payment.captured` for the same transaction, or if concurrent retries occur:
   - The database update uses conditional check: `WHERE id = ? AND status <> CAST('SUCCESS' AS payment_status)`. Only the first thread transitions the row and obtains row count > 0.
   - The `ledger_entries` table enforces `UNIQUE (payment_id, entry_type) WHERE entry_type <> 'ADJUSTMENT'`. Duplicate inserts are rejected at the database level.
3. **Amount Tamper Protection**:
   The webhook handler parses the payment entity amount (in paise) and verifies that it equals the recorded bill amount in the database. Any discrepancy marks the webhook event `FAILED`, emits a security alert log, and refuses to mark the booking `PAID`.
4. **Read-Only Status Verification**:
   The `POST /api/v1/payments/verify` endpoint is purely an idempotent read-only query returning current state. It never modifies database records.

---

## 6. API Error Codes

| Status | Code | Message / Trigger |
|---|---|---|
| `400` | `WEBHOOK_SIGNATURE_INVALID` | HMAC-SHA256 signature verification failed on raw webhook body. |
| `400` | `VALIDATION_ERROR` | Request body failed field validation, unknown fields were provided, or `POST /api/v1/payments/verify` omitted both `paymentId` and `orderId`. |
| `404` | `BOOKING_NOT_FOUND` | Booking ID not found or not owned by calling user. |
| `404` | `PAYMENT_NOT_FOUND` | Payment ID / order ID not found or not owned by calling user. |
| `409` | `BOOKING_NOT_PAYABLE` | Booking is not in `COMPLETED` status. |
| `409` | `BOOKING_NOTHING_TO_PAY` | Calculated bill total is zero (`<= 0`); no gateway order is required. |
| `409` | `ALREADY_PAID` | Booking already has a payment in `SUCCESS` status. |
| `503` | `PAYMENT_GATEWAY_UNAVAILABLE` | External gateway connectivity failure, 5xx, or network timeout. |

---

## 7. Out of Scope for MVP

1. **Automated Helper Payouts**: Automated bank/UPI payouts to helpers are out of scope. Helper earnings are recorded in `ledger_entries` as an append-only balance ledger.
2. **Refunds & Chargebacks**: Automated refund flows and dispute clawbacks are deferred to post-MVP operations.
3. **Multi-Split Escrow Accounts**: Razorpay Route / automated marketplace splits are not enabled; all funds are collected into the primary merchant account.

---

## 8. Open Business Questions for Team Lead

1. **Gateway Fee Burden**: Currently, the gateway fee (and tax on fee) is deducted from the helper's share. If the business decides that Dosth should bear the fee instead, the calculation rule in `PaymentSplitCalculator` would deduct fees from platform commission.
2. **GST Invoice Requirements**: Clarify whether customer invoices should separately itemize GST on platform commission vs GST on services provided by the helper.
3. **Cancellation Fees**: Determine whether late cancellation charges should generate a partial billing record and gateway order.
4. **Rounding Policy on Odd Paise**: Confirm that standard `HALF_UP` scale 2 rounding with platform absorbing rounding difference satisfies accounting requirements.
