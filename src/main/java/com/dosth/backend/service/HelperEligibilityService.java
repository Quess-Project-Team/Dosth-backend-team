package com.dosth.backend.service;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
/** Future availability/dispatch/acceptance boundaries must invoke this service within their transaction. */
@Service
public class HelperEligibilityService {
    public record Eligibility(boolean eligible,List<String> reasons){}
    private final JdbcTemplate jdbc;private final KycApplicationRepository applications;
    private final KycDocumentRepository documents;private final LocalKycDocumentStorage storage;
    public HelperEligibilityService(JdbcTemplate jdbc,KycApplicationRepository applications,KycDocumentRepository documents,LocalKycDocumentStorage storage){
        this.jdbc=jdbc;this.applications=applications;this.documents=documents;this.storage=storage;
    }
    @Transactional public Eligibility check(long helperId){
        if(TransactionSynchronizationManager.isCurrentTransactionReadOnly())return checkForReadOnlyListing(helperId);
        return checkWithRowLock(helperId);
    }
    private Eligibility checkForReadOnlyListing(long helperId){return evaluate(helperId,false);}
    private Eligibility checkWithRowLock(long helperId){return evaluate(helperId,true);}
    private Eligibility evaluate(long helperId,boolean lockRows){
        // Shared locks coordinate with KYC decisions and the existing deactivation row locks.
        var rows=jdbc.query("""
            SELECT u.role::text,u.status::text,h.approval_status::text FROM helper_profiles h
            JOIN users u ON h.user_id=u.id WHERE u.id=?
            """+(lockRows?" FOR SHARE OF h,u":""),(r,n)->List.of(r.getString(1),r.getString(2),r.getString(3)),helperId);
        if(rows.isEmpty())return new Eligibility(false,List.of("HELPER_NOT_FOUND"));
        var app=applications.find(helperId).orElse(null);
        var docs=documents.current(helperId);
        var row=rows.getFirst();
        return evaluate(row.get(0),row.get(1),row.get(2),app==null?null:app.status().name(),docs);
    }

    /**
     * Read-only bulk eligibility for discovery pages. The two database reads cover all candidates,
     * and the method deliberately takes no row locks; quote and acceptance still use check(long).
     */
    @Transactional(readOnly=true)
    public Map<Long,Eligibility> checkAll(Collection<Long> helperIds){
        List<Long> ids=helperIds==null?List.of():helperIds.stream().filter(Objects::nonNull).filter(id->id>0).distinct().sorted().toList();
        if(ids.isEmpty())return Map.of();
        String placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        Map<Long,List<String>> states=new HashMap<>();
        jdbc.query("""
            SELECT h.user_id,u.role::text,u.status::text,h.approval_status::text,a.status::text
            FROM helper_profiles h JOIN users u ON h.user_id=u.id
            LEFT JOIN helper_kyc_applications a ON a.helper_id=h.user_id
            WHERE h.user_id IN (
            """+placeholders+")",(r,n)->{
                states.put(r.getLong(1),Arrays.asList(r.getString(2),r.getString(3),r.getString(4),r.getString(5)));
                return null;
            },ids.toArray());
        Map<Long,List<KycDocument>> currentDocs=new HashMap<>();
        for(KycDocument document:documents.currentForHelpers(ids))
            currentDocs.computeIfAbsent(document.helperId(),ignored->new ArrayList<>()).add(document);
        Map<Long,Eligibility> result=new LinkedHashMap<>();
        for(long id:ids){
            List<String> state=states.get(id);
            result.put(id,state==null?new Eligibility(false,List.of("HELPER_NOT_FOUND")):
                    evaluate(state.get(0),state.get(1),state.get(2),state.get(3),currentDocs.getOrDefault(id,List.of())));
        }
        return Map.copyOf(result);
    }

    private Eligibility evaluate(String role,String accountStatus,String approvalStatus,String kycStatus,List<KycDocument> docs){
        List<String> reasons=new ArrayList<>();
        if(!"HELPER".equals(role))reasons.add("WRONG_ROLE");
        if(!"ACTIVE".equals(accountStatus))reasons.add("ACCOUNT_INACTIVE");
        if(!"APPROVED".equals(approvalStatus))reasons.add("HELPER_NOT_APPROVED");
        if(!KycApplicationStatus.APPROVED.name().equals(kycStatus))reasons.add("KYC_NOT_APPROVED");
        Set<KycDocumentType> foundRequired=new HashSet<>();
        boolean invalidRequired=false;
        for(KycDocument document:docs){
            if(!KycDocumentType.bookingRequired().contains(document.documentType()))continue;
            foundRequired.add(document.documentType());
            if(document.status()!=KycDocumentStatus.APPROVED
                    ||!storage.usable(document.objectKey(),document.sizeBytes(),document.sha256()))invalidRequired=true;
        }
        if(foundRequired.size()!=KycDocumentType.bookingRequired().size()||invalidRequired)
            reasons.add("DOCUMENTS_NOT_APPROVED_OR_UNAVAILABLE");
        return new Eligibility(reasons.isEmpty(),List.copyOf(reasons));
    }
}
