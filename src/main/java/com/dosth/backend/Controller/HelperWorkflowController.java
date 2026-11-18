package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.service.*;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Deliberately inactive until the coordinated schema and shared contracts are approved. */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperWorkflowController {
    private final HelperDispatchService dispatch;private final HelperSchedulingService schedules;private final HelperJobService jobs;
    private final HelperOvertimeService overtime;private final HelperFeedbackService feedback;private final HelperDeviceService devices;
    public HelperWorkflowController(HelperDispatchService dispatch,HelperSchedulingService schedules,HelperJobService jobs,
            HelperOvertimeService overtime,HelperFeedbackService feedback,HelperDeviceService devices){this.dispatch=dispatch;this.schedules=schedules;this.jobs=jobs;this.overtime=overtime;this.feedback=feedback;this.devices=devices;}
    @GetMapping("/helpers/me/job-requests") public ResponseEntity<Page<Offer>> offers(Authentication a,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="20")int size){return ok(dispatch.offers(a,page,size));}
    @PostMapping("/bookings/{id}/accept") public ResponseEntity<Booking> accept(Authentication a,@PathVariable long id){return ok(dispatch.accept(a,id));}
    @PostMapping("/bookings/{id}/reject") public ResponseEntity<OfferDecision> reject(Authentication a,@PathVariable long id){return ok(dispatch.reject(a,id));}
    @GetMapping("/bookings/{id}") public ResponseEntity<Booking> details(Authentication a,@PathVariable long id){return ok(jobs.details(a,id));}
    @GetMapping("/bookings") public ResponseEntity<Page<Booking>> list(Authentication a,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="20")int size,@RequestParam(required=false)String state){return ok(jobs.list(a,page,size,state));}
    @PostMapping("/bookings/{id}/en-route") public ResponseEntity<Booking> enRoute(Authentication a,@PathVariable long id){return ok(jobs.enRoute(a,id));}
    @PostMapping("/bookings/{id}/arrived") public ResponseEntity<Booking> arrived(Authentication a,@PathVariable long id){return ok(jobs.arrived(a,id));}
    @PostMapping("/bookings/{id}/cancel") public ResponseEntity<Booking> cancel(Authentication a,@PathVariable long id,@Valid @RequestBody Cancel r){return ok(jobs.cancel(a,id,r.reason()));}
    @PostMapping("/bookings/{id}/start") public ResponseEntity<Booking> start(Authentication a,@PathVariable long id,@Valid @RequestBody Start r){return ok(jobs.start(a,id,r.code()));}
    @PostMapping("/bookings/{id}/complete") public ResponseEntity<Booking> complete(Authentication a,@PathVariable long id){return ok(jobs.complete(a,id));}
    @PostMapping("/bookings/{id}/overtime-requests") public ResponseEntity<OvertimeResult> overtime(Authentication a,@PathVariable long id,@Valid @RequestBody Overtime r){return ok(overtime.request(a,id,r.minutes()));}
    @PostMapping("/bookings/{id}/rating") public ResponseEntity<Created> rate(Authentication a,@PathVariable long id,@Valid @RequestBody Rating r){return ok(feedback.rate(a,id,r));}
    @PostMapping("/bookings/{id}/disputes") public ResponseEntity<Created> dispute(Authentication a,@PathVariable long id,@Valid @RequestBody Dispute r){return ok(feedback.dispute(a,id,r.description()));}
    @PutMapping("/me/devices/{installationId}") public ResponseEntity<DeviceResult> device(Authentication a,@PathVariable String installationId,@Valid @RequestBody Device r){return ok(devices.save(a,installationId,r));}
    @GetMapping("/helpers/me/availability-windows") public ResponseEntity<Windows> windows(Authentication a){return ok(new Windows(schedules.read(a)));}
    @PutMapping("/helpers/me/availability-windows") public ResponseEntity<Windows> windows(Authentication a,@Valid @RequestBody Windows r){return ok(new Windows(schedules.save(a,r.windows())));}
    private static<T>ResponseEntity<T> ok(T result){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);}
}
