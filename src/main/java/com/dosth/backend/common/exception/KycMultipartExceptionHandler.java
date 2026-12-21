package com.dosth.backend.common.exception;
import com.dosth.backend.dto.ApiError;
import com.dosth.backend.dto.ApiFieldError;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.*;
import org.springframework.web.HttpMediaTypeNotSupportedException;
/** Multipart parsing may fail before a controller is selected, so a scoped advice cannot handle it. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class KycMultipartExceptionHandler {
    private final GlobalExceptionHandler fallback;
    public KycMultipartExceptionHandler(GlobalExceptionHandler fallback){this.fallback=fallback;}
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<?> unsupported(HttpMediaTypeNotSupportedException exception,HttpServletRequest request){
        String uri=request.getRequestURI();
        if(uri!=null&&uri.endsWith("/profile-picture")){
            return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).cacheControl(CacheControl.noStore())
                .body(new ApiError(Instant.now(),415,"UNSUPPORTED_MEDIA_TYPE","A multipart upload is required",
                    uri,List.of(new ApiFieldError("file","Use multipart/form-data"))));
        }
        if(uri==null||!uri.startsWith("/api/v1/helpers/me/kyc/"))
            return fallback.handleGeneral(exception,request);
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).cacheControl(CacheControl.noStore())
            .body(new KycExceptionHandler.Error(Instant.now(),415,"UNSUPPORTED_MEDIA_TYPE","A multipart upload is required",
                uri,Map.of("file","Use multipart/form-data")));
    }
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<?> handle(MultipartException exception,HttpServletRequest request){
        boolean large=exception instanceof MaxUploadSizeExceededException;
        HttpStatus status=large?HttpStatus.PAYLOAD_TOO_LARGE:HttpStatus.BAD_REQUEST;
        String uri=request.getRequestURI();
        if(uri!=null&&uri.endsWith("/profile-picture")){
            String message=large?"Profile picture exceeds configured size limit":"Invalid multipart upload";
            return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new ApiError(
                Instant.now(),status.value(),large?"UPLOAD_TOO_LARGE":"VALIDATION_ERROR",message,
                uri,List.of(new ApiFieldError("file",message))));
        }
        String message=large?"Document exceeds configured size limit":"Invalid multipart upload";
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new KycExceptionHandler.Error(
            Instant.now(),status.value(),large?"UPLOAD_TOO_LARGE":"VALIDATION_ERROR",message,
            uri,Map.of("file",message)));
    }
}
