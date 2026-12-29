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
    private final HelperBookingViewService views;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReconfirmationService scheduledReconfirmation;
    public HelperWorkflowController(HelperDispatchService dispatch,HelperSchedulingService schedules,HelperJobService jobs,
            HelperOvertimeService overtime,HelperFeedbackService feedback,HelperDeviceService devices,HelperBookingViewService views){this.dispatch=dispatch;this.schedules=schedules;this.jobs=jobs;this.overtime=overtime;this.feedback=feedback;this.devices=devices;this.views=views;}
    @GetMapping("/helpers/me/job-requests") public ResponseEntity<Page<Offer>> offers(Authentication a,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="20")int size,@RequestParam(defaultValue="false")boolean actionableOnly){return ok(dispatch.offers(a,page,size,actionableOnly));}
    @PostMapping("/bookings/{id}/accept") public ResponseEntity<HelperBookingViewService.View> accept(Authentication a,@PathVariable long id){return ok(views.render(a,dispatch.accept(a,id)));}
    @PostMapping("/bookings/{id}/reconfirmation") public ResponseEntity<ReconfirmationResult> reconfirm(Authentication a,@PathVariable long id,@Valid @RequestBody Reconfirmation r){
        if(scheduledReconfirmation==null)throw new com.dosth.backend.common.exception.ApiException(HttpStatus.SERVICE_UNAVAILABLE,"SCHEDULED_FULFILMENT_NOT_ENABLED","Scheduled fulfilment is not active");
        return ok(scheduledReconfirmation.respond(a,id,r.expectedGeneration(),r.available()));
    }
    @PostMapping("/bookings/{id}/reject") public ResponseEntity<OfferDecision> reject(Authentication a,@PathVariable long id){return ok(dispatch.reject(a,id));}
    @GetMapping("/bookings/{id}") public ResponseEntity<HelperBookingViewService.View> details(Authentication a,@PathVariable long id){return ok(views.render(a,jobs.details(a,id)));}
    @GetMapping("/helpers/me/upcoming-scheduled-bookings") public ResponseEntity<Page<HelperBookingViewService.View>> upcomingScheduled(Authentication a,
            @RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="20")int size){return ok(views.upcomingScheduled(a,page,size));}
    @GetMapping("/bookings") public ResponseEntity<Page<HelperBookingViewService.View>> list(Authentication a,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="20")int size,@RequestParam(required=false)String state,
            @RequestParam(required=false)String status,@RequestParam(required=false)@org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE)java.time.LocalDate from,
            @RequestParam(required=false)@org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE)java.time.LocalDate to,@RequestParam(defaultValue="UTC")String zone){return ok(views.render(a,jobs.list(a,page,size,state,status,from,to,zone)));}
    @PostMapping("/bookings/{id}/en-route") public ResponseEntity<HelperBookingViewService.View> enRoute(Authentication a,@PathVariable long id){return ok(views.render(a,jobs.enRoute(a,id)));}
    @PostMapping("/bookings/{id}/arrived") public ResponseEntity<HelperBookingViewService.View> arrived(Authentication a,@PathVariable long id){return ok(views.render(a,jobs.arrived(a,id)));}
    @PostMapping("/bookings/{id}/cancel") public ResponseEntity<?> cancel(Authentication a,@PathVariable long id,@Valid @RequestBody Cancel r){
        if(lifecycle!=null&&lifecycle.enabled()){
            var result=lifecycle.cancel(a,id,r.reason(),null,"NORMAL");
            if(a.getAuthorities().stream().anyMatch(x->x.getAuthority().equals("ROLE_HELPER")))return ok(result);
            return ok(views.render(a,jobs.details(a,id)));
        }
        return ok(views.render(a,jobs.cancel(a,id,r.reason())));
    }
    @PostMapping("/bookings/{id}/assignment-cancellations") public ResponseEntity<?> cancelAssignment(Authentication a,@PathVariable long id,@Valid @RequestBody AssignmentCancellation r){
        if(lifecycle==null)throw new com.dosth.backend.common.exception.ApiException(HttpStatus.SERVICE_UNAVAILABLE,"LIFECYCLE_NOT_ENABLED","The approved lifecycle is not activated");
        return ok(lifecycle.cancel(a,id,r.reason(),r.expectedGeneration(),r.kind()));
    }
    @PostMapping("/bookings/{id}/support-termination-requests") public ResponseEntity<?> requestTermination(Authentication a,@PathVariable long id,@Valid @RequestBody AssignmentCancellation r){
        if(lifecycle==null)throw new com.dosth.backend.common.exception.ApiException(HttpStatus.SERVICE_UNAVAILABLE,"LIFECYCLE_NOT_ENABLED","The approved lifecycle is not activated");
        return ok(java.util.Map.of("booking_id",id,"status",lifecycle.requestSupportTermination(a,id,r.expectedGeneration(),r.reason())));
    }
    @PostMapping("/bookings/{id}/start") public ResponseEntity<HelperBookingViewService.View> start(Authentication a,@PathVariable long id,@Valid @RequestBody Start r){return ok(views.render(a,jobs.start(a,id,r.code())));}
    @PostMapping("/bookings/{id}/complete") public ResponseEntity<HelperBookingViewService.View> complete(Authentication a,@PathVariable long id){return ok(views.render(a,jobs.complete(a,id)));}
    @PostMapping("/bookings/{id}/overtime-requests") public ResponseEntity<OvertimeResult> overtime(Authentication a,@PathVariable long id,@Valid @RequestBody Overtime r){return ok(overtime.request(a,id,r.minutes()));}
    @PostMapping("/bookings/{id}/rating") public ResponseEntity<Created> rate(Authentication a,@PathVariable long id,@Valid @RequestBody Rating r){return ok(feedback.rate(a,id,r));}
    @PostMapping("/bookings/{id}/disputes") public ResponseEntity<Created> dispute(Authentication a,@PathVariable long id,@Valid @RequestBody Dispute r){return ok(feedback.dispute(a,id,r.description(),r.category()));}
    @PutMapping("/me/devices/{installationId}") public ResponseEntity<DeviceResult> device(Authentication a,@PathVariable String installationId,@Valid @RequestBody Device r){return ok(devices.save(a,installationId,r));}
    @GetMapping("/helpers/me/availability-windows") public ResponseEntity<WindowPreferences> windows(Authentication a){return ok(new WindowPreferences(schedules.read(a),schedules.availabilityConfigured(a)));}
    @PutMapping("/helpers/me/availability-windows") public ResponseEntity<WindowPreferences> windows(Authentication a,@Valid @RequestBody Windows r){return ok(new WindowPreferences(schedules.save(a,r.windows()),true));}
    private static<T>ResponseEntity<T> ok(T result){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);}
}
