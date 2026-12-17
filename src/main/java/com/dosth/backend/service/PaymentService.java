package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.PaymentProperties;
import com.dosth.backend.dto.AdminPaymentPageResponse;
import com.dosth.backend.dto.AdminPaymentResponse;
import com.dosth.backend.dto.BillingRecordDto;
import com.dosth.backend.dto.BookingBillResponse;
import com.dosth.backend.dto.PaymentOrderResponse;
import com.dosth.backend.dto.PaymentSplitResponse;
import com.dosth.backend.dto.PaymentStatusResponse;
import com.dosth.backend.service.gateway.CreateOrderCommand;
import com.dosth.backend.service.gateway.GatewayOrder;
import com.dosth.backend.service.gateway.GatewayPaymentDetails;
import com.dosth.backend.service.gateway.ParsedWebhookEvent;
import com.dosth.backend.service.gateway.PaymentGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private static final Set<String> ALLOWED_PAYMENT_STATUSES = Set.of(
            "CREATED", "PENDING", "SUCCESS", "FAILED", "REFUNDED"
    );

    private final JdbcTemplate jdbcTemplate;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.dynamic.DynamicFinancialSnapshot dynamicFinancial;
    private final BillService billService;
    private final PaymentGateway paymentGateway;
    private final PaymentProperties properties;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txRequired;
    private final TransactionTemplate txRequiresNew;

    public PaymentService(
            JdbcTemplate jdbcTemplate,
            BillService billService,
            PaymentGateway paymentGateway,
            PaymentProperties properties,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.billService = billService;
        this.paymentGateway = paymentGateway;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.txRequired = new TransactionTemplate(transactionManager);
        this.txRequiresNew = new TransactionTemplate(transactionManager);
        this.txRequiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private record PreparedPaymentOrder(
            PaymentOrderResponse existingOrder,
            Long paymentId,
            BigDecimal total,
            long amountPaise,
            String currency,
            String provider
    ) {
    }

    public PaymentOrderResponse createOrder(Long customerUserId, Long bookingId) {
        PreparedPaymentOrder prepared = txRequired.execute(status -> {
            // 1. Verify booking exists and belongs to this customer
            String bookingSql = "SELECT id, customer_id, helper_id, status::text FROM bookings WHERE id = ?";
            List<BookingRecord> bookings = jdbcTemplate.query(bookingSql, (rs, rowNum) -> new BookingRecord(
                    rs.getLong("id"),
                    rs.getLong("customer_id"),
                    rs.getObject("helper_id") != null ? rs.getLong("helper_id") : null,
                    rs.getString("status")
            ), bookingId);

            if (bookings.isEmpty() || !bookings.get(0).customerId().equals(customerUserId)) {
                throw new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found");
            }

            BookingRecord booking = bookings.get(0);

            // 2. Check booking status
            if (!"COMPLETED".equalsIgnoreCase(booking.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "BOOKING_NOT_PAYABLE", "Booking is not completed");
            }

            // 3. Check if already paid
            Integer successPayments = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM payments WHERE booking_id = ? AND status = CAST('SUCCESS' AS payment_status)",
                    Integer.class,
                    bookingId
            );
            if (successPayments != null && successPayments > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "ALREADY_PAID", "Booking has already been paid");
            }

            // 4. Get bill (locks booking row inside TX 1 only)
            BillingRecordDto bill = billService.getOrCreateBill(bookingId);
            BigDecimal total = bill.totalAmount();
            if (total == null || total.compareTo(BigDecimal.ZERO) <= 0) {
                throw new ApiException(HttpStatus.CONFLICT, "BOOKING_NOTHING_TO_PAY", "Zero-amount booking does not require online payment");
            }
            long amountPaise = total.movePointRight(2).longValueExact();
            String currency = properties.getGateway().getCurrency();
            String provider = paymentGateway.providerName();

            // 5. Check for open payment (CREATED or PENDING) with same amount and an existing gateway order
            String openPaymentSql = """
                SELECT id, gateway, gateway_order_id, amount, currency, status::text
                FROM payments
                WHERE booking_id = ?
                  AND status IN (CAST('CREATED' AS payment_status), CAST('PENDING' AS payment_status))
                  AND amount = ?
                ORDER BY id DESC
                LIMIT 1
                """;

            List<OpenPaymentRecord> openPayments = jdbcTemplate.query(openPaymentSql, (rs, rowNum) -> new OpenPaymentRecord(
                    rs.getLong("id"),
                    rs.getString("gateway"),
                    rs.getString("gateway_order_id"),
                    rs.getBigDecimal("amount"),
                    rs.getString("currency"),
                    rs.getString("status")
            ), bookingId, total);

            if (!openPayments.isEmpty()) {
                OpenPaymentRecord open = openPayments.get(0);
                if (open.gatewayOrderId() != null && !open.gatewayOrderId().isBlank()) {
                    return new PreparedPaymentOrder(
                            new PaymentOrderResponse(
                                    open.id(),
                                    bookingId,
                                    open.gateway(),
                                    open.gatewayOrderId(),
                                    open.amount(),
                                    amountPaise,
                                    open.currency(),
                                    paymentGateway.publicKeyId(),
                                    open.status()
                            ),
                            null, null, 0L, null, null
                    );
                }
            }

            // 6. Insert new payments row before releasing the booking lock
            Long paymentId = jdbcTemplate.queryForObject("""
                INSERT INTO payments (booking_id, gateway, amount, currency, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, CAST('CREATED' AS payment_status), NOW(), NOW())
                RETURNING id
                """, Long.class, bookingId, provider, total, currency);

            return new PreparedPaymentOrder(null, paymentId, total, amountPaise, currency, provider);
        });

        if (prepared == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Failed to prepare payment order");
        }
        if (prepared.existingOrder() != null) {
            return prepared.existingOrder();
        }

        // 7. Create gateway order outside any DB lock or transaction
        String receipt = "rcpt_" + prepared.paymentId();
        Map<String, Object> notes = Map.of(
                "bookingId", String.valueOf(bookingId),
                "paymentId", String.valueOf(prepared.paymentId())
        );

        GatewayOrder gatewayOrder;
        try {
            gatewayOrder = paymentGateway.createOrder(new CreateOrderCommand(
                    receipt, prepared.amountPaise(), prepared.currency(), notes
            ));
        } catch (Exception e) {
            String reason = e.getMessage() != null ? e.getMessage() : "Gateway call failed";
            txRequiresNew.executeWithoutResult(status -> jdbcTemplate.update(
                    "UPDATE payments SET status = CAST('FAILED' AS payment_status), failure_reason = ?, updated_at = NOW() WHERE id = ?",
                    reason,
                    prepared.paymentId()
            ));
            throw e;
        }

        // 8. Persist gateway order id in a fresh transaction
        txRequired.executeWithoutResult(status -> jdbcTemplate.update(
                "UPDATE payments SET gateway_order_id = ?, updated_at = NOW() WHERE id = ?",
                gatewayOrder.orderId(),
                prepared.paymentId()
        ));

        return new PaymentOrderResponse(
                prepared.paymentId(),
                bookingId,
                prepared.provider(),
                gatewayOrder.orderId(),
                prepared.total(),
                prepared.amountPaise(),
                prepared.currency(),
                paymentGateway.publicKeyId(),
                "CREATED"
        );
    }

    @Transactional
    public void handleWebhook(byte[] rawBody, Map<String, String> headers) {
        String signature = findHeaderIgnoreCase(headers, "X-Razorpay-Signature");

        if (!paymentGateway.verifyWebhookSignature(rawBody, signature)) {
            log.warn("Invalid webhook signature received");
            throw new ApiException(HttpStatus.BAD_REQUEST, "WEBHOOK_SIGNATURE_INVALID", "Invalid webhook signature");
        }

        ParsedWebhookEvent event = paymentGateway.parseWebhook(rawBody, headers);

        // Deduplication in database
        String insertEventSql = """
            INSERT INTO payment_webhook_events (provider, event_id, event_type, payload, status, received_at)
            VALUES (?, ?, ?, CAST(? AS jsonb), 'RECEIVED', NOW())
            ON CONFLICT (provider, event_id) DO NOTHING
            """;

        int rows = jdbcTemplate.update(insertEventSql,
                paymentGateway.providerName(),
                event.eventId(),
                event.eventType(),
                event.rawPayload()
        );

        if (rows == 0) {
            log.info("Duplicate webhook event ignored: provider={}, eventId={}", paymentGateway.providerName(), event.eventId());
            return;
        }

        String eventType = event.eventType();
        if ("payment.captured".equalsIgnoreCase(eventType) || "order.paid".equalsIgnoreCase(eventType)) {
            processPaymentSuccess(event);
        } else if ("payment.failed".equalsIgnoreCase(eventType)) {
            processPaymentFailed(event);
        } else {
            jdbcTemplate.update(
                    "UPDATE payment_webhook_events SET status = 'IGNORED', processed_at = NOW() WHERE provider = ? AND event_id = ?",
                    paymentGateway.providerName(),
                    event.eventId()
            );
        }
    }

    private void processPaymentSuccess(ParsedWebhookEvent event) {
        GatewayPaymentDetails details = event.paymentDetails();
        if (details == null) {
            markEventIgnored(event.eventId(), "Missing payment details in webhook");
            return;
        }

        String orderId = details.orderId();
        String paymentId = details.paymentId();

        String paymentQuery = """
            SELECT p.id, p.booking_id, p.amount, p.currency, p.status::text as status,
                   b.customer_id, b.helper_id, b.commission_percent_snapshot
            FROM payments p
            JOIN bookings b ON b.id = p.booking_id
            WHERE p.gateway_order_id = ?
            """;

        List<PaymentRow> payments = jdbcTemplate.query(paymentQuery, (rs, rowNum) -> new PaymentRow(
                rs.getLong("id"),
                rs.getLong("booking_id"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getString("status"),
                rs.getLong("customer_id"),
                rs.getObject("helper_id") != null ? rs.getLong("helper_id") : null,
                rs.getBigDecimal("commission_percent_snapshot")
        ), orderId);

        if (payments.isEmpty()) {
            log.warn("Unknown order ID in payment success webhook: orderId={}, paymentId={}", orderId, paymentId);
            markEventIgnored(event.eventId(), "Unknown order ID");
            return;
        }

        PaymentRow row = payments.get(0);

        // Verify amount & currency
        long expectedPaise = row.amount().movePointRight(2).longValueExact();
        if (details.amountPaise() != expectedPaise || !row.currency().equalsIgnoreCase(details.currency())) {
            log.warn("Amount/currency mismatch in webhook: expected {} {}, got {} {}",
                    expectedPaise, row.currency(), details.amountPaise(), details.currency());
            jdbcTemplate.update(
                    "UPDATE payment_webhook_events SET status = 'FAILED', error = 'Amount or currency mismatch', processed_at = NOW() WHERE provider = ? AND event_id = ?",
                    paymentGateway.providerName(),
                    event.eventId()
            );
            return;
        }

        // Determine fee and tax
        BigDecimal actualFee = details.feePaise() != null ? BigDecimal.valueOf(details.feePaise()).movePointLeft(2) : null;
        BigDecimal actualTax = details.taxPaise() != null ? BigDecimal.valueOf(details.taxPaise()).movePointLeft(2) : null;

        if (actualFee == null && paymentId != null) {
            try {
                Optional<GatewayPaymentDetails> fetched = paymentGateway.fetchPaymentDetails(paymentId);
                if (fetched.isPresent()) {
                    if (fetched.get().feePaise() != null) {
                        actualFee = BigDecimal.valueOf(fetched.get().feePaise()).movePointLeft(2);
                    }
                    if (fetched.get().taxPaise() != null) {
                        actualTax = BigDecimal.valueOf(fetched.get().taxPaise()).movePointLeft(2);
                    }
                }
            } catch (Exception e) {
                log.warn("Could not fetch payment details for {}: {}", paymentId, e.getMessage());
            }
        }

        BigDecimal commPercent = row.commissionPercentSnapshot() != null
                ? row.commissionPercentSnapshot()
                : properties.getCommission().getDefaultPercent();

        PaymentSplitCalculator.PaymentSplit split = PaymentSplitCalculator.calculate(
                row.amount(),
                commPercent,
                properties.getFee().getEstimatePercent(),
                properties.getFee().getGstPercentOnFee(),
                actualFee,
                actualTax
        );

        if(dynamicFinancial!=null)split=dynamicFinancial.adjustSplit(row.bookingId(),split);

        // Conditional update of payments (ensure exactly one SUCCESS transition)
        int updated = jdbcTemplate.update("""
            UPDATE payments
            SET status = CAST('SUCCESS' AS payment_status),
                gateway_payment_id = ?,
                method = ?,
                fee_amount = ?,
                fee_tax_amount = ?,
                fee_source = ?,
                paid_at = NOW(),
                updated_at = NOW()
            WHERE id = ? AND status <> CAST('SUCCESS' AS payment_status)
            """,
                paymentId,
                details.method(),
                split.gatewayFee(),
                split.gatewayTax(),
                split.feeSource(),
                row.id()
        );

        if (updated > 0) {
            // Update booking to PAID
            jdbcTemplate.update("""
                UPDATE bookings
                SET status = CAST('PAID' AS booking_status),
                    updated_at = NOW()
                WHERE id = ? AND status = CAST('COMPLETED' AS booking_status)
                """, row.bookingId());

            // Write booking event
            try {
                Map<String, Object> payload = Map.of(
                        "paymentId", row.id(),
                        "gatewayPaymentId", paymentId != null ? paymentId : "",
                        "amount", row.amount().toString()
                );
                jdbcTemplate.update("""
                    INSERT INTO booking_events (booking_id, event_type, actor_user_id, payload, occurred_at)
                    VALUES (?, 'BOOKING_PAID', NULL, CAST(? AS jsonb), NOW())
                    """, row.bookingId(), objectMapper.writeValueAsString(payload));
            } catch (Exception e) {
                log.warn("Failed to serialize booking event payload: {}", e.getMessage());
            }

            // Write ledger entries (5 entries) only for positive payment amounts
            if (split.total().compareTo(BigDecimal.ZERO) > 0) {
                // 1. CUSTOMER_PAYMENT
                jdbcTemplate.update("""
                    INSERT INTO ledger_entries (payment_id, booking_id, entry_type, beneficiary, user_id, amount, fee_source, created_at)
                    VALUES (?, ?, 'CUSTOMER_PAYMENT', 'CUSTOMER', ?, ?, NULL, NOW())
                    ON CONFLICT (payment_id, entry_type) WHERE entry_type <> 'ADJUSTMENT' DO NOTHING
                    """, row.id(), row.bookingId(), row.customerId(), split.total());

                // 2. PLATFORM_COMMISSION
                jdbcTemplate.update("""
                    INSERT INTO ledger_entries (payment_id, booking_id, entry_type, beneficiary, user_id, amount, fee_source, created_at)
                    VALUES (?, ?, 'PLATFORM_COMMISSION', 'PLATFORM', NULL, ?, NULL, NOW())
                    ON CONFLICT (payment_id, entry_type) WHERE entry_type <> 'ADJUSTMENT' DO NOTHING
                    """, row.id(), row.bookingId(), split.commission());

                // 3. GATEWAY_FEE
                jdbcTemplate.update("""
                    INSERT INTO ledger_entries (payment_id, booking_id, entry_type, beneficiary, user_id, amount, fee_source, created_at)
                    VALUES (?, ?, 'GATEWAY_FEE', 'GATEWAY', NULL, ?, ?, NOW())
                    ON CONFLICT (payment_id, entry_type) WHERE entry_type <> 'ADJUSTMENT' DO NOTHING
                    """, row.id(), row.bookingId(), split.gatewayFee(), split.feeSource());

                // 4. GATEWAY_FEE_TAX
                jdbcTemplate.update("""
                    INSERT INTO ledger_entries (payment_id, booking_id, entry_type, beneficiary, user_id, amount, fee_source, created_at)
                    VALUES (?, ?, 'GATEWAY_FEE_TAX', 'GATEWAY', NULL, ?, ?, NOW())
                    ON CONFLICT (payment_id, entry_type) WHERE entry_type <> 'ADJUSTMENT' DO NOTHING
                    """, row.id(), row.bookingId(), split.gatewayTax(), split.feeSource());

                // 5. HELPER_EARNING
                jdbcTemplate.update("""
                    INSERT INTO ledger_entries (payment_id, booking_id, entry_type, beneficiary, user_id, amount, fee_source, created_at)
                    VALUES (?, ?, 'HELPER_EARNING', 'HELPER', ?, ?, NULL, NOW())
                    ON CONFLICT (payment_id, entry_type) WHERE entry_type <> 'ADJUSTMENT' DO NOTHING
                    """, row.id(), row.bookingId(), row.helperId(), split.helperEarning());
            }
        }

        jdbcTemplate.update(
                "UPDATE payment_webhook_events SET status = 'PROCESSED', processed_at = NOW() WHERE provider = ? AND event_id = ?",
                paymentGateway.providerName(),
                event.eventId()
        );
    }

    private void processPaymentFailed(ParsedWebhookEvent event) {
        GatewayPaymentDetails details = event.paymentDetails();
        if (details != null && details.orderId() != null) {
            jdbcTemplate.update("""
                UPDATE payments
                SET status = CAST('FAILED' AS payment_status),
                    failure_reason = ?,
                    updated_at = NOW()
                WHERE gateway_order_id = ? AND status <> CAST('SUCCESS' AS payment_status)
                """,
                    details.errorDescription() != null ? details.errorDescription() : "Payment failed at gateway",
                    details.orderId()
            );
        }

        jdbcTemplate.update(
                "UPDATE payment_webhook_events SET status = 'PROCESSED', processed_at = NOW() WHERE provider = ? AND event_id = ?",
                paymentGateway.providerName(),
                event.eventId()
        );
    }

    private void markEventIgnored(String eventId, String reason) {
        jdbcTemplate.update(
                "UPDATE payment_webhook_events SET status = 'IGNORED', error = ?, processed_at = NOW() WHERE provider = ? AND event_id = ?",
                reason,
                paymentGateway.providerName(),
                eventId
        );
    }

    @Transactional(readOnly = true)
    public PaymentStatusResponse verifyPaymentStatus(Long customerUserId, Long paymentId, String orderId) {
        String normalizedOrderId = (orderId != null && !orderId.isBlank()) ? orderId.trim() : null;
        if (paymentId == null && normalizedOrderId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Either paymentId or orderId is required");
        }
        if (paymentId != null && paymentId <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "paymentId must be a positive number");
        }

        String sql = """
            SELECT p.id, p.booking_id, p.status::text as payment_status, p.gateway_order_id,
                   p.gateway_payment_id, p.amount, p.currency, p.paid_at,
                   b.customer_id, b.status::text as booking_status
            FROM payments p
            JOIN bookings b ON b.id = p.booking_id
            WHERE b.customer_id = ?
              AND (CAST(? AS bigint) IS NULL OR p.id = ?)
              AND (CAST(? AS text) IS NULL OR p.gateway_order_id = ?)
            ORDER BY p.id DESC
            LIMIT 1
            """;

        List<PaymentStatusResponse> results = jdbcTemplate.query(sql, (rs, rowNum) -> new PaymentStatusResponse(
                rs.getLong("id"),
                rs.getLong("booking_id"),
                rs.getString("payment_status"),
                rs.getString("gateway_order_id"),
                rs.getString("gateway_payment_id"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getString("booking_status"),
                rs.getTimestamp("paid_at") != null ? rs.getTimestamp("paid_at").toInstant() : null
        ), customerUserId, paymentId, paymentId, normalizedOrderId, normalizedOrderId);

        if (results.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "Payment record not found");
        }

        return results.get(0);
    }

    @Transactional
    public BookingBillResponse getBillForUser(Long userId, String userRole, Long bookingId) {
        String bookingSql = "SELECT id, customer_id, helper_id FROM bookings WHERE id = ?";
        List<BookingRecord> bookings = jdbcTemplate.query(bookingSql, (rs, rowNum) -> new BookingRecord(
                rs.getLong("id"),
                rs.getLong("customer_id"),
                rs.getObject("helper_id") != null ? rs.getLong("helper_id") : null,
                ""
        ), bookingId);

        if (bookings.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found");
        }

        BookingRecord booking = bookings.get(0);

        boolean isAuthorized = "ADMIN".equalsIgnoreCase(userRole)
                || (booking.customerId() != null && booking.customerId().equals(userId))
                || (booking.helperId() != null && booking.helperId().equals(userId));

        if (!isAuthorized) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found");
        }

        BillingRecordDto bill = billService.getBillForRead(bookingId);

        // Check if there is an actual payment split recorded in ledger
        String ledgerSql = "SELECT entry_type, amount, fee_source FROM ledger_entries WHERE booking_id = ?";
        List<LedgerRow> ledger = jdbcTemplate.query(ledgerSql, (rs, rowNum) -> new LedgerRow(
                rs.getString("entry_type"),
                rs.getBigDecimal("amount"),
                rs.getString("fee_source")
        ), bookingId);

        PaymentSplitResponse splitResponse;
        if (!ledger.isEmpty()) {
            BigDecimal comm = BigDecimal.ZERO;
            BigDecimal fee = BigDecimal.ZERO;
            BigDecimal tax = BigDecimal.ZERO;
            BigDecimal helper = BigDecimal.ZERO;
            String source = "ACTUAL";

            for (LedgerRow l : ledger) {
                switch (l.entryType()) {
                    case "PLATFORM_COMMISSION" -> comm = l.amount();
                    case "GATEWAY_FEE" -> {
                        fee = l.amount();
                        if (l.feeSource() != null) source = l.feeSource();
                    }
                    case "GATEWAY_FEE_TAX" -> tax = l.amount();
                    case "HELPER_EARNING" -> helper = l.amount();
                }
            }
            splitResponse = new PaymentSplitResponse(comm, fee, tax, helper, source);
        } else {
            // Preview
            PaymentSplitCalculator.PaymentSplit preview = PaymentSplitCalculator.calculate(
                    bill.totalAmount(),
                    bill.commissionPercentSnapshot(),
                    properties.getFee().getEstimatePercent(),
                    properties.getFee().getGstPercentOnFee(),
                    null,
                    null
            );
            if(dynamicFinancial!=null)preview=dynamicFinancial.adjustSplit(bookingId,preview);
            splitResponse = new PaymentSplitResponse(
                    preview.commission(),
                    preview.gatewayFee(),
                    preview.gatewayTax(),
                    preview.helperEarning(),
                    preview.feeSource()
            );
        }

        return new BookingBillResponse(
                bookingId,
                bill.hourlyRateSnapshot(),
                bill.minimumHoursSnapshot(),
                bill.actualMinutes(),
                bill.billableMinutes(),
                bill.subtotalAmount(),
                bill.commissionPercentSnapshot(),
                bill.commissionAmount(),
                bill.totalAmount(),
                splitResponse,
                bill.id()==null?"PREVIEW_NOT_POSTED":"RECORDED",
                billService.durationBasis(bill),properties.getGateway().getCurrency()
        );
    }

    @Transactional(readOnly = true)
    public AdminPaymentPageResponse listAdminPayments(
            int page,
            int size,
            String status,
            Long bookingId,
            Instant from,
            Instant to
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int offset = safePage * safeSize;

        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();

        if (status != null && !status.isBlank()) {
            String normalizedStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_PAYMENT_STATUSES.contains(normalizedStatus)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid payment status: " + status);
            }
            where.append(" AND status = CAST(? AS payment_status) ");
            params.add(normalizedStatus);
        }
        if (bookingId != null) {
            where.append(" AND booking_id = ? ");
            params.add(bookingId);
        }
        if (from != null) {
            where.append(" AND created_at >= ? ");
            params.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ? ");
            params.add(Timestamp.from(to));
        }

        String countSql = "SELECT count(*) FROM payments " + where;
        Long totalElements = jdbcTemplate.queryForObject(countSql, Long.class, params.toArray());
        long total = totalElements != null ? totalElements : 0L;

        String selectSql = """
            SELECT id, booking_id, gateway, gateway_order_id, gateway_payment_id,
                   amount, currency, status::text, method, fee_amount, fee_tax_amount,
                   fee_source, failure_reason, paid_at, created_at
            FROM payments
            """ + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?";

        List<Object> selectParams = new ArrayList<>(params);
        selectParams.add(safeSize);
        selectParams.add(offset);

        List<AdminPaymentResponse> content = jdbcTemplate.query(selectSql, (rs, rowNum) -> new AdminPaymentResponse(
                rs.getLong("id"),
                rs.getLong("booking_id"),
                rs.getString("gateway"),
                rs.getString("gateway_order_id"),
                rs.getString("gateway_payment_id"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getString("status"),
                rs.getString("method"),
                rs.getBigDecimal("fee_amount"),
                rs.getBigDecimal("fee_tax_amount"),
                rs.getString("fee_source"),
                rs.getString("failure_reason"),
                rs.getTimestamp("paid_at") != null ? rs.getTimestamp("paid_at").toInstant() : null,
                rs.getTimestamp("created_at").toInstant()
        ), selectParams.toArray());

        int totalPages = safeSize > 0 ? (int) Math.ceil((double) total / safeSize) : 0;
        boolean first = safePage == 0;
        boolean last = safePage >= Math.max(0, totalPages - 1);

        return new AdminPaymentPageResponse(content, safePage, safeSize, total, totalPages, first, last);
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String targetName) {
        if (headers == null || targetName == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private record BookingRecord(Long id, Long customerId, Long helperId, String status) {
    }

    private record OpenPaymentRecord(Long id, String gateway, String gatewayOrderId, BigDecimal amount, String currency, String status) {
    }

    private record PaymentRow(Long id, Long bookingId, BigDecimal amount, String currency, String status, Long customerId, Long helperId, BigDecimal commissionPercentSnapshot) {
    }

    private record LedgerRow(String entryType, BigDecimal amount, String feeSource) {
    }
}
