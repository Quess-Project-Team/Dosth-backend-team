# Customer listing timestamp projection — separate compatibility fix

Observed 16 November 2026 against the existing Docker API:

`GET /api/v1/admin/customers?page=0&size=1` with a valid ACTIVE ADMIN access token returned HTTP 500.
The same token successfully accessed the existing Helper Directory and new KYC endpoints.
No customer data, credentials or token values are reproduced here.

Filtered server exception:

```text
java.lang.UnsupportedOperationException:
Cannot project java.time.Instant to java.time.OffsetDateTime;
Target type is not an interface and no matching Converter found
```

Affected path:

- `src/main/java/com/dosth/backend/repository/UserRepository.java`: native `searchCustomers` selects `u.created_at AS "registeredAt"`.
- `src/main/java/com/dosth/backend/dto/CustomerSummaryProjection.java`: `getRegisteredAt()` declares `OffsetDateTime`.
- `src/main/java/com/dosth/backend/service/AdminCustomerService.java`: `listCustomers` maps results through `toResponse(CustomerSummaryProjection)` and reads that getter.

The failing code path was unchanged relative to baseline `cf23bfe` when the issue was diagnosed.
The observed runtime failure is reported separately; no unverified claim is made about when it first occurred.
Existing Customer Management unit/security tests pass, but they did not exercise this native PostgreSQL projection conversion.

## Approved narrow compatibility fix

Implemented for review with Shiva Chowdary, preserving his module's existing API contract:

1. Declare the native projection timestamp as `java.time.Instant`.
2. Convert it explicitly in `AdminCustomerService.toResponse(CustomerSummaryProjection)` using
   `customer.getRegisteredAt().atOffset(ZoneOffset.UTC)`.
3. Keep `AdminCustomerResponse.registeredAt` and its JSON property/type unchanged.
4. Update the existing mocked projection fixture to return an Instant.
5. Added `src/test/java/com/dosth/backend/admin/AdminCustomerPostgresIntegrationTest.java`, which inserts a disposable customer with a known timestamptz,
   calls the real paginated repository/service/controller, verifies HTTP 200 and the same instant in UTC,
   and retains filters, ordering, pagination and authorization assertions. Include a non-UTC offset case.

Only the projection timestamp type, service UTC conversion, existing mocked timestamp fixture and
new PostgreSQL regression test change. Customer routes, response DTO, filters, mutations and
authorization are preserved. The fix has its own local commit, separate from KYC development.
The live verification runner includes Customer Management listing alongside Helper Management.
See HELPER_KYC_VERIFICATION.md for recorded test and API verification outcomes.
