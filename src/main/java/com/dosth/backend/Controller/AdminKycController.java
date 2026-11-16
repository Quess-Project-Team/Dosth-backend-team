package com.dosth.backend.Controller;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.KycApplicationStatus;
import com.dosth.backend.service.*;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
/** PROVISIONAL contract: lead approval is required before frontend handoff. */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminKycController {
    private final KycReviewService reviews;private final KycDocumentService documents;
    public AdminKycController(KycReviewService reviews,KycDocumentService documents){this.reviews=reviews;this.documents=documents;}
    @GetMapping("/kyc/applications") public ResponseEntity<KycQueueResponse> queue(Authentication auth,
            @RequestParam(required=false) KycApplicationStatus status,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size){return HelperKycController.ok(reviews.queue(auth,status,page,size));}
    @GetMapping("/helpers/{helperId}/kyc") public ResponseEntity<KycApplicationResponse> detail(Authentication auth,@PathVariable long helperId){
        return HelperKycController.ok(reviews.detail(auth,helperId));
    }
    @GetMapping("/helpers/{helperId}/kyc/documents/{documentId}/content") public ResponseEntity<InputStreamResource> content(
            Authentication auth,@PathVariable long helperId,@PathVariable long documentId){
        return HelperKycController.binary(documents.adminContent(auth,helperId,documentId));
    }
    @PostMapping("/helpers/{helperId}/kyc/review") public ResponseEntity<KycApplicationResponse> start(
            Authentication auth,@PathVariable long helperId,@RequestBody KycReviewRequest request){
        return HelperKycController.ok(reviews.start(auth,helperId,request));
    }
    @PostMapping("/helpers/{helperId}/kyc/decision") public ResponseEntity<KycApplicationResponse> decide(
            Authentication auth,@PathVariable long helperId,@RequestBody KycDecisionRequest request){
        return HelperKycController.ok(reviews.decide(auth,helperId,request));
    }
    @GetMapping("/helpers/{helperId}/kyc/history") public ResponseEntity<KycHistoryResponse> history(Authentication auth,@PathVariable long helperId){
        return HelperKycController.ok(reviews.history(auth,helperId));
    }
}
