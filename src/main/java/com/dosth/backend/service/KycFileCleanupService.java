package com.dosth.backend.service;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.repository.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class KycFileCleanupService {
    private final KycFileCleanupRepository queue;
    private final KycDocumentRepository documents;
    private final LocalKycDocumentStorage storage;
    public KycFileCleanupService(KycFileCleanupRepository queue,KycDocumentRepository documents,LocalKycDocumentStorage storage){
        this.queue=queue;this.documents=documents;this.storage=storage;
    }
    @Scheduled(initialDelayString="${kyc.storage.cleanup-initial-delay-ms:60000}",fixedDelayString="${kyc.storage.cleanup-delay-ms:60000}")
    @Transactional public void cleanup(){
        for(String key:queue.due()){
            if(documents.currentKey(key)){queue.cancel(key);continue;}
            try{storage.delete(key);documents.purged(key);queue.cancel(key);}
            catch(KycException e){queue.retry(key);}
        }
    }
}
