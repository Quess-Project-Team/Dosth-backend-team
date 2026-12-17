package com.dosth.backend.dynamic;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.http.*;
import java.util.*;
@RestController
@RequestMapping("/api/v1/admin/service-configurations")
public class AdminServiceConfigurationController extends DynamicJsonController {
 private final ServiceConfigurationManagement service;
 public AdminServiceConfigurationController(ServiceConfigurationManagement service){this.service=service;}
 public record Version(long expectedVersion){}
 @GetMapping public Map<String,Object> list(@RequestParam(required=false) Long categoryId,@RequestParam(required=false) Long taskId,@RequestParam(required=false) Boolean active,@RequestParam(required=false) Boolean published,@RequestParam(required=false) String pricingModel,@RequestParam(required=false) String search,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="id,asc") String sort){return service.list(categoryId,taskId,active,published,pricingModel,search,page,size,sort);}
 @GetMapping("/{category}/{task}") public Map<String,Object> read(@PathVariable long category,@PathVariable long task){return service.read(category,task);}
 @PostMapping("/{category}/{task}/drafts") public ResponseEntity<?> create(@AuthenticationPrincipal Jwt admin,@PathVariable long category,@PathVariable long task,@RequestBody ServiceConfigurationManagement.Draft draft){return ResponseEntity.status(HttpStatus.CREATED).body(service.draft(Long.parseLong(admin.getSubject()),category,task,draft));}
 @PutMapping("/{category}/{task}/drafts/{revision}") public Map<String,Object> update(@AuthenticationPrincipal Jwt admin,@PathVariable long category,@PathVariable long task,@PathVariable long revision,@RequestBody ServiceConfigurationManagement.Draft draft){return service.update(Long.parseLong(admin.getSubject()),category,task,revision,draft);}
 @PostMapping("/{category}/{task}/revisions/{revision}/publish") public Map<String,Object> publish(@AuthenticationPrincipal Jwt admin,@PathVariable long category,@PathVariable long task,@PathVariable long revision,@RequestBody Version version){return service.publish(Long.parseLong(admin.getSubject()),category,task,revision,version.expectedVersion());}
 @PostMapping("/{category}/{task}/deactivate") public Map<String,Object> deactivate(@AuthenticationPrincipal Jwt admin,@PathVariable long category,@PathVariable long task,@RequestBody Version version){return service.deactivate(Long.parseLong(admin.getSubject()),category,task,version.expectedVersion());}
}
