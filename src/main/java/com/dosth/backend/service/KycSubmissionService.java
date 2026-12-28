package com.dosth.backend.service;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.config.KycProfilePhotoProperties;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycPersonalValidator;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class KycSubmissionService {
    private final KycActorService actors;private final KycApplicationRepository applications;
    private final KycDocumentRepository documents;private final HelperCategoryRepository categories;
    private final KycReviewRepository reviews;private final LocalKycDocumentStorage storage;
    private final KycPersonalValidator personal;private final KycApplicationService responses;private final JdbcTemplate jdbc;
    private final KycProfilePhotoProperties profilePhotoProperties;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReplacementService scheduledReplacement;
    public KycSubmissionService(KycActorService actors,KycApplicationRepository applications,KycDocumentRepository documents,
            HelperCategoryRepository categories,KycReviewRepository reviews,LocalKycDocumentStorage storage,
            KycPersonalValidator personal,KycApplicationService responses,JdbcTemplate jdbc,
            KycProfilePhotoProperties profilePhotoProperties){
        this.actors=actors;this.applications=applications;this.documents=documents;this.categories=categories;
        this.reviews=reviews;this.storage=storage;this.personal=personal;this.responses=responses;this.jdbc=jdbc;
        this.profilePhotoProperties=profilePhotoProperties;
    }
    @Transactional public KycApplicationResponse submit(Authentication auth,long version){
        var helper=actors.helper(auth,true);var app=applications.lockOrCreate(helper.id());KycApplicationService.editable(app,version);
        Map<String,String> errors=personal.submissionErrors(app);var selected=categories.selected(helper.id());
        if(selected.isEmpty())errors.put("category_ids","Select at least one active work category");
        for(var c:selected)if(!categories.lockActive(c.id()))errors.put("category_ids","A selected category is inactive");
        boolean requireProfilePhoto=app.profilePhotoRequired()
            || (app.status()==KycApplicationStatus.REJECTED&&profilePhotoProperties.isRequireForNewApplications());
        var current=documents.current(helper.id());
        for(var type:KycDocumentType.values()){
            var d=current.stream().filter(x->x.documentType()==type).findFirst().orElse(null);
            if(d==null){
                if(type!=KycDocumentType.PROFILE_PHOTO||requireProfilePhoto)
                    errors.put("documents."+type,"Required document is missing");
            }else if(d.status()==KycDocumentStatus.REJECTED)errors.put("documents."+type,"Replace the rejected document");
            else if(!storage.usable(d.objectKey(),d.sizeBytes(),d.sha256()))errors.put("documents."+type,"Document is unavailable; upload a replacement");
        }
        if(app.status()==KycApplicationStatus.REJECTED){
            var history=reviews.history(helper.id());
            var rejection=history.stream().filter(e->"REJECTED".equals(e.get("event_type"))).reduce((x,y)->y).orElseThrow();
            JsonNode fields=(JsonNode)rejection.get("correction_fields");
            var previous=reviews.snapshots(helper.id()).getLast();
            JsonNode old=(JsonNode)previous.get("personal_information");
            Map<String,Object> now=personal.personal(app);
            fields.forEach(field->{
                Object value=now.get(field.asText());String currentValue=value==null?null:value.toString();
                JsonNode original=old.get(field.asText());String previousValue=original==null||original.isNull()?null:original.asText();
                if(Objects.equals(currentValue,previousValue))errors.put(field.asText(),"Correct the rejected personal information before resubmitting");
            });
        }
        if(!errors.isEmpty())throw KycException.invalid(errors);
        if(requireProfilePhoto&&!app.profilePhotoRequired())applications.requireProfilePhoto(helper.id());
        applications.submit(helper.id());applications.touch(helper.id());
        reviews.snapshot(helper.id(),app.submissionNumber()+1,personal.personal(app),selected,
            current.stream().map(d->Map.of("document_id",d.id(),"document_type",d.documentType().name(),"revision",d.revision())).toList());
        reviews.event(helper.id(),app.submissionNumber()+1,helper.id(),app.submissionNumber()==0?"SUBMITTED":"RESUBMITTED",
            app.status().name(),"SUBMITTED",null,List.of(),List.of());
        jdbc.update("""
            UPDATE helper_profiles SET approval_status='PENDING_APPROVAL',approved_at=NULL,updated_at=now()
            WHERE user_id=? AND approval_status<>'SUSPENDED'
            """,helper.id());
        if(scheduledReplacement!=null)scheduledReplacement.helperBecameIneligible(helper.id(),"KYC_RESUBMITTED");
        return responses.response(helper,applications.find(helper.id()).orElseThrow());
    }
}
