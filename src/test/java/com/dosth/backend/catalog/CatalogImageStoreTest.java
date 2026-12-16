package com.dosth.backend.catalog;

import com.dosth.backend.catalog.media.*;
import com.dosth.backend.config.KycStorageProperties;
import com.dosth.backend.common.exception.ApiException;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.*;

class CatalogImageStoreTest {
    @TempDir Path temp;
    private CatalogStorageProperties properties(){var p=new CatalogStorageProperties();p.setRoot(temp.resolve("catalog").toString());return p;}
    private CatalogImageStore store(CatalogStorageProperties p){var k=new KycStorageProperties();k.setRoot(temp.resolve("kyc").toString());return new CatalogImageStore(p,k);}
    @Test void pngAndJpegAreNormalizedAndImmutableKeysIgnoreClientFilenames() throws Exception {
        var s=store(properties());
        for(String format:new String[]{"png","jpeg"}){
            var normalized=s.normalize(CatalogImageFixtures.image(format,2,2,0x4488cc));
            assertThat(normalized.mediaType()).isEqualTo("image/png");
            try(var lease=s.lease()){
                var first=s.write(lease,CatalogImageStore.Kind.CATEGORY,normalized);var second=s.write(lease,CatalogImageStore.Kind.CATEGORY,normalized);
                assertThat(first.key()).matches("categories/[0-9a-f]{32}\\.png").isNotEqualTo(second.key());
                assertThat(s.read(lease,first.key(),first.sizeBytes(),first.sha256())).isEqualTo(normalized.bytes());
            }
        }
        assertThat(Files.exists(temp.resolve("private-kyc.png"))).isFalse();
    }
    @Test void spoofedMimeUnsupportedEmptyAndTruncatedImagesAreRejected(){
        var s=store(properties());
        assertThatThrownBy(()->s.normalize(new MockMultipartFile("file","fake.png","image/png",new byte[]{1,2,3})))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getStatus().value()).isEqualTo(415));
        assertThatThrownBy(()->s.normalize(new MockMultipartFile("file","fake.jpg","image/jpeg",CatalogImageFixtures.image(1).getBytes())))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getStatus().value()).isEqualTo(415));
        assertThatThrownBy(()->s.normalize(new MockMultipartFile("file",new byte[0]))).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->s.normalize(new MockMultipartFile("file","broken.png","image/png",new byte[]{(byte)137,80,78,71,13,10,26,10}))).isInstanceOf(ApiException.class);
    }
    @Test void byteDimensionAndPixelLimitsAreIndependent(){
        var p=properties();p.setMaxFileBytes(20);var limited=store(p);
        assertThatThrownBy(()->limited.normalize(CatalogImageFixtures.image(1))).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getStatus().value()).isEqualTo(413));
        var dims=properties();dims.setMaxWidth(1);var narrow=store(dims);
        assertThatThrownBy(()->narrow.normalize(CatalogImageFixtures.image(1))).isInstanceOf(ApiException.class);
        var pixels=properties();pixels.setMaxPixels(3);var small=store(pixels);
        assertThatThrownBy(()->small.normalize(CatalogImageFixtures.image(1))).isInstanceOf(ApiException.class);
    }
    @Test void traversalAndSymlinkFilesCannotExposePrivateContent() throws Exception {
        var s=store(properties());Path privateFile=temp.resolve("private.txt");Files.writeString(privateFile,"Synthetic private fixture");
        String key="categories/"+"a".repeat(32)+".png";Files.createSymbolicLink(temp.resolve("catalog").resolve(key),privateFile);
        try(var lease=s.lease()){
            assertThatThrownBy(()->s.read(lease,"../private.txt",1,"a".repeat(64))).isInstanceOf(ApiException.class);
            assertThatThrownBy(()->s.read(lease,key,Files.size(privateFile),"a".repeat(64))).isInstanceOf(ApiException.class);
        }
        assertThat(Files.readString(privateFile)).isEqualTo("Synthetic private fixture");
    }
    @Test void symlinkDirectoriesAndKycRootOverlapAreRejected() throws Exception {
        Files.createDirectories(temp.resolve("catalog"));Files.createDirectories(temp.resolve("outside"));
        Files.createSymbolicLink(temp.resolve("catalog/categories"),temp.resolve("outside"));
        assertThatThrownBy(()->store(properties())).isInstanceOf(ApiException.class);
        var p=properties();var k=new KycStorageProperties();k.setRoot(p.getRoot());
        assertThatThrownBy(()->new CatalogImageStore(p,k)).isInstanceOf(IllegalArgumentException.class);
    }
}
