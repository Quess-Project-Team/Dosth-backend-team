package com.dosth.backend.catalog.api;

import com.dosth.backend.catalog.*;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/categories/{id}/tasks")
public class AdminTaskQueryController {
    private final AdminTaskReadService tasks;
    public AdminTaskQueryController(AdminTaskReadService tasks) { this.tasks=tasks; }
    @GetMapping public List<CatalogTaskResponse> list(@PathVariable long id) { return tasks.list(id); }
}
