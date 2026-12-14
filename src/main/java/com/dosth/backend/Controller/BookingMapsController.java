package com.dosth.backend.Controller;

import com.dosth.backend.dto.MapsDtos.BookingRoute;
import com.dosth.backend.service.BookingRouteService;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/maps/bookings")
public class BookingMapsController {
    private final BookingRouteService routes;
    public BookingMapsController(BookingRouteService routes){this.routes=routes;}
    @GetMapping("/{id}/route") public ResponseEntity<BookingRoute> route(Authentication auth,@PathVariable long id){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(routes.route(auth,id));
    }
}
