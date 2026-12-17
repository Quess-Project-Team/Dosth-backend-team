package com.dosth.backend.catalog.media;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.KycStorageProperties;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import javax.imageio.*;
import javax.imageio.stream.ImageInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** Immutable, normalized blobs. Secure directory handles prevent following attacker-controlled paths. */
@Component
public class CatalogImageStore {
    public enum Kind { CATEGORY("categories"), TASK("tasks"), BANNER("banners"); final String folder; Kind(String folder){this.folder=folder;} }
    public record Normalized(byte[] bytes,String mediaType,String sha256) {}
    public record Stored(String key,String mediaType,long sizeBytes,String sha256) {}
    private static final Map<Path,ReentrantLock> LOCKS=new ConcurrentHashMap<>();
    private final Path root;
    private final CatalogStorageProperties limits;
    private final ReentrantLock processLock;

    public CatalogImageStore(CatalogStorageProperties limits,KycStorageProperties kyc) {
        limits.validate();this.limits=limits;root=Path.of(limits.getRoot()).toAbsolutePath().normalize();
        Path privateRoot=Path.of(kyc.getRoot()).toAbsolutePath().normalize();
        if(root.startsWith(privateRoot)||privateRoot.startsWith(root)||root.getParent()==null)
            throw new IllegalArgumentException("Catalog and private KYC roots must be separate");
        processLock=LOCKS.computeIfAbsent(root,path->new ReentrantLock(true));
        try {
            rejectLinks(root);
            Files.createDirectories(root);rejectLinks(root);
            for(Kind kind:Kind.values()){Files.createDirectories(root.resolve(kind.folder));rejectLinks(root.resolve(kind.folder));}
        }catch(IOException e){throw unavailable();}
    }
    private static void rejectLinks(Path path) throws IOException {
        Path current=path.getRoot();
        for(Path segment:path){
            current=current.resolve(segment);
            if(Files.exists(current,LinkOption.NOFOLLOW_LINKS)){
                var attributes=Files.readAttributes(current,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(attributes.isSymbolicLink()||attributes.isOther())throw new IOException("Unsafe storage path");
            }
        }
    }
    @SuppressWarnings("unchecked") private SecureDirectoryStream<Path> openRoot() throws IOException {
        rejectLinks(root);
        DirectoryStream<Path> directory=Files.newDirectoryStream(root);
        if(directory instanceof SecureDirectoryStream<?> secure)return (SecureDirectoryStream<Path>)secure;
        directory.close();throw new IOException("Secure directory operations required");
    }
    public static ApiException unavailable(){return new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"CATALOG_STORAGE_UNAVAILABLE","Catalog image storage is temporarily unavailable");}
    public static ApiException notFound(){return new ApiException(HttpStatus.NOT_FOUND,"CATALOG_IMAGE_NOT_FOUND","Catalog image not found");}
    private static ApiException invalid(String message){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_CATALOG_IMAGE",message);}

    public Normalized normalize(MultipartFile file) {
        if(file==null||file.isEmpty())throw invalid("A nonempty image file is required");
        if(file.getSize()>limits.getMaxFileBytes())throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE,"UPLOAD_TOO_LARGE","Catalog image exceeds configured size limit");
        byte[] input;
        try(var stream=file.getInputStream()){input=stream.readNBytes(Math.toIntExact(limits.getMaxFileBytes()+1));}
        catch(IOException e){throw invalid("Image upload could not be read");}
        if(input.length>limits.getMaxFileBytes())throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE,"UPLOAD_TOO_LARGE","Catalog image exceeds configured size limit");
        boolean png=input.length>=8&&Arrays.equals(Arrays.copyOf(input,8),new byte[]{(byte)137,80,78,71,13,10,26,10});
        boolean jpeg=input.length>=3&&(input[0]&255)==255&&(input[1]&255)==216&&(input[2]&255)==255;
        String expected=png?"image/png":jpeg?"image/jpeg":null;
        if(expected==null||!expected.equalsIgnoreCase(Objects.toString(file.getContentType(),"")))
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"UNSUPPORTED_MEDIA_TYPE","Use a genuine PNG or JPEG image with matching Content-Type");
        try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(input))){
            var readers=ImageIO.getImageReaders(stream);
            if(!readers.hasNext())throw invalid("Image content is invalid");
            var reader=readers.next();
            try {
                reader.setInput(stream,true,true);
                String format=reader.getFormatName();
                if((png&&!format.equalsIgnoreCase("png"))||(jpeg&&!Set.of("jpeg","jpg").contains(format.toLowerCase(Locale.ROOT))))throw invalid("Image signature does not match decoded format");
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<1||height<1||width>limits.getMaxWidth()||height>limits.getMaxHeight()||(long)width*height>limits.getMaxPixels())throw invalid("Image dimensions exceed configured limits");
                BufferedImage decoded=reader.read(0);
                if(decoded==null)throw invalid("Image content is invalid");
                BufferedImage clean=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
                var graphics=clean.createGraphics();try{graphics.drawImage(decoded,0,0,null);}finally{graphics.dispose();decoded.flush();}
                var bytes=new ByteArrayOutputStream();
                try { if(!ImageIO.write(clean,"png",bytes))throw invalid("Image cannot be normalized"); }
                finally {clean.flush();}
                byte[] normalized=bytes.toByteArray();
                if(normalized.length>limits.getMaxFileBytes())throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE,"UPLOAD_TOO_LARGE","Normalized catalog image exceeds configured size limit");
                return new Normalized(normalized,"image/png",sha(normalized));
            } finally {reader.dispose();}
        } catch(IOException|IllegalArgumentException e){throw invalid("Image decoding failed");}
    }
    private static String sha(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public final class Lease implements AutoCloseable {
        private final SecureDirectoryStream<Path> directory;private final FileChannel channel;private final FileLock lock;private final AtomicBoolean closed=new AtomicBoolean();
        private Lease(SecureDirectoryStream<Path> directory,FileChannel channel,FileLock lock){this.directory=directory;this.channel=channel;this.lock=lock;}
        SecureDirectoryStream<Path> directory(Kind kind) throws IOException {return directory.newDirectoryStream(Path.of(kind.folder),LinkOption.NOFOLLOW_LINKS);}
        @Override public void close(){
            if(!closed.compareAndSet(false,true))return;
            try {try{lock.release();}finally{try{channel.close();}finally{directory.close();}}}
            catch(IOException ignored){/* Closing the channel releases the OS lock; no private paths are logged. */}
            finally{processLock.unlock();}
        }
    }
    public Lease lease() {
        SecureDirectoryStream<Path> directory=null;FileChannel channel=null;boolean acquired=false;
        try {
            acquired=processLock.tryLock(3,TimeUnit.SECONDS);if(!acquired)throw unavailable();
            directory=openRoot();var raw=directory.newByteChannel(Path.of(".catalog.lock"),Set.of(StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS));
            if(!(raw instanceof FileChannel file)){raw.close();throw new IOException("File locks required");}channel=file;
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);FileLock lock;
            while((lock=channel.tryLock())==null){if(System.nanoTime()>=deadline)throw unavailable();Thread.sleep(20);}
            return new Lease(directory,channel,lock);
        } catch(IOException|InterruptedException|RuntimeException e){
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            try{if(channel!=null)channel.close();}catch(IOException ignored){}
            try{if(directory!=null)directory.close();}catch(IOException ignored){}
            if(acquired)processLock.unlock();throw unavailable();
        }
    }
    private record Key(Kind kind,Path name){}
    private Key key(String value) {
        if(value==null||!value.matches("(categories|tasks|banners)/[0-9a-f]{32}\\.png"))throw notFound();
        return new Key(value.startsWith("categories/")?Kind.CATEGORY:value.startsWith("tasks/")?Kind.TASK:Kind.BANNER,Path.of(value.substring(value.indexOf('/')+1)));
    }
    public Stored write(Lease lease,Kind kind,Normalized image) {
        String name=UUID.randomUUID().toString().replace("-","")+".png";
        try(var directory=lease.directory(kind);var channel=directory.newByteChannel(Path.of(name),Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){
            ByteBuffer bytes=ByteBuffer.wrap(image.bytes());while(bytes.hasRemaining())channel.write(bytes);
            if(channel instanceof FileChannel file)file.force(true);
            return new Stored(kind.folder+"/"+name,image.mediaType(),image.bytes().length,image.sha256());
        }catch(IOException e){throw unavailable();}
    }
    public byte[] read(Lease lease,String objectKey,long expectedSize,String expectedSha) {
        Key key=key(objectKey);
        if(expectedSize<1||expectedSize>limits.getMaxFileBytes())throw notFound();
        try(var directory=lease.directory(key.kind())){
            var attrs=directory.getFileAttributeView(key.name(),BasicFileAttributeView.class,LinkOption.NOFOLLOW_LINKS).readAttributes();
            if(!attrs.isRegularFile()||attrs.isSymbolicLink()||attrs.size()!=expectedSize)throw notFound();
            try(var channel=directory.newByteChannel(key.name(),Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));var stream=Channels.newInputStream(channel)){
                byte[] bytes=stream.readNBytes(Math.toIntExact(limits.getMaxFileBytes()+1));
                if(bytes.length!=expectedSize||!sha(bytes).equalsIgnoreCase(expectedSha))throw notFound();
                return bytes;
            }
        }catch(NoSuchFileException e){throw notFound();}catch(IOException e){throw unavailable();}
    }
    void delete(Lease lease,String objectKey) throws IOException {
        Key key=key(objectKey);try(var directory=lease.directory(key.kind())){directory.deleteFile(key.name());}
    }
    final class Scan implements AutoCloseable {
        final Kind kind;final SecureDirectoryStream<Path> parent,directory;final Iterator<Path> iterator;
        Scan(Kind kind) throws IOException {this.kind=kind;parent=openRoot();try{directory=parent.newDirectoryStream(Path.of(kind.folder),LinkOption.NOFOLLOW_LINKS);}catch(IOException e){parent.close();throw e;}iterator=directory.iterator();}
        @Override public void close() throws IOException {try{directory.close();}finally{parent.close();}}
    }
    Scan scan(Kind kind) throws IOException {return new Scan(kind);}
}
