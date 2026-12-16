package com.dosth.backend.catalog;

import com.dosth.backend.catalog.media.*;
import com.dosth.backend.config.KycStorageProperties;

/** Child process fixture: terminate after durable bytes, before any database reference or lease close. */
public final class CatalogCrashWriter {
    public static void main(String[] args) {
        var p=new CatalogStorageProperties();p.setRoot(args[0]);var k=new KycStorageProperties();k.setRoot(args[1]);
        var store=new CatalogImageStore(p,k);var lease=store.lease();
        var blob=store.write(lease,CatalogImageStore.Kind.CATEGORY,store.normalize(CatalogImageFixtures.image(0x334455)));
        System.out.println(blob.key());System.out.flush();Runtime.getRuntime().halt(0);
    }
}
