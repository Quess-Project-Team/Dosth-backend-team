package com.dosth.backend.catalog.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice(basePackages="com.dosth.backend.catalog.api") @Order(Ordered.HIGHEST_PRECEDENCE)
public class CatalogUploadErrors {
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<?> missingFile(MissingServletRequestPartException error,HttpServletRequest request){
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(Map.of(
                "timestamp",Instant.now(),"status",400,"code","VALIDATION_ERROR","message","Multipart field file is required",
                "path",request.getRequestURI(),"fieldErrors",List.of(Map.of("field","file","message","Attach an image file"))));
    }
}
