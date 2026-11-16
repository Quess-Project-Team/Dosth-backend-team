package com.dosth.backend.service;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.*;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
        // Shared locks coordinate with KYC decisions and the existing deactivation row locks.
        var rows=jdbc.query("""
            SELECT u.role::text,u.status::text,h.approval_status::text FROM users u
            JOIN helper_profiles h ON h.user_id=u.id WHERE u.id=? FOR SHARE OF u,h
            """,(r,n)->List.of(r.getString(1),r.getString(2),r.getString(3)),helperId);
        if(rows.isEmpty())return new Eligibility(false,List.of("HELPER_NOT_FOUND"));
        List<String> reasons=new ArrayList<>();var row=rows.getFirst();
        if(!row.get(0).equals("HELPER"))reasons.add("WRONG_ROLE");
        if(!row.get(1).equals("ACTIVE"))reasons.add("ACCOUNT_INACTIVE");
        if(!row.get(2).equals("APPROVED"))reasons.add("HELPER_NOT_APPROVED");
        var app=applications.find(helperId).orElse(null);
        if(app==null||app.status()!=KycApplicationStatus.APPROVED)reasons.add("KYC_NOT_APPROVED");
        var docs=documents.current(helperId);
        if(docs.size()!=4||docs.stream().anyMatch(d->d.status()!=KycDocumentStatus.APPROVED
                ||!storage.usable(d.objectKey(),d.sizeBytes(),d.sha256())))reasons.add("DOCUMENTS_NOT_APPROVED_OR_UNAVAILABLE");
        return new Eligibility(reasons.isEmpty(),List.copyOf(reasons));
    }
}
