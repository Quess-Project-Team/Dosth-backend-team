package com.dosth.backend.validation;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.config.KycStorageProperties;
import java.io.*;
import java.security.*;
import java.util.*;
import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
@Component
public class KycUploadValidator {
    public record Upload(byte[] bytes,String mediaType,String extension,String originalFilename,String sha256) {
        @Override public String toString(){return "Upload[REDACTED]";}
    }
    private final KycStorageProperties properties;
    public KycUploadValidator(KycStorageProperties properties){this.properties=properties;}
    public Upload validate(MultipartFile file) {
        if(file==null||file.isEmpty()) throw KycException.invalid(Map.of("file","A nonempty image is required"));
        long limit=properties.getMaxFileBytes();
        if(limit<=0||limit>20L*1024*1024) throw new IllegalStateException("KYC byte limit must be between 1 and 20 MiB");
        if(file.getSize()>limit) throw new KycException(HttpStatus.PAYLOAD_TOO_LARGE,"Document exceeds configured size limit");
        byte[] source;
        try(InputStream input=file.getInputStream()) { source=input.readNBytes((int)limit+1); }
        catch(IOException e){throw KycException.unavailable();}
        if(source.length>limit) throw new KycException(HttpStatus.PAYLOAD_TOO_LARGE,"Document exceeds configured size limit");
        String format;
        if(source.length>=8 && Arrays.equals(Arrays.copyOf(source,8),new byte[]{(byte)137,80,78,71,13,10,26,10})) format="png";
        else if(source.length>=3 && (source[0]&255)==255 && (source[1]&255)==216 && (source[2]&255)==255) format="jpeg";
        else throw new KycException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"Only valid JPEG and PNG images are accepted");
        String media="image/"+format;
        if(!properties.getAllowedMediaTypes().contains(media)) throw new KycException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"Image format is not allowed");
        byte[] canonical;
        try(var input=new MemoryCacheImageInputStream(new ByteArrayInputStream(source))) {
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext()) throw new IOException();
            ImageReader reader=readers.next();
            try {
                reader.setInput(input,true,true);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<=0||height<=0||(long)width*height>properties.getMaxPixels())
                    throw KycException.invalid(Map.of("file","Image dimensions exceed configured limits"));
                var image=reader.read(0);
                if(image==null) throw new IOException();
                var out=new ByteArrayOutputStream();
                if(!ImageIO.write(image,format,out)) throw new IOException();
                canonical=out.toByteArray();
            } finally {reader.dispose();}
        } catch(KycException e){throw e;}
        catch(Exception e){throw KycException.invalid(Map.of("file","Image content cannot be decoded"));}
        if(canonical.length>limit) throw new KycException(HttpStatus.PAYLOAD_TOO_LARGE,"Normalized image exceeds configured size limit");
        String name=Optional.ofNullable(file.getOriginalFilename()).orElse("document");
        name=name.replace('\\','/');name=name.substring(name.lastIndexOf('/')+1).replaceAll("[^A-Za-z0-9._-]","_");
        if(name.isBlank()||name.equals(".")||name.equals(".."))name="document";
        name=name.substring(0,Math.min(name.length(),90));
        return new Upload(canonical,media,format.equals("jpeg")?"jpg":"png",name,hash(canonical));
    }
    public static String hash(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException("SHA-256 unavailable");}
    }
}
