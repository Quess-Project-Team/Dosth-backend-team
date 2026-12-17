package com.dosth.backend.promotions;
import com.dosth.backend.dynamic.DynamicJsonController;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.http.*;
import java.util.UUID;
@RestController @RequestMapping("/api/v1/admin/promotions/offers")
public class AdminOfferController extends DynamicJsonController {
 private final OfferManagement service;
 public AdminOfferController(OfferManagement service){this.service=service;}
 @GetMapping public Object list(@RequestParam(required=false) Boolean active,@RequestParam(required=false) String discountType,@RequestParam(required=false) String search,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return service.list(active,discountType,search,page,size);}
 @GetMapping("/{id}") public Object read(@PathVariable UUID id){return service.read(id);}
 @PostMapping public ResponseEntity<?> create(@AuthenticationPrincipal Jwt admin,@RequestBody JsonNode body){return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.save(Long.parseLong(admin.getSubject()),null,body));}
 @PatchMapping("/{id}") public Object update(@AuthenticationPrincipal Jwt admin,@PathVariable UUID id,@RequestBody JsonNode body){return service.save(Long.parseLong(admin.getSubject()),id,body);}
 @GetMapping("/{id}/redemptions") public Object history(@PathVariable UUID id,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return service.redemptions(id,page,size);}
}
