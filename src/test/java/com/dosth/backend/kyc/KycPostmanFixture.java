package com.dosth.backend.kyc;
import com.dosth.backend.DosthBackendApplication;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.Instant;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.test.context.ContextConfiguration;
/** Explicit developer utility, excluded by normal Surefire class naming. No production auth route. */
@SpringBootTest(classes=DosthBackendApplication.class)
@ContextConfiguration(initializers=KycPostmanFixture.LocalOnly.class)
@EnabledIfSystemProperty(named="kyc.postman.fixture",matches="true")
public class KycPostmanFixture {
    public static class LocalOnly implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        public void initialize(ConfigurableApplicationContext context){
            String url=context.getEnvironment().getProperty("spring.datasource.url","");
            if(!url.matches("jdbc:postgresql://(localhost|127\\.0\\.0\\.1):5432/dosth(\\?.*)?")
                    ||Arrays.stream(context.getEnvironment().getActiveProfiles()).anyMatch(p->p.toLowerCase().contains("prod")))
                throw new IllegalStateException("Fixture export requires the local DOSTH database and a non-production profile");
        }
    }
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtEncoder encoder;
    @Value("${jwt.issuer}") String issuer;@Value("${jwt.audience}") String audience;
    @Test void export()throws Exception{
        long helper=KycFixtures.user(jdbc,"HELPER","ACTIVE"),admin=KycFixtures.user(jdbc,"ADMIN","ACTIVE");
        long category=jdbc.queryForObject("SELECT min(id) FROM categories WHERE active",Long.class);
        Path directory=Path.of("target","postman").toAbsolutePath();Files.createDirectories(directory);
        Path image=directory.resolve("synthetic-id.png");
        ImageIO.write(new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB),"png",image.toFile());
        ObjectNode environment=(ObjectNode)json.readTree(Path.of("docs","postman","DOSTH-KYC.local.postman_environment.json").toFile());
        Map<String,String> values=Map.of("helper_access_token",token(helper,"HELPER"),"admin_access_token",token(admin,"ADMIN"),
            "helper_id",Long.toString(helper),"admin_id",Long.toString(admin),"category_id",Long.toString(category),
            "synthetic_png",image.toString());
        for(JsonNode item:environment.withArray("values"))if(values.containsKey(item.path("key").asText()))
            ((ObjectNode)item).put("value",values.get(item.path("key").asText()));
        Path envFile=directory.resolve("DOSTH-KYC.local.postman_environment.json");json.writerWithDefaultPrettyPrinter().writeValue(envFile.toFile(),environment);
        var acl=Files.getFileAttributeView(envFile,AclFileAttributeView.class);
        if(acl!=null)acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(envFile)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        else Files.setPosixFilePermissions(envFile,PosixFilePermissions.fromString("rw-------"));
        ObjectNode collection=(ObjectNode)json.readTree(Path.of("docs","postman","DOSTH-Helper-KYC.postman_collection.json").toFile());
        setFiles(collection,image.toString());
        json.writerWithDefaultPrettyPrinter().writeValue(directory.resolve("DOSTH-Helper-KYC.local.postman_collection.json").toFile(),collection);
        // Do not print tokens, environment JSON, personal fields or request bodies.
    }
    private void setFiles(JsonNode node,String image){
        if(node.isObject()&&"file".equals(node.path("type").asText())&&"file".equals(node.path("key").asText()))((ObjectNode)node).put("src",image);
        node.elements().forEachRemaining(child->{if(child.isContainerNode())setFiles(child,image);});
    }
    private String token(long id,String role){
        var claims=JwtClaimsSet.builder().subject(Long.toString(id)).issuer(issuer).audience(List.of(audience))
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(900)).claim("token_type","access").claim("roles",List.of(role)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
    }
}
