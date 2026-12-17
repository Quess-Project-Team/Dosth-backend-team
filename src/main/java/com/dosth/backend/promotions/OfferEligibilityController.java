package com.dosth.backend.promotions;
import com.dosth.backend.dynamic.DynamicJsonController;
import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
@RestController
public class OfferEligibilityController extends DynamicJsonController {
 private final OfferEligibility service;
 public OfferEligibilityController(OfferEligibility service){this.service=service;}
 @PostMapping("/api/v1/promotions/offers/eligibility") public ResponseEntity<?> evaluate(@AuthenticationPrincipal Jwt customer,Authentication auth,@RequestBody OfferEligibility.Context body){
  if(auth==null||auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("ROLE_CUSTOMER")))throw new ApiException(HttpStatus.FORBIDDEN,"CUSTOMER_REQUIRED","Customer role required");return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.evaluate(Long.parseLong(customer.getSubject()),body));
 }
}
