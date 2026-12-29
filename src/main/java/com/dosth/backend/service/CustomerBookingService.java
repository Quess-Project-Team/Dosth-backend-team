package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.PaymentProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dynamic.ScheduledBookingTimePolicy;
import com.dosth.backend.dto.CustomerMobileDtos.*;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.CustomerBookingRepository;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.dosth.backend.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

@Service
public class CustomerBookingService {

    private final CustomerBookingRepository bookingRepository;
    private final CustomerCatalogRepository catalogRepository;
    private final UserRepository userRepository;
    private final PaymentProperties paymentProperties;
    private final ObjectProvider<HelperJobService> helperJobService;
    private final ObjectProvider<HelperOvertimeService> helperOvertimeService;
    private final JdbcTemplate jdbcTemplate;
    private final ScheduledBookingTimePolicy scheduledTimePolicy;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledCapacityAdmissionService scheduledCapacity;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HelperDispatchService dispatch;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentProjectionService scheduledProjection;
    @org.springframework.beans.factory.annotation.Value("${helper.workflows.automatic-dispatch:false}")
    private boolean automaticDispatch;

    @org.springframework.beans.factory.annotation.Autowired
    public CustomerBookingService(
            CustomerBookingRepository bookingRepository,
            CustomerCatalogRepository catalogRepository,
            UserRepository userRepository,
            PaymentProperties paymentProperties,
            ObjectProvider<HelperJobService> helperJobService,
            ObjectProvider<HelperOvertimeService> helperOvertimeService,
            JdbcTemplate jdbcTemplate,
            ScheduledBookingTimePolicy scheduledTimePolicy,
            @org.springframework.beans.factory.annotation.Qualifier("helperMobileClock") Clock clock
    ) {
        this.bookingRepository = bookingRepository;
        this.catalogRepository = catalogRepository;
        this.userRepository = userRepository;
        this.paymentProperties = paymentProperties;
        this.helperJobService = helperJobService;
        this.helperOvertimeService = helperOvertimeService;
        this.jdbcTemplate = jdbcTemplate;
        this.scheduledTimePolicy = scheduledTimePolicy;
        this.clock = clock;
    }

    public CustomerBookingService(CustomerBookingRepository bookingRepository,
            CustomerCatalogRepository catalogRepository, UserRepository userRepository,
            PaymentProperties paymentProperties, ObjectProvider<HelperJobService> helperJobService,
            ObjectProvider<HelperOvertimeService> helperOvertimeService, JdbcTemplate jdbcTemplate) {
        this(bookingRepository, catalogRepository, userRepository, paymentProperties, helperJobService,
                helperOvertimeService, jdbcTemplate,
                new ScheduledBookingTimePolicy(ScheduledFulfilmentProperties.defaults()), Clock.systemUTC());
    }

