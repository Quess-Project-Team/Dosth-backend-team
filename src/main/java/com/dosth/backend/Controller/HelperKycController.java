package com.dosth.backend.Controller;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.*;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
/** PROVISIONAL contract: lead approval is required before frontend handoff. */
@RestController
@RequestMapping("/api/v1/helpers/me/kyc")
public class HelperKycController {
    private final KycApplicationService applications;private final KycDocumentService documents;
    private final KycSubmissionService submissions;
    public HelperKycController(KycApplicationService applications,KycDocumentService documents,KycSubmissionService submissions){
        this.applications=applications;this.documents=documents;this.submissions=submissions;
    }
    @GetMapping public ResponseEntity<KycApplicationResponse> get(Authentication auth){return ok(applications.own(auth));}
    @PatchMapping public ResponseEntity<KycApplicationResponse> save(Authentication auth,@RequestBody KycDraftPatchRequest request){
        return ok(applications.save(auth,request));
    }
    @GetMapping("/categories") public ResponseEntity<KycCategoriesResponse> categories(Authentication auth){return ok(applications.categories(auth));}
    @PutMapping("/categories") public ResponseEntity<KycCategoriesResponse> categories(Authentication auth,@RequestBody KycCategorySelectionRequest request){
        return ok(applications.saveCategories(auth,request));
    }
    @PutMapping(value="/documents/{documentType}",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<KycDocumentResponse> upload(Authentication auth,@PathVariable KycDocumentType documentType,
            @RequestParam("expected_version") long version,@RequestPart("file") MultipartFile file){
        var result=documents.upload(auth,documentType,version,file);
        return ResponseEntity.status(result.revision()==1?HttpStatus.CREATED:HttpStatus.OK).cacheControl(CacheControl.noStore()).body(result);
    }
    @GetMapping("/documents/{documentId}") public ResponseEntity<KycDocumentResponse> metadata(Authentication auth,@PathVariable long documentId){
        return ok(documents.metadata(auth,documentId));
    }
    @GetMapping("/documents/{documentId}/content") public ResponseEntity<InputStreamResource> content(Authentication auth,@PathVariable long documentId){
        return binary(documents.ownContent(auth,documentId));
    }
    @DeleteMapping("/documents/{documentId}") public ResponseEntity<Void> delete(Authentication auth,@PathVariable long documentId,@RequestParam("expected_version") long version){
        documents.delete(auth,documentId,version);return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    @PostMapping("/submissions") public ResponseEntity<KycApplicationResponse> submit(Authentication auth,@RequestBody KycVersionRequest request){
        return ok(submissions.submit(auth,request.expectedVersion()));
    }
    static <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
    static ResponseEntity<InputStreamResource> binary(KycDocumentService.Content content){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(content.downloadName()).build().toString())
            .contentType(MediaType.parseMediaType(content.mediaType())).contentLength(content.sizeBytes()).body(new InputStreamResource(content.input()));
    }
}
