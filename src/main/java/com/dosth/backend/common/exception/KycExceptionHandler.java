package com.dosth.backend.common.exception;
import com.dosth.backend.Controller.*;
import java.time.Instant;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.*;
/** Scoped to KYC so existing Admin authentication/helper/customer error contracts stay intact. */
@RestControllerAdvice(assignableTypes={HelperKycController.class,AdminKycController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class KycExceptionHandler {
    private static final Logger log=LoggerFactory.getLogger(KycExceptionHandler.class);
    public record Error(Instant timestamp,int status,String code,String message,String path,Map<String,String> errors){}
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Error> handle(Exception exception,HttpServletRequest request){
        Throwable cause=exception;
        while(cause!=null){
            if(cause instanceof KycException k)return error(k.status(),k.getMessage(),k.errors(),request);
            cause=cause.getCause();
        }
        if(exception instanceof MaxUploadSizeExceededException)return error(HttpStatus.PAYLOAD_TOO_LARGE,"Document exceeds configured size limit",Map.of("file","Image is too large"),request);
        if(exception instanceof HttpMediaTypeNotSupportedException)return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"Unsupported content type",Map.of(),request);
        if(exception instanceof HttpMessageNotReadableException||exception instanceof MethodArgumentTypeMismatchException
                ||exception instanceof MissingServletRequestParameterException||exception instanceof MultipartException
                ||exception instanceof org.springframework.web.multipart.support.MissingServletRequestPartException)
            return error(HttpStatus.BAD_REQUEST,"Invalid KYC request",Map.of("request","Check JSON, path values and required multipart fields"),request);
        if(exception instanceof HttpRequestMethodNotSupportedException)return error(HttpStatus.METHOD_NOT_ALLOWED,"Method not allowed",Map.of(),request);
        // Never log request DTOs, rejected values, filenames, SQL parameters or exception messages.
        log.error("KYC request failed ({})",exception.getClass().getSimpleName());
        return error(HttpStatus.INTERNAL_SERVER_ERROR,"KYC request could not be completed",Map.of(),request);
    }
    private ResponseEntity<Error> error(HttpStatus status,String message,Map<String,String> fields,HttpServletRequest request){
        String code=switch(status){
            case BAD_REQUEST->"VALIDATION_ERROR";case CONFLICT->"KYC_CONFLICT";case FORBIDDEN->"FORBIDDEN";
            case NOT_FOUND->"NOT_FOUND";case UNAUTHORIZED->"AUTHENTICATION_FAILED";case PAYLOAD_TOO_LARGE->"UPLOAD_TOO_LARGE";
            case UNSUPPORTED_MEDIA_TYPE->"UNSUPPORTED_MEDIA_TYPE";case SERVICE_UNAVAILABLE->"STORAGE_UNAVAILABLE";default->"REQUEST_FAILED";
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
            .body(new Error(Instant.now(),status.value(),code,message,request.getRequestURI(),fields));
    }
}
