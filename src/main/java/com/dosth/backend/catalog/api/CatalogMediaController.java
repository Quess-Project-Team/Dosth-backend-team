package com.dosth.backend.catalog.api;
import com.dosth.backend.catalog.media.CatalogMediaService;
import java.util.Arrays;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/catalog-media")
public class CatalogMediaController {
 private final CatalogMediaService media;
 public CatalogMediaController(CatalogMediaService media){this.media=media;}
 @GetMapping("/categories/{id}/image") public ResponseEntity<byte[]> category(@PathVariable long id,@RequestParam(required=false) String v,@RequestHeader(value="If-None-Match",required=false) String condition,HttpServletRequest request){return response(media.publishedCategory(id,v),condition,request.getMethod().equals("HEAD"));}
 @GetMapping("/tasks/{id}/image") public ResponseEntity<byte[]> task(@PathVariable long id,@RequestParam(required=false) String v,@RequestHeader(value="If-None-Match",required=false) String condition,HttpServletRequest request){return response(media.publishedTask(id,v),condition,request.getMethod().equals("HEAD"));}
 private ResponseEntity<byte[]> response(CatalogMediaService.Delivery image,String condition,boolean head){
  String tag="\""+image.sha256()+"\"";
  boolean unchanged=condition!=null&&Arrays.stream(condition.split(",")).map(String::strip).anyMatch(t->t.equals("*")||t.equals(tag)||t.equals("W/"+tag));
  var response=ResponseEntity.status(unchanged?HttpStatus.NOT_MODIFIED:HttpStatus.OK).eTag(tag).header("X-Content-Type-Options","nosniff").header("Cache-Control","public, max-age=0, must-revalidate");
  if(unchanged)return response.build();
  var body=response.contentType(MediaType.parseMediaType(image.mediaType())).contentLength(image.bytes().length);
  return head?body.build():body.body(image.bytes());
 }
}
