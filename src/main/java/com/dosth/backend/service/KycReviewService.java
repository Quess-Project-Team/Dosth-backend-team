package com.dosth.backend.service;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import java.io.IOException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class KycReviewService {
    private final KycActorService actors;private final KycApplicationRepository applications;
    private final KycDocumentRepository documents;private final KycReviewRepository reviews;
    private final KycApplicationService responses;private final LocalKycDocumentStorage storage;private final JdbcTemplate jdbc;
    private final ProfilePictureService profilePictures;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReplacementService scheduledReplacement;
    public KycReviewService(KycActorService actors,KycApplicationRepository applications,KycDocumentRepository documents,
            KycReviewRepository reviews,KycApplicationService responses,LocalKycDocumentStorage storage,JdbcTemplate jdbc,
            ProfilePictureService profilePictures){
        this.actors=actors;this.applications=applications;this.documents=documents;this.reviews=reviews;
        this.responses=responses;this.storage=storage;this.jdbc=jdbc;this.profilePictures=profilePictures;
    }
    @Transactional public KycQueueResponse queue(Authentication auth,KycApplicationStatus status,int page,int size){
        actors.admin(auth);
        if(page<0||size<1||size>100||status==KycApplicationStatus.DRAFT)throw KycException.invalid(Map.of("page","Use page >= 0, size 1-100 and a review status"));
        String filter=status==null?null:status.name();
        return new KycQueueResponse(applications.queue(filter,page,size).stream()
            .map(app->new KycQueueItemResponse(app.helperId(),app.fullLegalName(),app.status(),app.version(),
                app.submissionNumber(),app.submittedAt(),app.reviewerUserId())).toList(),page,size,applications.queueCount(filter));
    }
    @Transactional public KycApplicationResponse detail(Authentication auth,long helperId){
        actors.admin(auth);var h=actors.target(helperId,false);return responses.response(h,submitted(helperId));
    }
    @Transactional public KycHistoryResponse history(Authentication auth,long helperId){
        actors.admin(auth);actors.target(helperId,false);submitted(helperId);
        return new KycHistoryResponse(reviews.history(helperId),reviews.snapshots(helperId));
    }
    @Transactional public KycApplicationResponse start(Authentication auth,long helperId,KycReviewRequest request){
        long admin=actors.admin(auth);var helper=actors.target(helperId,true);var app=applications.lockOrCreate(helperId);
        if(app.version()!=request.expectedVersion()||app.submissionNumber()!=request.submissionNumber()||app.status()!=KycApplicationStatus.SUBMITTED)throw KycException.conflict();
        applications.startReview(helperId,admin);applications.touch(helperId);
        reviews.event(helperId,app.submissionNumber(),admin,"REVIEW_STARTED","SUBMITTED","IN_REVIEW",null,List.of(),List.of());
        return responses.response(helper,applications.find(helperId).orElseThrow());
    }
    @Transactional public KycApplicationResponse decide(Authentication auth,long helperId,KycDecisionRequest request){
        long admin=actors.admin(auth);var helper=actors.target(helperId,true);var app=applications.lockOrCreate(helperId);
        if(app.status()!=KycApplicationStatus.IN_REVIEW||app.version()!=request.expectedVersion()
                ||app.submissionNumber()!=request.submissionNumber()||!Objects.equals(app.reviewerUserId(),admin))throw KycException.conflict();
        var current=documents.current(helperId);
        Set<Long> ids=new HashSet<>(current.stream().map(KycDocument::id).toList());
        Set<Long> decided=new HashSet<>(request.documentDecisions().stream().map(KycDecisionRequest.DocumentDecision::documentId).toList());
        List<Long> submittedIds=reviews.submissionDocumentIds(helperId,app.submissionNumber());
        Set<Long> submission=new HashSet<>(submittedIds);
        if((ids.size()!=4&&ids.size()!=5)||request.documentDecisions().size()!=ids.size()
                ||decided.size()!=ids.size()||submission.size()!=submittedIds.size()
                ||!ids.equals(decided)||!ids.equals(submission))
            throw KycException.invalid(Map.of("document_decisions","Decisions must match every document in the current submitted application"));
        boolean hasProfilePhoto=current.stream().anyMatch(d->d.documentType()==KycDocumentType.PROFILE_PHOTO);
        if(app.profilePhotoRequired()&&!hasProfilePhoto)
            throw KycException.invalid(Map.of("documents.PROFILE_PHOTO","The required profile photograph is unavailable"));
        boolean rejected=request.documentDecisions().stream().anyMatch(d->d.status()==KycDocumentStatus.REJECTED);
        if("APPROVED".equals(request.decision())&&(rejected||!request.correctionFields().isEmpty()))
            throw KycException.invalid(Map.of("decision","Approval requires all documents approved and no corrections"));
        if("REJECTED".equals(request.decision())&&!rejected&&request.correctionFields().isEmpty())
            throw KycException.invalid(Map.of("correction_fields","Identify rejected documents or personal fields"));
        for(var d:current)if(!storage.usable(d.objectKey(),d.sizeBytes(),d.sha256()))throw new KycException(HttpStatus.CONFLICT,"A submitted document is unavailable");
        if("APPROVED".equals(request.decision())){
            var portrait=current.stream().filter(d->d.documentType()==KycDocumentType.PROFILE_PHOTO).findFirst().orElse(null);
            if(portrait!=null){
                try(var input=storage.open(portrait.objectKey(),portrait.sizeBytes(),portrait.sha256())){
                    profilePictures.promoteApprovedKycPortrait(helperId,input.readAllBytes(),portrait.mediaType());
                }catch(IOException e){throw KycException.unavailable();}
            }
        }
        for(var d:request.documentDecisions())documents.review(d.documentId(),d.status(),admin,d.reason());
        applications.decide(helperId,request.decision(),admin,request.remarks());applications.touch(helperId);
        jdbc.update("""
            UPDATE helper_profiles SET approval_status=CASE WHEN approval_status='SUSPENDED'
                THEN approval_status ELSE CAST(? AS helper_approval_status) END,
                approved_at=CASE WHEN ?='APPROVED' THEN now() ELSE NULL END,updated_at=now() WHERE user_id=?
            """,request.decision(),request.decision(),helperId);
        if(!"APPROVED".equals(request.decision())&&scheduledReplacement!=null)
            scheduledReplacement.helperBecameIneligible(helperId,"KYC_OR_PROFILE_NOT_APPROVED");
        reviews.event(helperId,app.submissionNumber(),admin,request.decision(),"IN_REVIEW",request.decision(),
            request.remarks(),request.documentDecisions(),request.correctionFields());
        return responses.response(helper,applications.find(helperId).orElseThrow());
    }
    private KycApplication submitted(long helperId){
        return applications.find(helperId).filter(a->a.status()!=KycApplicationStatus.DRAFT)
            .orElseThrow(()->new KycException(HttpStatus.NOT_FOUND,"Submitted application is unavailable"));
    }
}
