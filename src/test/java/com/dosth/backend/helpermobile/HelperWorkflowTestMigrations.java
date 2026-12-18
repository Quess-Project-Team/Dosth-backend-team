package com.dosth.backend.helpermobile;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Exact PR blob, never a guessed/recreated V7 and never added to active application migrations. */
final class HelperWorkflowTestMigrations {
    static final String PAYMENT_COMMIT="0d143e1a994fcbaf7ec6ff08cff9bd55bf15dcef";
    static final String SCHEMA="helper_wf_"+UUID.randomUUID().toString().replace("-","");
    static void configure(DynamicPropertyRegistry registry){
        configure(registry,SCHEMA);
    }
    static void configure(DynamicPropertyRegistry registry,String schema){
        try{
            String url=System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
            if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+"))throw new IllegalStateException("Dedicated test database required");
            Path migrations=Files.createTempDirectory("dosth-helper-review-migrations-");
            try(var files=Files.list(Path.of("src/main/resources/db/migration"))){
                for(Path p:files.filter(p->p.getFileName().toString().matches("V[1-6]__.*\\.sql")).toList())Files.copy(p,migrations.resolve(p.getFileName()));
            }
            String filename="V7__create_payments_and_ledger_schema.sql";
            var process=new ProcessBuilder("git","show",PAYMENT_COMMIT+":src/main/resources/db/migration/"+filename).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] exact=process.getInputStream().readAllBytes();
            if(process.waitFor()!=0||exact.length==0)throw new IllegalStateException("Verified payment PR object is unavailable");
            Files.write(migrations.resolve(filename),exact);
            Files.copy(Path.of("src/main/resources/db/migration/V8__add_helper_mobile_workflows.sql"),migrations.resolve("V8__add_helper_mobile_workflows.sql"));
            registry.add("spring.datasource.url",()->url+"?currentSchema="+schema+",public");
            registry.add("spring.flyway.schemas",()->schema);
            registry.add("spring.flyway.default-schema",()->schema);
            registry.add("spring.flyway.init-sqls",()->java.util.List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
            registry.add("spring.flyway.locations",()->"filesystem:"+migrations.toAbsolutePath().toString().replace('\\','/'));
            registry.add("spring.data.redis.database",()->15);
            registry.add("helper.mobile.redis-key-prefix",()->"dosth:helper-mobile:test:"+schema+":");
            registry.add("kyc.storage.root",()->Path.of("target",schema,"storage").toAbsolutePath().toString());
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
        }catch(Exception e){throw new IllegalStateException("Cannot prepare exact isolated V1-V8 compatibility sequence",e);}
    }
}
