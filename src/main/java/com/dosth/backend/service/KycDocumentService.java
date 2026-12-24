package com.dosth.backend.service;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.config.KycStorageProperties;
import com.dosth.backend.dto.*;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.ProfileImageValidator;
import com.dosth.backend.validation.KycUploadValidator;
import java.io.InputStream;
import java.time.OffsetDateTime;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import org.springframework.web.multipart.MultipartFile;
@Service
public class KycDocumentService {
    public record Content(InputStream input,String mediaType,long sizeBytes,String downloadName){}
    private final KycActorService actors;
    private final KycApplicationRepository applications;
    private final KycDocumentRepository documents;
    private final KycFileCleanupRepository cleanup;
    private final KycReviewRepository reviews;
    private final KycUploadValidator validator;
    private final ProfileImageValidator profileImageValidator;
    private final LocalKycDocumentStorage storage;
    private final KycStorageProperties properties;
    public KycDocumentService(KycActorService actors,KycApplicationRepository applications,KycDocumentRepository documents,
            KycFileCleanupRepository cleanup,KycReviewRepository reviews,KycUploadValidator validator,
            ProfileImageValidator profileImageValidator,LocalKycDocumentStorage storage,KycStorageProperties properties){
        this.actors=actors;this.applications=applications;this.documents=documents;this.cleanup=cleanup;
        this.reviews=reviews;this.validator=validator;this.profileImageValidator=profileImageValidator;
        this.storage=storage;this.properties=properties;
    }
    @Transactional public KycDocumentResponse upload(Authentication auth,KycDocumentType type,long version,MultipartFile file){
        var helper=actors.helper(auth,true);var app=applications.lockOrCreate(helper.id());KycApplicationService.editable(app,version);
        var upload=validator.validate(file);
        byte[] bytes=upload.bytes();String mediaType=upload.mediaType();String digest=upload.sha256();String extension=upload.extension();
        if(type==KycDocumentType.PROFILE_PHOTO){
            var normalized=profileImageValidator.validate(bytes,mediaType);
            bytes=normalized.bytes();mediaType=normalized.mediaType();digest=normalized.sha256();extension="png";
        }
        var old=documents.current(helper.id()).stream().filter(d->d.documentType()==type).findFirst().orElse(null);
        int revision=documents.nextRevision(helper.id(),type);
        String key=storage.newKey(helper.id(),type,extension);
        cleanup.reserve(key);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status){
                if(status!=STATUS_COMMITTED)try{storage.delete(key);}catch(KycException ignored){ /* durable reservation retries */ }
            }
        });
        storage.write(key,bytes);
        if(old!=null){documents.retire(old.id(),false);retireFile(old);}
        long id=documents.insert(helper.id(),type,key,upload.originalFilename(),mediaType,bytes.length,
            digest,revision,old==null?null:old.id());
        cleanup.cancel(key);applications.touch(helper.id());
        return KycApplicationService.document(documents.find(helper.id(),id).orElseThrow(),app.version()+1);
    }
    @Transactional public KycDocumentResponse metadata(Authentication auth,long id){
        var helper=actors.helper(auth,false);var d=owned(helper.id(),id);
        return KycApplicationService.document(d,applications.find(helper.id()).map(KycApplication::version).orElse(0L));
    }
    @Transactional public Content ownContent(Authentication auth,long id){
        var helper=actors.helper(auth,false);return content(helper.id(),owned(helper.id(),id),helper.id());
    }
    @Transactional public Content adminContent(Authentication auth,long helperId,long id){
        long admin=actors.admin(auth);actors.target(helperId,false);
        var d=documents.find(helperId,id).orElseThrow(this::missing);
        if(d.filePurgedAt()!=null||!documents.referencedBySubmission(helperId,id))throw missing();
        return content(helperId,d,admin);
    }
    private Content content(long helperId,KycDocument d,long actor){
        InputStream input=storage.open(d.objectKey(),d.sizeBytes(),d.sha256());
        try{reviews.access(actor,d.id());}
        catch(RuntimeException e){try{input.close();}catch(Exception ignored){}throw e;}
        return new Content(input,d.mediaType(),d.sizeBytes(),"kyc-"+d.documentType().directory()+"-r"+d.revision()+(d.mediaType().equals("image/png")?".png":".jpg"));
    }
    @Transactional public void delete(Authentication auth,long id,long version){
        var helper=actors.helper(auth,true);var app=applications.lockOrCreate(helper.id());KycApplicationService.editable(app,version);
        var d=owned(helper.id(),id);
        if(!d.current()||d.status()==KycDocumentStatus.APPROVED)throw KycException.conflict();
        documents.retire(id,true);retireFile(d);applications.touch(helper.id());
    }
    private void retireFile(KycDocument d){
        int days=documents.referencedBySubmission(d.helperId(),d.id())?properties.getRetiredRetentionDays():0;
        if(days<0||days>3650)throw new IllegalStateException("Invalid KYC retention configuration");
        cleanup.schedule(d.objectKey(),OffsetDateTime.now().plusDays(days));
    }
    private KycDocument owned(long helperId,long id){
        var d=documents.find(helperId,id).orElseThrow(this::missing);
        if(d.deletedAt()!=null||d.filePurgedAt()!=null)throw missing();return d;
    }
    private KycException missing(){return new KycException(HttpStatus.NOT_FOUND,"Document is unavailable");}
}
