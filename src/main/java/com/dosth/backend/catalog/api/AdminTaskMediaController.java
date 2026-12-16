package com.dosth.backend.catalog.api;
import com.dosth.backend.catalog.media.CatalogMediaService;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
@RestController
@RequestMapping("/api/v1/admin/categories/{categoryId}/tasks/{taskId}/image")
public class AdminTaskMediaController {
 private final CatalogMediaService media;
 public AdminTaskMediaController(CatalogMediaService media){this.media=media;}
 @PostMapping public ResponseEntity<CatalogMediaService.Image> upload(@AuthenticationPrincipal Jwt admin,@PathVariable long categoryId,@PathVariable long taskId,@RequestPart("file") MultipartFile file){
  var result=media.replaceTask(Long.parseLong(admin.getSubject()),categoryId,taskId,file);
  return ResponseEntity.status(result.created()?HttpStatus.CREATED:HttpStatus.OK).body(result.image());
 }
 @DeleteMapping public ResponseEntity<Void> remove(@AuthenticationPrincipal Jwt admin,@PathVariable long categoryId,@PathVariable long taskId){media.removeTask(Long.parseLong(admin.getSubject()),categoryId,taskId);return ResponseEntity.noContent().build();}
}
