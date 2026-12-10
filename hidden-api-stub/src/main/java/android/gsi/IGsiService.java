package android.gsi;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import java.util.List;

public interface IGsiService extends IInterface {
    int INSTALL_OK = 0;
    int INSTALL_ERROR_GENERIC = 1;
    int INSTALL_ERROR_NO_SPACE = 2;
    int INSTALL_ERROR_FILE_SYSTEM_CLUTTERED = 3;

    int openInstall(String installDir);
    int closeInstall();
    int createPartition(String name, long size, boolean readOnly);
    int closePartition();
    boolean setGsiAshmem(ParcelFileDescriptor stream, long size);
    boolean commitGsiChunkFromAshmem(long bytes);
    boolean cancelGsiInstall();
    int enableGsi(boolean oneShot, String dsuSlot);
    boolean disableGsi();
    boolean removeGsi();
    boolean isGsiEnabled();
    boolean isGsiInstalled();
    boolean isGsiRunning();
    boolean isGsiInstallInProgress();
    String getActiveDsuSlot();
    List<String> getInstalledDsuSlots();
    String getInstalledGsiImageDir();
    int zeroPartition(String name);
    IImageService openImageService(String prefix);

    abstract class Stub extends Binder implements IGsiService {
        public static IGsiService asInterface(IBinder obj) {
            throw new UnsupportedOperationException();
        }
    }
}
