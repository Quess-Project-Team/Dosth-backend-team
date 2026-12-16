package com.dosth.backend.catalog.api;
import com.dosth.backend.catalog.media.CatalogMediaService;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
@RestController
@RequestMapping("/api/v1/admin/categories/{id}/image")
public class AdminCategoryMediaController {
 private final CatalogMediaService media;
 public AdminCategoryMediaController(CatalogMediaService media){this.media=media;}
 @PostMapping public ResponseEntity<CatalogMediaService.Image> upload(@AuthenticationPrincipal Jwt admin,@PathVariable long id,@RequestPart("file") MultipartFile file){
  var result=media.replaceCategory(Long.parseLong(admin.getSubject()),id,file);
  return ResponseEntity.status(result.created()?HttpStatus.CREATED:HttpStatus.OK).body(result.image());
 }
 @DeleteMapping public ResponseEntity<Void> remove(@AuthenticationPrincipal Jwt admin,@PathVariable long id){media.removeCategory(Long.parseLong(admin.getSubject()),id);return ResponseEntity.noContent().build();}
}
