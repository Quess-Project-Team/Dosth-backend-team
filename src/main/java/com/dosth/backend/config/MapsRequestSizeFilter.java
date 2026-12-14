package com.dosth.backend.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import com.dosth.backend.dto.ApiError;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bounds chunked bodies too; never logs request content. */
@Component
public class MapsRequestSizeFilter extends OncePerRequestFilter {
    private final ObjectMapper json;
    public MapsRequestSizeFilter(ObjectMapper json){this.json=json;}
    @Override protected boolean shouldNotFilter(HttpServletRequest r){return !r.getRequestURI().startsWith(r.getContextPath()+"/api/v1/maps/");}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws IOException,ServletException {
        byte[] bytes=request.getInputStream().readNBytes(2049);
        if(bytes.length>2048){response.setStatus(413);response.setContentType("application/json");response.setHeader("Cache-Control","no-store");json.writeValue(response.getOutputStream(),new ApiError(java.time.Instant.now(),413,"MAPS_PAYLOAD_TOO_LARGE","Maps payload exceeds 2048 bytes",request.getRequestURI()));return;}
        chain.doFilter(new HttpServletRequestWrapper(request){
            @Override public ServletInputStream getInputStream(){
                var input=new ByteArrayInputStream(bytes);
                return new ServletInputStream(){public int read(){return input.read();} public boolean isFinished(){return input.available()==0;} public boolean isReady(){return true;} public void setReadListener(ReadListener listener){throw new UnsupportedOperationException();}};
            }
            @Override public BufferedReader getReader(){return new BufferedReader(new InputStreamReader(getInputStream(),java.nio.charset.StandardCharsets.UTF_8));}
        },response);
    }
}
