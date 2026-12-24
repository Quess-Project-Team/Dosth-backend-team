package com.dosth.backend.storage;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.config.KycStorageProperties;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.validation.KycUploadValidator;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
@Component
public class LocalKycDocumentStorage {
    private static final Pattern KEY=Pattern.compile("helpers/[1-9][0-9]*/(government-id-front|government-id-back|address-proof|selfie-with-id|profile-photo)/[a-f0-9]{32}\\.(jpg|png)");
    private final Path root;
    public LocalKycDocumentStorage(KycStorageProperties properties) {
        try {
            Path configured=Path.of(properties.getRoot()).toAbsolutePath().normalize();
            Path working=Path.of("").toAbsolutePath().normalize();
            if(configured.equals(configured.getRoot())||working.startsWith(configured)
                    ||configured.startsWith(working.resolve("src"))
                    ||configured.startsWith(working.resolve("target/classes"))
                    ||configured.startsWith(working.resolve("target/test-classes")))throw new IOException();
            for(Path part:configured)if(Set.of("static","public","webapp").contains(part.toString().toLowerCase(Locale.ROOT)))throw new IOException();
            createPrivateDirectories(configured);
            root=configured.toRealPath();
            if(!root.equals(configured)) throw new IOException();
            privatePermissions(root);
            createPrivateDirectories(root.resolve(".multipart"));
        }catch(Exception e){throw new IllegalStateException("Cannot initialize private KYC storage");}
    }
    public String newKey(long helperId,KycDocumentType type,String extension){
        if(helperId<=0||!Set.of("jpg","png").contains(extension))throw new IllegalArgumentException("Invalid document key");
        return "helpers/"+helperId+"/"+type.directory()+"/"+UUID.randomUUID().toString().replace("-","")+"."+extension;
    }
    public void write(String key,byte[] bytes){
        try {
            Path path=resolve(key);createPrivateDirectories(path.getParent());
            // CREATE_NEW prevents overwriting evidence; no user-controlled filenames are used.
            try(OutputStream output=Files.newOutputStream(path,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                privatePermissions(path);output.write(bytes);
            }
        }catch(Exception e){throw KycException.unavailable();}
    }
    public InputStream open(String key,long expectedBytes,String expectedHash){
        try {
            Path path=resolve(key);
            try(InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
                if(expectedBytes<1||expectedBytes>20L*1024*1024||Files.size(path)!=expectedBytes)throw new IOException();
                byte[] bytes=in.readNBytes((int)expectedBytes+1);
                if(bytes.length!=expectedBytes||!KycUploadValidator.hash(bytes).equals(expectedHash))throw new IOException();
                return new ByteArrayInputStream(bytes);
            }
        }catch(Exception e){throw KycException.unavailable();}
    }
    public boolean usable(String key,long bytes,String hash){
        try(InputStream ignored=open(key,bytes,hash)){return true;}catch(Exception e){return false;}
    }
    public void delete(String key){
        try {Files.deleteIfExists(resolve(key));}catch(Exception e){throw KycException.unavailable();}
    }
    private Path resolve(String key)throws IOException{
        if(key==null||!KEY.matcher(key).matches())throw new IOException();
        Path path=root.resolve(key).normalize();
        if(!path.startsWith(root))throw new IOException();
        Path p=root;
        for(Path part:root.relativize(path)){
            p=p.resolve(part);
            if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)
                    && (Files.isSymbolicLink(p)||!p.toRealPath().equals(p)))throw new IOException();
        }
        if(!root.toRealPath().equals(root))throw new IOException();
        return path;
    }
    private static void createPrivateDirectories(Path directory)throws IOException{
        if(Files.exists(directory,LinkOption.NOFOLLOW_LINKS)){
            if(Files.isSymbolicLink(directory)||!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS)
                    ||!directory.toRealPath().equals(directory))throw new IOException();
            return;
        }
        Path parent=directory.getParent();
        if(parent!=null)createPrivateDirectories(parent);
        try {Files.createDirectory(directory);}catch(FileAlreadyExistsException ignored){}
        if(!directory.toRealPath().equals(directory))throw new IOException();
        privatePermissions(directory);
    }
    private static void privatePermissions(Path path)throws IOException{
        var posix=Files.getFileAttributeView(path,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(posix!=null){
            Files.setPosixFilePermissions(path,PosixFilePermissions.fromString(Files.isDirectory(path)?"rwx------":"rw-------"));
            return;
        }
        var acl=Files.getFileAttributeView(path,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(acl==null)throw new IOException();
        var entry=AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(path))
            .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        acl.setAcl(List.of(entry));
    }
}