    @Transactional(readOnly = true)
    public BookingEstimateResponse estimatePrice(BookingEstimateRequest request) {
        if (request == null || request.categoryId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Category ID is required");
        }

        CategoryFormConfigResponse config = catalogRepository.getCategoryFormConfig(request.categoryId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found or inactive"));

        BigDecimal requestedHours = request.estimatedHours() != null ? request.estimatedHours() : config.minimumHours();
        BigDecimal effectiveHours = requestedHours.max(config.minimumHours());
        BigDecimal hourlyRate = config.hourlyRate();

        BigDecimal basePrice = hourlyRate.multiply(effectiveHours).setScale(2, RoundingMode.HALF_UP);

        BigDecimal feePercent = (paymentProperties != null && paymentProperties.getFee() != null && paymentProperties.getFee().getEstimatePercent() != null)
                ? paymentProperties.getFee().getEstimatePercent()
                : new BigDecimal("2.00");
        BigDecimal gstPercent = (paymentProperties != null && paymentProperties.getFee() != null && paymentProperties.getFee().getGstPercentOnFee() != null)
                ? paymentProperties.getFee().getGstPercentOnFee()
                : new BigDecimal("18.00");

        BigDecimal feeAmount = basePrice.multiply(feePercent).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        BigDecimal taxAmount = feeAmount.multiply(gstPercent).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        BigDecimal totalEstimate = basePrice.add(feeAmount).add(taxAmount).setScale(2, RoundingMode.HALF_UP);

        return new BookingEstimateResponse(
                config.categoryId(),
                config.categoryName(),
                request.taskIds() != null ? request.taskIds() : List.of(),
                effectiveHours,
                hourlyRate,
                basePrice,
                feeAmount,
                taxAmount,
                totalEstimate
        );
    }

    @Transactional
    public CustomerBookingDetailResponse createBooking(Long customerId, CustomerBookingCreateRequest request) {
        return createBookingInternal(customerId, request, true, true);
    }

    /** Creates a direct scheduled booking without pooled capacity admission or premature automatic dispatch. */
    @Transactional
    public CustomerBookingDetailResponse createDirectScheduledBooking(Long customerId, CustomerBookingCreateRequest request) {
        return createBookingInternal(customerId, request, false, false);
    }

    private CustomerBookingDetailResponse createBookingInternal(Long customerId, CustomerBookingCreateRequest request,
            boolean admitScheduledCapacity, boolean enqueueAutomaticDispatch) {
        validateActiveCustomer(customerId);

        if (request.categoryId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Category ID is required");
        }

        CategoryFormConfigResponse config = catalogRepository.getCategoryFormConfig(request.categoryId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found or inactive"));

        catalogRepository.validateTasks(request.categoryId(),request.taskIds());

        if (request.latitude() == null || request.longitude() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDINATES", "Latitude and longitude are required");
        }

        String bookingType = "INSTANT";
        if (request.scheduledAt() != null) {
            if (scheduledTimePolicy.enabled()) {
                scheduledTimePolicy.validate(request.scheduledAt().toInstant(), clock.instant());
            } else if (request.scheduledAt().toInstant().isBefore(clock.instant())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SCHEDULE", "Scheduled time must be in the future");
            }
            bookingType = "SCHEDULED";
        }

        BigDecimal requestedHours = request.estimatedHours() != null ? request.estimatedHours() : config.minimumHours();
        BigDecimal effectiveHours = requestedHours.max(config.minimumHours());
        BigDecimal hourlyRate = config.hourlyRate();
        BigDecimal basePrice = hourlyRate.multiply(effectiveHours).setScale(2, RoundingMode.HALF_UP);

        BigDecimal feePercent = (paymentProperties != null && paymentProperties.getFee() != null && paymentProperties.getFee().getEstimatePercent() != null)
                ? paymentProperties.getFee().getEstimatePercent()
                : new BigDecimal("2.00");
        BigDecimal gstPercent = (paymentProperties != null && paymentProperties.getFee() != null && paymentProperties.getFee().getGstPercentOnFee() != null)
                ? paymentProperties.getFee().getGstPercentOnFee()
                : new BigDecimal("18.00");

        BigDecimal feeAmount = basePrice.multiply(feePercent).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        BigDecimal taxAmount = feeAmount.multiply(gstPercent).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        BigDecimal totalEstimate = basePrice.add(feeAmount).add(taxAmount).setScale(2, RoundingMode.HALF_UP);

        long bookingId = bookingRepository.insertBooking(
                customerId,
                request.categoryId(),
                bookingType,
                request.addressText().trim(),
                request.latitude(),
                request.longitude(),
                request.scheduledAt(),
                effectiveHours,
                hourlyRate,
                config.minimumHours(),
                config.commissionPercent(),
                totalEstimate,
                request.taskIds()
        );

        if (admitScheduledCapacity && "SCHEDULED".equals(bookingType) && scheduledCapacity != null) {
            scheduledCapacity.admit(bookingId, clock.instant());
        }

        // request() joins this transaction; the broker sees only committed durable intent.
        if (enqueueAutomaticDispatch && dispatch != null && (automaticDispatch || ("SCHEDULED".equals(bookingType) && scheduledCapacity != null))) {
            dispatch.request(bookingId);
        }
        return bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "BOOKING_FAILED", "Failed to retrieve created booking"));
    }

