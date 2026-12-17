package com.dosth.backend.promotions;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
public class BannerDeliveryController {
 private final BannerService banners;private final BannerMediaService media;
 public BannerDeliveryController(BannerService banners,BannerMediaService media){this.banners=banners;this.media=media;}
 @GetMapping("/api/v1/promotions/banners") public ResponseEntity<?> list(@RequestParam String placement){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(banners.published(placement));}
 @GetMapping("/api/v1/promotions/banners/{id}/image") public ResponseEntity<byte[]> image(@PathVariable UUID id,@RequestParam(required=false) String v,@RequestHeader(value="If-None-Match",required=false) String condition,HttpServletRequest request){return response(media.image(id,v,false),condition,request.getMethod().equals("HEAD"),false);}
 @GetMapping("/api/v1/admin/promotions/banners/{id}/image") public ResponseEntity<byte[]> preview(@PathVariable UUID id,@RequestParam(required=false) String v,HttpServletRequest request){return response(media.image(id,v,true),null,request.getMethod().equals("HEAD"),true);}
 private ResponseEntity<byte[]> response(BannerMediaService.Delivery image,String condition,boolean head,boolean preview){
  String tag="\""+image.sha256()+"\"";boolean unchanged=condition!=null&&Arrays.stream(condition.split(",")).map(String::strip).anyMatch(t->t.equals("*")||t.equals(tag)||t.equals("W/"+tag));
  var response=ResponseEntity.status(unchanged?HttpStatus.NOT_MODIFIED:HttpStatus.OK).eTag(tag).header("X-Content-Type-Options","nosniff").header("Cache-Control",preview?"no-store":"public, max-age=0, must-revalidate");if(unchanged)return response.build();var body=response.contentType(MediaType.parseMediaType(image.mediaType())).contentLength(image.bytes().length);return head?body.build():body.body(image.bytes());
 }
}
