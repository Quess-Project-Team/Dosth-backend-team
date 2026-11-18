package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperWorkflowDtos.Page;
import com.dosth.backend.service.HelperReviewReadService;
import com.dosth.backend.service.HelperReviewReadService.Review;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/helpers/me/reviews")
public class HelperReviewsController {
    private final HelperReviewReadService reviews;
    public HelperReviewsController(HelperReviewReadService reviews){this.reviews=reviews;}
    @GetMapping public ResponseEntity<Page<Review>> read(Authentication auth,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="20")int size){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reviews.read(auth,page,size));
    }
}