    /** Enqueues the approved direct-assignment path even when automatic dispatch is disabled. */
    @Transactional
    public void requestDirectDispatch(long bookingId) {
        if (dispatch == null) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "DIRECT_DISPATCH_UNAVAILABLE", "Approved instant dispatch is not active");
        dispatch.request(bookingId);
    }

    @Transactional(readOnly = true)
    public CustomerBookingDetailResponse getBookingDetails(Long customerId, long bookingId) {
        validateActiveCustomer(customerId);

        CustomerBookingDetailResponse booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));

        if (!booking.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        return booking;
    }

    @Transactional(readOnly = true)
    public ScheduledFulfilmentProjectionService.Progress getScheduledFulfilment(Long customerId,long bookingId) {
        validateActiveCustomer(customerId);
        CustomerBookingDetailResponse booking=bookingRepository.findById(bookingId)
                .orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking not found"));
        if(!booking.customerId().equals(customerId))
            throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","You do not have access to this booking");
        if(scheduledProjection==null)
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"SCHEDULED_FULFILMENT_NOT_ENABLED","Scheduled fulfilment is not active");
        var progress=scheduledProjection.get(bookingId);
        if(progress==null)
            throw new ApiException(HttpStatus.CONFLICT,"NOT_A_SCHEDULED_BOOKING","Fulfilment progress is available for scheduled bookings");
        return progress;
    }

    @Transactional(readOnly = true)
    public CustomerPageResponse<CustomerBookingDetailResponse> listBookings(
            Long customerId,
            String state,
            int page,
            int size
    ) {
        validateActiveCustomer(customerId);

        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "Page index must not be negative");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SIZE", "Page size must be between 1 and 100");
        }

        return bookingRepository.listCustomerBookings(customerId, state, page, size);
    }

    @Transactional
    public CustomerBookingDetailResponse cancelBooking(Long customerId, long bookingId, BookingCancellationRequest request) {
        validateActiveCustomer(customerId);

        CustomerBookingDetailResponse booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));

        if (!booking.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        if(request==null||request.reason()==null||request.reason().isBlank()||request.reason().length()>500)
            throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REASON","A cancellation reason of at most 500 characters is required");
        if("CANCELLED".equals(booking.status()))return booking;
        if (!Set.of("SEARCHING", "ASSIGNED").contains(booking.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_CANCEL", "Booking in status " + booking.status() + " cannot be cancelled");
        }

        bookingRepository.cancelBooking(bookingId, customerId, request != null ? request.reason() : null);

        return bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));
    }

    @Transactional(readOnly = true)
    public BookingTrackingResponse getTracking(Long customerId, long bookingId) {
        validateActiveCustomer(customerId);

        return bookingRepository.getTracking(bookingId, customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));
    }

    @Transactional(readOnly = true)
    public CustomerJobSessionResponse getSession(Long customerId, long bookingId) {
        validateActiveCustomer(customerId);

        return bookingRepository.getSession(bookingId, customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "Job session not found"));
    }

    @Transactional
    public CustomerJobStartOtpResponse getJobStartCode(Authentication authentication, Long customerId, long bookingId) {
        validateActiveCustomer(customerId);

        CustomerBookingDetailResponse booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));

        if (!booking.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        if (!Set.of("ASSIGNED", "EN_ROUTE").contains(booking.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "OTP_NOT_READY", "Job-start OTP is only available when a helper is assigned or en route");
        }

        HelperJobService jobService = helperJobService.getIfAvailable();
        if (jobService == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "JOB_OTP_SERVICE_UNAVAILABLE",
                    "Job-start OTP workflow is not enabled");
        }
        var issued = jobService.getOrIssueStartOtp(authentication, bookingId);
        return new CustomerJobStartOtpResponse(
                bookingId,
                issued.code(),
                issued.expiresAt().atOffset(java.time.ZoneOffset.UTC),
                "Share this code with your helper upon arrival"
        );
    }

    @Transactional
    public CustomerJobStartOtpResponse regenerateJobStartCode(Authentication authentication,Long customerId,long bookingId) {
        return regenerateJobStartCode(authentication,customerId,bookingId,null);
    }
    @Transactional
    public CustomerJobStartOtpResponse regenerateJobStartCode(Authentication authentication,Long customerId,long bookingId,Integer expectedGeneration) {
        getBookingDetails(customerId,bookingId);
        HelperJobService service=helperJobService.getIfAvailable();
        if(service==null)throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_SERVICE_UNAVAILABLE","Job-start OTP workflow is not enabled");
        var issued=service.regenerateStartOtp(authentication,bookingId,expectedGeneration);
        return new CustomerJobStartOtpResponse(bookingId,issued.code(),issued.expiresAt().atOffset(java.time.ZoneOffset.UTC),"Share this code with your helper upon arrival");
    }
    @Transactional
    public CustomerJobStartOtpResponse confirmReadiness(Authentication authentication,Long customerId,long bookingId,Integer expectedGeneration){
        getBookingDetails(customerId,bookingId);
        HelperJobService service=helperJobService.getIfAvailable();
        if(service==null)throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_SERVICE_UNAVAILABLE","Job-start OTP workflow is not enabled");
        var issued=service.confirmReadiness(authentication,bookingId,expectedGeneration);
        return new CustomerJobStartOtpResponse(bookingId,issued.code(),issued.expiresAt().atOffset(java.time.ZoneOffset.UTC),"Share this code with your helper upon arrival");
    }

    @Transactional(readOnly = true)
    public CustomerOvertimeResponse getPendingOvertime(Long customerId, long bookingId) {
        validateActiveCustomer(customerId);

        CustomerBookingDetailResponse booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));

        if (!booking.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        List<CustomerOvertimeResponse> requests = jdbcTemplate.query(
                """
                SELECT id, booking_id, additional_minutes,
                       CASE WHEN status = 'PENDING' AND expires_at <= now() THEN 'EXPIRED' ELSE status END AS status,
                       expires_at
                FROM helper_overtime_requests
                WHERE booking_id = ? AND status = 'PENDING'
                ORDER BY id DESC
                LIMIT 1
                """,
                (rs, rowNum) -> new CustomerOvertimeResponse(
                        rs.getLong("id"),
                        rs.getLong("booking_id"),
                        rs.getInt("additional_minutes"),
                        rs.getString("status"),
                        rs.getObject("expires_at", OffsetDateTime.class)
                ),
                bookingId
        );

        if (requests.isEmpty()) {
            return new CustomerOvertimeResponse(0L, bookingId, 0, "NO_PENDING_REQUEST", null);
        }
        return requests.getFirst();
    }

    @Transactional
    public void decideOvertime(Authentication authentication, Long customerId, long bookingId, boolean approve) {
        validateActiveCustomer(customerId);

        CustomerBookingDetailResponse booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));

        if (!booking.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        List<Long> pendingIds = jdbcTemplate.queryForList(
                """
                SELECT id
                FROM helper_overtime_requests
                WHERE booking_id = ? AND status = 'PENDING'
                ORDER BY id DESC
                LIMIT 1
                """,
                Long.class,
                bookingId
        );
        if (pendingIds.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "OVERTIME_REQUEST_NOT_FOUND", "No pending overtime request is available");
        }

        HelperOvertimeService overtimeService = helperOvertimeService.getIfAvailable();
        if (overtimeService == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OVERTIME_SERVICE_UNAVAILABLE",
                    "Overtime workflow is not enabled");
        }
        overtimeService.decide(authentication, bookingId, pendingIds.getFirst(), approve);
    }

    @Transactional
    public void createDispute(Long customerId, long bookingId, CustomerDisputeRequest request) {
        validateActiveCustomer(customerId);
        String category = DisputeRules.normalizeCreateCategory(request.category());
        String description = request.description() != null ? request.description().trim() : "";

        // Keep global lock order: identity row FIRST, then bookings FOR UPDATE.
        if (!bookingRepository.lockCustomerForShare(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Customer account is not active");
        }

        CustomerBookingDetailResponse booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));

        if (!booking.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        if (!DisputeRules.isBookingStatusEligible(booking.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "DISPUTE_NOT_ELIGIBLE", "Disputes can only be raised for started, completed, paid, disputed, or cancelled bookings");
        }

        if (bookingRepository.hasActiveDispute(bookingId, customerId)) {
            throw new ApiException(HttpStatus.CONFLICT, "DISPUTE_EXISTS", "A dispute has already been submitted for this booking");
        }

        bookingRepository.insertDispute(bookingId, customerId, category, booking.status(), description);
    }

    @Transactional
    public void createRating(Long customerId, long bookingId, CustomerRatingRequest request) {
        validateActiveCustomer(customerId);

        CustomerBookingDetailResponse booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found"));

        if (!booking.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        if (!Set.of("COMPLETED", "PAID").contains(booking.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "RATING_NOT_ELIGIBLE", "Ratings can only be submitted for completed or paid bookings");
        }

        if (booking.helperId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_HELPER", "No helper was assigned to this booking");
        }

        if (bookingRepository.hasRating(bookingId, customerId)) {
            throw new ApiException(HttpStatus.CONFLICT, "RATING_EXISTS", "A rating has already been submitted for this booking");
        }

        bookingRepository.insertRating(bookingId, customerId, booking.helperId(), request.score(), request.comment());
    }

    private void validateActiveCustomer(Long customerId) {
        if (customerId == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Customer authentication required");
        }

        User user = userRepository.findById(customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found"));

        if (user.getRole() != UserRole.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers may perform this operation");
        }

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "Customer account is not active");
        }
    }
}
