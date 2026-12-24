package com.dosth.backend.kyc;
import com.dosth.backend.config.KycStorageProperties;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import com.dosth.backend.entity.KycDocumentType;
import java.nio.file.*;
import java.io.*;
import java.awt.image.BufferedImage;
import java.util.Comparator;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.*;
class LocalKycDocumentStorageTest {
    @TempDir Path temp;
    Path storageTemp;
    KycStorageProperties properties;
    LocalKycDocumentStorage storage;
    @BeforeEach void setup()throws Exception{
        storageTemp=Files.createTempDirectory(Path.of(System.getProperty("user.dir"),"target"),"kyc-storage-test-");
        properties=new KycStorageProperties();
        properties.setRoot(storageTemp.resolve("kyc").toString());
        storage=new LocalKycDocumentStorage(properties);
    }
    @AfterEach void cleanup()throws Exception{
        if(storageTemp!=null&&Files.exists(storageTemp)){
            try(var paths=Files.walk(storageTemp)){
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
    @Test void writesValidImageAndVerifiesIntegrity()throws Exception{
        var image=new KycUploadValidator(properties).validate(image());
        String key=storage.newKey(1,KycDocumentType.GOVERNMENT_ID_FRONT,image.extension());
        storage.write(key,image.bytes());
        assertThat(storage.open(key,image.bytes().length,image.sha256()).readAllBytes()).isEqualTo(image.bytes());
        assertThat(storage.usable(key,image.bytes().length,"invalid")).isFalse();
        storage.delete(key);
        assertThat(storage.usable(key,image.bytes().length,image.sha256())).isFalse();
    }
    @Test void storesDedicatedProfilePhotoInPrivateKycNamespace()throws Exception{
        var image=new KycUploadValidator(properties).validate(image());
        String key=storage.newKey(2,KycDocumentType.PROFILE_PHOTO,image.extension());
        assertThat(key).startsWith("helpers/2/profile-photo/");
        storage.write(key,image.bytes());
        assertThat(storage.open(key,image.bytes().length,image.sha256()).readAllBytes()).isEqualTo(image.bytes());
    }
    @Test void rejectsSpoofedContent(){assertThatThrownBy(()->new KycUploadValidator(properties).validate(new MockMultipartFile("file","id.jpg","image/jpeg","fake".getBytes()))).hasMessageContaining("JPEG");}
    @Test void rejectsOversizedAndEmptyFiles(){
        properties.setMaxFileBytes(10);
        assertThatThrownBy(()->new KycUploadValidator(properties).validate(image())).hasMessageContaining("size");
        assertThatThrownBy(()->new KycUploadValidator(properties).validate(new MockMultipartFile("file",new byte[0]))).hasMessageContaining("validation");
    }
    @Test void rejectsExcessiveDimensions(){
        properties.setMaxPixels(1);
        assertThatThrownBy(()->new KycUploadValidator(properties).validate(image())).hasMessageContaining("validation");
    }
    @Test void refusesTraversalDriveAndUserPaths(){
        for(String key:new String[]{"../secret","C:/secret","helpers/1/../../secret","//server/share","helpers/1/address-proof/a.png:stream"}){
            assertThatThrownBy(()->storage.write(key,new byte[]{1})).hasMessageNotContaining(temp.toString());
        }
    }
    @Test void refusesPublicAndRepositoryRoots(){
        properties.setRoot(temp.resolve("public/kyc").toString());
        assertThatThrownBy(()->new LocalKycDocumentStorage(properties)).isInstanceOf(IllegalStateException.class);
        properties.setRoot(Path.of("").toAbsolutePath().toString());
        assertThatThrownBy(()->new LocalKycDocumentStorage(properties)).isInstanceOf(IllegalStateException.class);
    }
    @Test void doesNotOverwriteExistingEvidence(){
        String key=storage.newKey(1,KycDocumentType.ADDRESS_PROOF,"png");storage.write(key,new byte[]{1});
        assertThatThrownBy(()->storage.write(key,new byte[]{2})).hasMessageContaining("unavailable");
    }
    public static MockMultipartFile image(){
        try{
            var out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(8,8,BufferedImage.TYPE_INT_RGB),"png",out);
            return new MockMultipartFile("file","../../synthetic-id.png","image/png",out.toByteArray());
        }catch(IOException e){throw new AssertionError(e);}
    }
}
