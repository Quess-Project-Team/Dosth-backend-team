package com.dosth.backend.catalog;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockMultipartFile;

public final class CatalogImageFixtures {
    private CatalogImageFixtures(){}
    public static MockMultipartFile image(int color) {return image("png",2,2,color);}
    public static MockMultipartFile image(String format,int width,int height,int color) {
        try {
            var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
            for(int x=0;x<width;x++)for(int y=0;y<height;y++)image.setRGB(x,y,color);
            var bytes=new ByteArrayOutputStream();ImageIO.write(image,format,bytes);image.flush();
            return new MockMultipartFile("file","../../private-kyc."+format,"jpeg".equals(format)?"image/jpeg":"image/png",bytes.toByteArray());
        }catch(Exception e){throw new IllegalStateException(e);}
    }
}
