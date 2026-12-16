package com.dosth.backend.catalog.api;

import com.dosth.backend.catalog.*;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/categories/{id}/tasks")
public class AdminTaskCommandController {
    private final AdminTaskCommandService tasks;
    public AdminTaskCommandController(AdminTaskCommandService tasks) { this.tasks=tasks; }
    @PostMapping public ResponseEntity<CatalogTaskResponse> create(@AuthenticationPrincipal Jwt admin,@PathVariable long id,@Valid @RequestBody AdminTaskRequests.Create request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(tasks.create(Long.parseLong(admin.getSubject()),id,request));
    }
    @PatchMapping("/{taskId}") public CatalogTaskResponse update(@AuthenticationPrincipal Jwt admin,@PathVariable long id,@PathVariable long taskId,@Valid @RequestBody AdminTaskRequests.Update request) {
        return tasks.update(Long.parseLong(admin.getSubject()),id,taskId,request);
    }
}
