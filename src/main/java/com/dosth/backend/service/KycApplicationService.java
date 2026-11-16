package com.dosth.backend.service;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.validation.KycPersonalValidator;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class KycApplicationService {
    private final KycActorService actors;
    private final KycApplicationRepository applications;
    private final KycDocumentRepository documents;
    private final HelperCategoryRepository categories;
    private final KycReviewRepository reviews;
    private final KycPersonalValidator personal;
    public KycApplicationService(KycActorService actors,KycApplicationRepository applications,KycDocumentRepository documents,
            HelperCategoryRepository categories,KycReviewRepository reviews,KycPersonalValidator personal){
        this.actors=actors;this.applications=applications;this.documents=documents;this.categories=categories;this.reviews=reviews;this.personal=personal;
    }
    @Transactional public KycApplicationResponse own(Authentication auth){
        var h=actors.helper(auth,false);return response(h,applications.find(h.id()).orElse(null));
    }
    @Transactional public KycApplicationResponse save(Authentication auth,KycDraftPatchRequest request){
        var h=actors.helper(auth,true);var app=applications.lockOrCreate(h.id());editable(app,request.expectedVersion());
        applications.savePersonal(h.id(),personal.merge(app,request));applications.touch(h.id());
        return response(h,applications.find(h.id()).orElseThrow());
    }
    @Transactional public KycCategoriesResponse categories(Authentication auth){
        var h=actors.helper(auth,false);return new KycCategoriesResponse(categories.active(),categories.selected(h.id()),applications.find(h.id()).map(KycApplication::version).orElse(0L));
    }
    @Transactional public KycCategoriesResponse saveCategories(Authentication auth,KycCategorySelectionRequest request){
        var h=actors.helper(auth,true);var app=applications.lockOrCreate(h.id());editable(app,request.expectedVersion());
        if(new HashSet<>(request.categoryIds()).size()!=request.categoryIds().size()||request.categoryIds().size()>100)throw KycException.invalid(Map.of("category_ids","Unique valid categories are required"));
        for(Long id:request.categoryIds().stream().sorted().toList())if(id==null||!categories.lockActive(id))throw KycException.invalid(Map.of("category_ids","Category does not exist or is inactive"));
        categories.replace(h.id(),request.categoryIds());applications.touch(h.id());
        return new KycCategoriesResponse(categories.active(),categories.selected(h.id()),app.version()+1);
    }
    public KycApplicationResponse response(KycActorService.Helper h,KycApplication app){
        long version=app==null?0:app.version();
        return new KycApplicationResponse(h.id(),h.phone(),false,personal.personal(app),app==null?KycApplicationStatus.DRAFT:app.status(),
            version,app==null?0:app.submissionNumber(),app==null?null:app.reviewerUserId(),app==null?null:app.reviewRemarks(),
            app==null?null:app.submittedAt(),app==null?null:app.reviewedAt(),categories.selected(h.id()),
            documents.current(h.id()).stream().map(d->document(d,version)).toList(),reviews.history(h.id()));
    }
    public static KycDocumentResponse document(KycDocument d,long version){
        return new KycDocumentResponse(d.id(),d.documentType(),d.revision(),d.status(),d.reviewReason(),d.mediaType(),
            d.sizeBytes(),d.uploadedAt(),d.reviewedBy(),d.reviewedAt(),version);
    }
    public static void editable(KycApplication app,long version){
        if(version<0||app.version()!=version||!app.status().editable())throw KycException.conflict();
    }
}
