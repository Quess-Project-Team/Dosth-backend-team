package com.dosth.backend.helpermobile;

import java.nio.file.Path;
import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Shared isolated database and service properties for current helper workflow tests. */
final class HelperWorkflowTestMigrations {
    static final String PAYMENT_COMMIT="0d143e1a994fcbaf7ec6ff08cff9bd55bf15dcef";
    static final String SCHEMA="helper_wf_"+UUID.randomUUID().toString().replace("-","");

    /** Uses the canonical migration classpath for tests that exercise current application behavior. */
    static void configureCurrent(DynamicPropertyRegistry registry,String schema){
        configureCurrent(registry,schema,Path.of("target",schema,"storage"));
    }

    static void configureCurrent(DynamicPropertyRegistry registry,String schema,Path storageRoot){
        try{register(registry,testUrl(),schema,"classpath:db/migration",storageRoot);}
        catch(Exception e){throw new IllegalStateException("Cannot configure current isolated migration sequence",e);}
    }

    private static String testUrl(){
        String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"))
            throw new IllegalStateException("Dedicated test database required");
        return url;
    }

    private static void register(DynamicPropertyRegistry registry,String url,String schema,String locations,Path storageRoot){
        registry.add("spring.datasource.url",()->url+"?currentSchema="+schema+",public");
        registry.add("spring.flyway.schemas",()->schema);
        registry.add("spring.flyway.default-schema",()->schema);
        registry.add("spring.flyway.init-sqls",()->java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        registry.add("spring.flyway.locations",()->locations);
        registry.add("spring.data.redis.database",()->15);
        registry.add("helper.mobile.redis-key-prefix",()->"dosth:helper-mobile:test:"+schema+":");
        registry.add("kyc.storage.root",()->storageRoot.toAbsolutePath().toString());
        registry.add("profile.storage.root",()->Path.of("target",schema,"profile-pictures").toAbsolutePath().toString());
        registry.add("helper.workflows.enabled",()->true);
        registry.add("helper.workflows.policy-approved",()->true);
        registry.add("helper.workflows.radius-meters",()->5000);
        registry.add("helper.workflows.radius-expansion",()->2);
        registry.add("helper.workflows.batch-size",()->10);
        registry.add("helper.workflows.max-attempts",()->3);
        registry.add("helper.workflows.offer-timeout",()->"60s");
        registry.add("helper.workflows.travel-buffer",()->"15m");
        registry.add("helper.workflows.scheduled-lead-time",()->"24h");
        registry.add("helper.workflows.overtime-timeout",()->"5m");
    }
}
