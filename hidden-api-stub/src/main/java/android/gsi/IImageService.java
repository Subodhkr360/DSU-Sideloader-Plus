package android.gsi;

import android.os.IInterface;
import java.util.List;

public interface IImageService extends IInterface {
    int CREATE_IMAGE_DEFAULT = 0;
    int CREATE_IMAGE_READONLY = 1;
    int CREATE_IMAGE_ZERO_FILL = 2;

    void createBackingImage(String name, long size, int flags, IProgressCallback onProgress);
    void deleteBackingImage(String name);
    void mapImageDevice(String name, int timeoutMs, MappedImage mapping);
    void unmapImageDevice(String name);
    boolean backingImageExists(String name);
    boolean isImageMapped(String name);
    List<String> getAllBackingImages();
    String getMappedImageDevice(String name);
    void zeroFillNewImage(String name, long bytes);
}
