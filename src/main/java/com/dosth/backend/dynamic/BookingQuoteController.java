package com.dosth.backend.dynamic;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.http.*;
import com.dosth.backend.common.exception.ApiException;
@RestController
@RequestMapping("/api/v1/bookings")
public class BookingQuoteController extends DynamicJsonController {
 private final BookingQuoteService service;
 public BookingQuoteController(BookingQuoteService service){this.service=service;}
 @PostMapping("/quote") public ResponseEntity<BookingQuoteService.Quote> quote(@AuthenticationPrincipal Jwt customer,Authentication auth,@RequestBody BookingQuoteService.Request request){
  if(auth==null||auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("ROLE_CUSTOMER")))throw new ApiException(HttpStatus.FORBIDDEN,"CUSTOMER_REQUIRED","Customer role required");
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.create(Long.parseLong(customer.getSubject()),request));
 }
 @GetMapping("/quotes/{id}") public ResponseEntity<BookingQuoteService.Quote> read(@AuthenticationPrincipal Jwt customer,Authentication auth,@PathVariable java.util.UUID id){
  if(auth==null||auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("ROLE_CUSTOMER")))throw new ApiException(HttpStatus.FORBIDDEN,"CUSTOMER_REQUIRED","Customer role required");
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.read(Long.parseLong(customer.getSubject()),id));
 }
}
