package com.dosth.backend.kyc;
import com.dosth.backend.entity.*;
import com.dosth.backend.service.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.test.web.servlet.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class KycApiIntegrationTest {
    static final String BASE="/api/v1/helpers/me/kyc";
    @Autowired MockMvc mvc;@Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtEncoder encoder;
    @Autowired HelperEligibilityService eligibility;
    @Value("${jwt.issuer}") String issuer;@Value("${jwt.audience}") String audience;
    long helperId,adminId;String helper,admin;
    @BeforeEach void setup(){
        helperId=KycFixtures.user(jdbc,"HELPER","ACTIVE");adminId=KycFixtures.user(jdbc,"ADMIN","ACTIVE");
        helper=bearer(helperId,"HELPER",audience,Instant.now().plusSeconds(300));admin=bearer(adminId,"ADMIN",audience,Instant.now().plusSeconds(300));
    }
    @Test void completeHttpRejectionReplacementResubmissionAndApproval()throws Exception{
        mvc.perform(get(BASE).header("Authorization",helper)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0)).andExpect(jsonPath("$.phone_verification_established").value(false));
        var first=body(mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content("{\"expected_version\":0,\"full_legal_name\":\"Synthetic Legal Name\"}")).andExpect(status().isOk()));
        var personal=json.createObjectNode().put("expected_version",first.path("version").asLong()).put("date_of_birth","1995-01-01")
            .put("address_line1","Synthetic Street").put("city","Synthetic City").put("state","Synthetic State").put("pin_code","560001");
        var draft=body(mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(personal))).andExpect(status().isOk()));
        mvc.perform(get(BASE+"/categories").header("Authorization",helper)).andExpect(status().isOk()).andExpect(jsonPath("$.available").isArray());
        long category=KycFixtures.category(jdbc,true);
        var categories=body(mvc.perform(put(BASE+"/categories").header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content("{\"expected_version\":"+draft.path("version").asLong()+",\"category_ids\":["+category+"]}")).andExpect(status().isOk()));
        long version=categories.path("version").asLong();
        for(var type:KycDocumentType.values()){
            var upload=body(mvc.perform(multipart(HttpMethod.PUT,BASE+"/documents/{type}",type).file(LocalKycDocumentStorageTest.image())
                .param("expected_version",Long.toString(version)).header("Authorization",helper)).andExpect(status().isCreated()));
            assertThat(upload.has("object_key")).isFalse();assertThat(upload.has("original_filename")).isFalse();
            version=upload.path("application_version").asLong();
        }
        var ready=own();long documentId=ready.path("documents").get(0).path("document_id").asLong();
        mvc.perform(get(BASE+"/documents/"+documentId).header("Authorization",helper)).andExpect(status().isOk());
        mvc.perform(get(BASE+"/documents/"+documentId+"/content").header("Authorization",helper))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(header().string("X-Content-Type-Options","nosniff")).andExpect(content().contentType("image/png"));
        var submitted=submit(version);
        String reviewBase="/api/v1/admin/helpers/"+helperId+"/kyc";
        var queue=body(mvc.perform(get("/api/v1/admin/kyc/applications?status=SUBMITTED").header("Authorization",admin))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content").isArray()));
        java.util.List<String> envelopeFields=new java.util.ArrayList<>();queue.fieldNames().forEachRemaining(envelopeFields::add);
        assertThat(envelopeFields).containsExactlyInAnyOrder("content","page","size","totalElements");
        JsonNode ownQueueItem=null;
        for(var item:queue.path("content"))if(item.path("helper_id").asLong()==helperId)ownQueueItem=item;
        assertThat(ownQueueItem).isNotNull();
        java.util.List<String> itemFields=new java.util.ArrayList<>();ownQueueItem.fieldNames().forEachRemaining(itemFields::add);
        assertThat(itemFields).containsExactlyInAnyOrder("helper_id","full_legal_name","status","version",
            "submission_number","submitted_at","reviewer_user_id");
        var detail=body(mvc.perform(get(reviewBase).header("Authorization",admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.documents.length()").value(5)));
        JsonNode profilePhoto=null;
        for(JsonNode item:detail.path("documents"))if("PROFILE_PHOTO".equals(item.path("document_type").asText()))profilePhoto=item;
        assertThat(profilePhoto).isNotNull();
        long profilePhotoId=profilePhoto.path("document_id").asLong();
        mvc.perform(get(reviewBase+"/documents/"+profilePhotoId+"/content").header("Authorization",admin))
            .andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        mvc.perform(get(reviewBase+"/documents/"+documentId+"/content").header("Authorization",admin)).andExpect(status().isOk());
        var reviewing=start(submitted);
        var reject=decision(reviewing,"REJECTED",documentId);
        var rejected=body(mvc.perform(post(reviewBase+"/decision").header("Authorization",admin).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(reject))).andExpect(status().isOk()));
        assertThat(rejected.path("status").asText()).isEqualTo("REJECTED");
        var rejectedDocument=rejected.path("documents").get(0);
        var replaced=body(mvc.perform(multipart(HttpMethod.PUT,BASE+"/documents/{type}",rejectedDocument.path("document_type").asText()).file(LocalKycDocumentStorageTest.image())
            .param("expected_version",rejected.path("version").asText()).header("Authorization",helper)).andExpect(status().isOk()));
        var second=submit(replaced.path("application_version").asLong());assertThat(second.path("submission_number").asInt()).isEqualTo(2);
        var secondReview=start(second);
        var approved=body(mvc.perform(post(reviewBase+"/decision").header("Authorization",admin).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(decision(secondReview,"APPROVED",-1)))).andExpect(status().isOk()));
        assertThat(approved.path("status").asText()).isEqualTo("APPROVED");assertThat(eligibility.check(helperId).eligible()).isTrue();
        mvc.perform(get(reviewBase+"/history").header("Authorization",admin)).andExpect(status().isOk()).andExpect(jsonPath("$.submissions.length()").value(2)).andExpect(jsonPath("$.events.length()").value(6));
        mvc.perform(delete(BASE+"/documents/"+documentId).param("expected_version",approved.path("version").asText()).header("Authorization",helper)).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/admin/helpers/"+helperId).header("Authorization",admin)).andExpect(status().isOk()).andExpect(jsonPath("$.approval_status").value("APPROVED")).andExpect(jsonPath("$.kyc_status").doesNotExist());
    }
    @Test void deletesDraftDocumentAndReturns404Afterwards()throws Exception{
        var uploaded=body(mvc.perform(multipart(HttpMethod.PUT,BASE+"/documents/ADDRESS_PROOF").file(LocalKycDocumentStorageTest.image()).param("expected_version","0").header("Authorization",helper)).andExpect(status().isCreated()));
        mvc.perform(delete(BASE+"/documents/"+uploaded.path("document_id").asLong()).param("expected_version","1").header("Authorization",helper)).andExpect(status().isNoContent());
        mvc.perform(get(BASE+"/documents/"+uploaded.path("document_id").asLong()).header("Authorization",helper)).andExpect(status().isNotFound());
    }
    @Test void rejectsWrongRolesMissingExpiredAndWrongAudienceTokens()throws Exception{
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE).header("Authorization",admin)).andExpect(status().isForbidden());
        long customer=KycFixtures.user(jdbc,"CUSTOMER","ACTIVE");
        mvc.perform(get(BASE).header("Authorization",bearer(customer,"CUSTOMER",audience,Instant.now().plusSeconds(300)))).andExpect(status().isForbidden());
        mvc.perform(get(BASE).header("Authorization",bearer(helperId,"HELPER","wrong",Instant.now().plusSeconds(300)))).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE).header("Authorization",bearer(helperId,"HELPER",audience,Instant.now().minusSeconds(120)))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/kyc/applications").header("Authorization",helper)).andExpect(status().isForbidden());
    }
    @Test void rejectsCrossHelperMetadataDownloadAndDeletion()throws Exception{
        var upload=body(mvc.perform(multipart(HttpMethod.PUT,BASE+"/documents/ADDRESS_PROOF").file(LocalKycDocumentStorageTest.image()).param("expected_version","0").header("Authorization",helper)).andExpect(status().isCreated()));
        long other=KycFixtures.user(jdbc,"HELPER","ACTIVE");String token=bearer(other,"HELPER",audience,Instant.now().plusSeconds(300));
        String path=BASE+"/documents/"+upload.path("document_id").asLong();
        mvc.perform(get(path).header("Authorization",token)).andExpect(status().isNotFound());
        mvc.perform(get(path+"/content").header("Authorization",token)).andExpect(status().isNotFound());
        mvc.perform(delete(path).param("expected_version","0").header("Authorization",token)).andExpect(status().isNotFound());
    }
    @Test void returnsStructuredValidationAndRejectsProtectedFields()throws Exception{
        mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content("{\"expected_version\":0,\"pin_code\":\"abc\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.pin_code").exists());
        mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content("{\"expected_version\":0,\"phone\":\"not-editable\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.body").exists());
        mvc.perform(post(BASE+"/submissions").header("Authorization",helper).contentType(MediaType.APPLICATION_JSON).content("{\"expected_version\":0}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.full_legal_name").exists());
        mvc.perform(put(BASE+"/categories").header("Authorization",helper).contentType(MediaType.APPLICATION_JSON).content("{\"expected_version\":0,\"category_ids\":[9223372036854775807]}")).andExpect(status().isBadRequest());
    }
    @Test void rejectsInvalidSemanticFieldsThroughHttpWithoutPersistingThePatch()throws Exception{
        var initial=body(mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",0,"full_legal_name","Synthetic Legal Name"))))
            .andExpect(status().isOk()));
        mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",initial.path("version").asLong(),"full_legal_name","Ravi@1234","city","123456","state","१२३४५६"))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.full_legal_name").exists())
            .andExpect(jsonPath("$.errors.city").exists()).andExpect(jsonPath("$.errors.state").exists());
        assertThat(jdbc.queryForObject("SELECT full_legal_name FROM helper_kyc_applications WHERE helper_id=?",String.class,helperId)).isEqualTo("Synthetic Legal Name");
        assertThat(jdbc.queryForObject("SELECT version FROM helper_kyc_applications WHERE helper_id=?",Long.class,helperId)).isEqualTo(initial.path("version").asLong());
        assertThat(jdbc.queryForObject("SELECT full_name FROM helper_profiles WHERE user_id=?",String.class,helperId)).isEqualTo("Synthetic Display Name");
    }
    @Test void preservesUnicodeDraftValuesTrimmingAndNullClearingThroughHttp()throws Exception{
        var draft=body(mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",0,"full_legal_name"," Jose\u0301 D’Arcy ","city"," Sector 62 ","state"," ओडिशा "))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.personal_information.full_legal_name").value("Jose\u0301 D’Arcy"))
            .andExpect(jsonPath("$.personal_information.city").value("Sector 62")));
        var clearing=json.createObjectNode().put("expected_version",draft.path("version").asLong()).putNull("city");
        mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(clearing)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.personal_information.city").isEmpty())
            .andExpect(jsonPath("$.personal_information.full_legal_name").value("Jose\u0301 D’Arcy"));
    }
    @Test void enforcesEighteenthBirthdayThroughHttpWithoutPersistingUnderagePatch()throws Exception{
        var cutoff=java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusYears(18);
        var draft=body(mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",0,"date_of_birth",cutoff.toString()))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.personal_information.date_of_birth").value(cutoff.toString())));
        mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",draft.path("version").asLong(),"date_of_birth",cutoff.plusDays(1).toString()))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.date_of_birth").value("Helper must be at least 18 years old"));
        mvc.perform(get(BASE).header("Authorization",helper)).andExpect(status().isOk())
            .andExpect(jsonPath("$.personal_information.date_of_birth").value(cutoff.toString()))
            .andExpect(jsonPath("$.version").value(draft.path("version").asLong()));
    }
    @Test void rejectsInvalidAndOversizedUploadsWithoutSuccess()throws Exception{
        mvc.perform(put(BASE+"/documents/ADDRESS_PROOF").header("Authorization",helper)
            .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnsupportedMediaType());
        mvc.perform(multipart(HttpMethod.PUT,BASE+"/documents/ADDRESS_PROOF").file(new org.springframework.mock.web.MockMultipartFile("file","id.jpg","image/jpeg","fake".getBytes()))
            .param("expected_version","0").header("Authorization",helper)).andExpect(status().isUnsupportedMediaType());
        mvc.perform(multipart(HttpMethod.PUT,BASE+"/documents/ADDRESS_PROOF").file(new org.springframework.mock.web.MockMultipartFile("file",new byte[5*1024*1024+1]))
            .param("expected_version","0").header("Authorization",helper)).andExpect(status().isPayloadTooLarge());
        mvc.perform(multipart(HttpMethod.PUT,BASE+"/documents/INVALID").file(LocalKycDocumentStorageTest.image()).param("expected_version","0").header("Authorization",helper)).andExpect(status().isBadRequest());
    }
    @Test void currentSuspensionOverridesPreviouslyIssuedTokens()throws Exception{
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",helperId);
        mvc.perform(get(BASE).header("Authorization",helper)).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?",adminId);
        mvc.perform(get("/api/v1/admin/kyc/applications").header("Authorization",admin))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }
    @Test void rejectsMalformedReviewAndPagination()throws Exception{
        mvc.perform(get("/api/v1/admin/kyc/applications?size=101").header("Authorization",admin)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/admin/helpers/"+helperId+"/kyc/decision").header("Authorization",admin)
            .contentType(MediaType.APPLICATION_JSON).content("{\"expected_version\":0,\"submission_number\":1,\"decision\":\"REJECTED\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.remarks").exists());
    }
    @Test void rejectsRepeatedSequentialAndNinePrefixedPinCodesThroughHttpAndAcceptsValidOnes()throws Exception{
        for(String invalidPin:List.of("111111","123456","912345")){
            mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("expected_version",0,"pin_code",invalidPin))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.pin_code").value("Enter a valid Indian PIN code"));
        }
        mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",0,"pin_code","012345"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors.pin_code").value("A six-digit Indian PIN is required"));
        var first=body(mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",0,"pin_code","560001"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.personal_information.pin_code").value("560001")));
        mvc.perform(patch(BASE).header("Authorization",helper).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("expected_version",first.path("version").asLong(),"pin_code","751001"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.personal_information.pin_code").value("751001"));
    }
    @Test void queuePlacesNewSubmittedApplicationOnFirstPageEvenWithManyOlderTerminalApplications()throws Exception{
        long baseline=body(mvc.perform(get("/api/v1/admin/kyc/applications").header("Authorization",admin)).andExpect(status().isOk())).path("totalElements").asLong();
        java.time.OffsetDateTime base=java.time.OffsetDateTime.now().minusDays(30);
        Set<Long> seededIds=new HashSet<>();
        for(int i=0;i<25;i++){
            seededIds.add(seedQueueApplication(i%2==0?"APPROVED":"REJECTED",base.plusHours(i)));
        }
        long newestSubmittedId=seedQueueApplication("SUBMITTED",java.time.OffsetDateTime.now());
        seededIds.add(newestSubmittedId);

        long expectedTotal=baseline+26;
        var page0=body(mvc.perform(get("/api/v1/admin/kyc/applications").header("Authorization",admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(0))
            .andExpect(jsonPath("$.size").value(20))
            .andExpect(jsonPath("$.totalElements").value(expectedTotal)));
        List<String> envelopeFields=new ArrayList<>();
        page0.fieldNames().forEachRemaining(envelopeFields::add);
        assertThat(envelopeFields).containsExactlyInAnyOrder("content","page","size","totalElements");
        assertThat(page0.path("content")).hasSize(20);

        boolean foundNewestOnPage0=false;
        for(var item:page0.path("content")){
            long id=item.path("helper_id").asLong();
            String rowStatus=item.path("status").asText();
            if(id==newestSubmittedId){
                assertThat(rowStatus).isEqualTo("SUBMITTED");
                foundNewestOnPage0=true;
                break;
            }
            assertThat(seededIds).doesNotContain(id);
            assertThat(rowStatus).isIn("SUBMITTED","IN_REVIEW");
        }
        assertThat(foundNewestOnPage0).isTrue();

        List<Long> allIds=readAllQueueItems(null,100,expectedTotal).stream().map(item->item.path("helper_id").asLong()).toList();
        assertThat(allIds).hasSize((int)expectedTotal).doesNotHaveDuplicates().containsAll(seededIds);
    }
    @Test void queuePrioritizesSubmittedAndInReviewBeforeApprovedAndRejectedAndRejectsDraft()throws Exception{
        long baseline=body(mvc.perform(get("/api/v1/admin/kyc/applications").header("Authorization",admin)).andExpect(status().isOk())).path("totalElements").asLong();
        java.time.OffsetDateTime now=java.time.OffsetDateTime.now();
        long rejectedId=seedQueueApplication("REJECTED",now.minusMinutes(1));
        long approvedId=seedQueueApplication("APPROVED",now.minusMinutes(2));
        long submittedId=seedQueueApplication("SUBMITTED",now.minusDays(5));
        long inReviewId=seedQueueApplication("IN_REVIEW",now.minusDays(1));
        Set<Long> seededSet=Set.of(rejectedId,approvedId,submittedId,inReviewId);

        List<Long> orderedSeededIds=readAllQueueItems(null,100,baseline+4).stream()
            .map(item->item.path("helper_id").asLong())
            .filter(seededSet::contains)
            .toList();
        assertThat(orderedSeededIds).containsExactly(inReviewId,submittedId,rejectedId,approvedId);

        mvc.perform(get("/api/v1/admin/kyc/applications?status=DRAFT").header("Authorization",admin))
            .andExpect(status().isBadRequest());
    }
    @Test void queueFilterBySubmittedReturnsNewestFirstAcrossPagesWithoutDuplicatesOrGaps()throws Exception{
        long baselineSubmitted=body(mvc.perform(get("/api/v1/admin/kyc/applications?status=SUBMITTED").header("Authorization",admin)).andExpect(status().isOk())).path("totalElements").asLong();
        java.time.OffsetDateTime base=java.time.OffsetDateTime.now().minusDays(10);
        List<Long> expectedDesc=new ArrayList<>();
        for(int i=0;i<25;i++){
            expectedDesc.add(seedQueueApplication("SUBMITTED",base.plusHours(i)));
        }
        Collections.reverse(expectedDesc);
        Set<Long> expectedSet=new HashSet<>(expectedDesc);
        long excludedInReview=seedQueueApplication("IN_REVIEW",java.time.OffsetDateTime.now().plusMinutes(5));
        long excludedApproved=seedQueueApplication("APPROVED",java.time.OffsetDateTime.now().plusMinutes(10));

        long expectedTotal=baselineSubmitted+25;
        List<JsonNode> items=readAllQueueItems("SUBMITTED",20,expectedTotal);
        List<Long> allIds=new ArrayList<>();
        List<Long> seededOrder=new ArrayList<>();
        for(var item:items){
            assertThat(item.path("status").asText()).isEqualTo("SUBMITTED");
            long id=item.path("helper_id").asLong();
            assertThat(id).isNotEqualTo(excludedInReview).isNotEqualTo(excludedApproved);
            allIds.add(id);
            if(expectedSet.contains(id))seededOrder.add(id);
        }
        assertThat(allIds).hasSize((int)expectedTotal).doesNotHaveDuplicates();
        assertThat(seededOrder).containsExactlyElementsOf(expectedDesc);
    }
    List<JsonNode> readAllQueueItems(String status,int size,long expectedTotal)throws Exception{
        List<JsonNode> all=new ArrayList<>();
        int page=0;
        while(true){
            var req=get("/api/v1/admin/kyc/applications").param("page",Integer.toString(page)).param("size",Integer.toString(size));
            if(status!=null)req=req.param("status",status);
            var res=body(mvc.perform(req.header("Authorization",admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(page))
                .andExpect(jsonPath("$.size").value(size))
                .andExpect(jsonPath("$.totalElements").value(expectedTotal)));
            List<String> fields=new ArrayList<>();res.fieldNames().forEachRemaining(fields::add);
            assertThat(fields).containsExactlyInAnyOrder("content","page","size","totalElements");
            var content=res.path("content");
            if(content.isEmpty()||all.size()>=expectedTotal)break;
            content.forEach(all::add);
            if(content.size()<size||all.size()>=expectedTotal)break;
            page++;
        }
        return all;
    }
    long seedQueueApplication(String status,java.time.OffsetDateTime submittedAt){
        long id=KycFixtures.user(jdbc,"HELPER","ACTIVE");
        jdbc.update("""
            INSERT INTO helper_kyc_applications(helper_id,full_legal_name,status,version,submission_number,submitted_at)
            VALUES (?,?,?,1,1,?)
            """,id,"Synthetic Helper "+id,status,submittedAt);
        return id;
    }
    JsonNode own()throws Exception{return body(mvc.perform(get(BASE).header("Authorization",helper)).andExpect(status().isOk()));}
    JsonNode submit(long version)throws Exception{return body(mvc.perform(post(BASE+"/submissions").header("Authorization",helper).contentType(MediaType.APPLICATION_JSON).content("{\"expected_version\":"+version+"}")).andExpect(status().isOk()));}
    JsonNode start(JsonNode app)throws Exception{return body(mvc.perform(post("/api/v1/admin/helpers/"+helperId+"/kyc/review").header("Authorization",admin).contentType(MediaType.APPLICATION_JSON)
        .content("{\"expected_version\":"+app.path("version").asLong()+",\"submission_number\":"+app.path("submission_number").asInt()+"}")).andExpect(status().isOk()));}
    ObjectNode decision(JsonNode app,String result,long rejected){
        ObjectNode root=json.createObjectNode().put("expected_version",app.path("version").asLong()).put("submission_number",app.path("submission_number").asInt()).put("decision",result).put("remarks","Synthetic review result");
        var array=root.putArray("document_decisions");
        app.path("documents").forEach(d->{long id=d.path("document_id").asLong();array.addObject().put("document_id",id).put("status",id==rejected?"REJECTED":"APPROVED").put("reason",id==rejected?"Synthetic image unclear":"");});
        root.putArray("correction_fields");return root;
    }
    JsonNode body(ResultActions result)throws Exception{return json.readTree(result.andReturn().getResponse().getContentAsByteArray());}
    String bearer(long id,String role,String aud,Instant expires){
        var claims=JwtClaimsSet.builder().issuer(issuer).audience(List.of(aud)).subject(Long.toString(id))
            .issuedAt(Instant.now().minusSeconds(300)).expiresAt(expires).claim("token_type","access").claim("roles",List.of(role)).build();
        return "Bearer "+encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
    }
}
