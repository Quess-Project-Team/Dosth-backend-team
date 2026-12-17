package com.dosth.backend.dynamic;
import com.dosth.backend.dto.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.springframework.http.*;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
/** Keep new JSON APIs independent of the legacy multipart-only error handler. */
public abstract class DynamicJsonController {
 @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
 public ResponseEntity<ApiError> unsupported(HttpMediaTypeNotSupportedException error,HttpServletRequest request){
  return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).cacheControl(CacheControl.noStore()).body(new ApiError(Instant.now(),415,"UNSUPPORTED_MEDIA_TYPE","Use application/json",request.getRequestURI()));
 }
}
