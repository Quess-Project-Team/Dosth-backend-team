package com.dosth.backend.promotions;
import com.dosth.backend.dynamic.DynamicJsonController;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.http.*;
import java.util.UUID;
@RestController @RequestMapping("/api/v1/admin/promotions/banners")
public class AdminBannerController extends DynamicJsonController {
 private final BannerService service;private final BannerMediaService media;
 public AdminBannerController(BannerService service,BannerMediaService media){this.service=service;this.media=media;}
 @GetMapping public Object list(@RequestParam(required=false) String placement,@RequestParam(required=false) Boolean active,@RequestParam(required=false) String search,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="displayOrder,asc") String sort){return service.list(placement,active,search,page,size,sort);}
 @GetMapping("/{id}") public Object read(@PathVariable UUID id){return service.read(id);}
 @PostMapping public ResponseEntity<?> create(@AuthenticationPrincipal Jwt admin,@RequestBody JsonNode body){return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.save(Long.parseLong(admin.getSubject()),null,body));}
 @PatchMapping("/{id}") public Object update(@AuthenticationPrincipal Jwt admin,@PathVariable UUID id,@RequestBody JsonNode body){return service.save(Long.parseLong(admin.getSubject()),id,body);}
 @PostMapping("/{id}/image") public ResponseEntity<?> upload(@AuthenticationPrincipal Jwt admin,@PathVariable UUID id,@RequestPart("file") org.springframework.web.multipart.MultipartFile file){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(media.replace(Long.parseLong(admin.getSubject()),id,file));}
 @DeleteMapping("/{id}/image") public ResponseEntity<Void> remove(@AuthenticationPrincipal Jwt admin,@PathVariable UUID id){media.remove(Long.parseLong(admin.getSubject()),id);return ResponseEntity.noContent().build();}
}
