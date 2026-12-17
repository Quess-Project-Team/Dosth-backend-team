package com.dosth.backend.dynamic;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.http.*;
import com.dosth.backend.common.exception.ApiException;
@RestController
public class BookingConfirmationController extends DynamicJsonController {
 private final BookingConfirmationService service;
 public BookingConfirmationController(BookingConfirmationService service){this.service=service;}
 @PostMapping("/api/v1/bookings/confirm") public ResponseEntity<BookingConfirmationService.Result> confirm(@AuthenticationPrincipal Jwt customer,Authentication auth,@RequestBody BookingConfirmationService.Request request){
  if(auth==null||auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("ROLE_CUSTOMER")))throw new ApiException(HttpStatus.FORBIDDEN,"CUSTOMER_REQUIRED","Customer role required");
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.confirm(Long.parseLong(customer.getSubject()),request));
 }
}
