package com.dosth.backend.Controller;

import com.dosth.backend.dto.MapsDtos.*;
import com.dosth.backend.service.MapsService;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/maps")
public class MapsController {
    private final MapsService maps;
    public MapsController(MapsService maps){this.maps=maps;}
    @PostMapping("/places/autocomplete") public ResponseEntity<Predictions> autocomplete(Authentication a,@Valid @RequestBody AutocompleteRequest r){return ok(maps.autocomplete(a,r.input()));}
    @GetMapping("/places/{placeId}") public ResponseEntity<Place> place(Authentication a,@PathVariable String placeId){return ok(maps.place(a,placeId));}
    @PostMapping("/geocode") public ResponseEntity<Places> geocode(Authentication a,@Valid @RequestBody GeocodeRequest r){return ok(maps.geocode(a,r.address()));}
    @PostMapping("/reverse-geocode") public ResponseEntity<Places> reverse(Authentication a,@Valid @RequestBody Coordinates r){return ok(maps.reverse(a,r));}
    private static <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
