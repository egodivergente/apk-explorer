package com.egodivergente.apkexplorer;
import android.os.ParcelFileDescriptor;
interface IExplorer {
    void destroy() = 16777114;
    String start(String packageName, int maxScreens) = 0;
    String status() = 1;
    void stop() = 2;
    ParcelFileDescriptor exportZip() = 3;
    String replay(String plan) = 4;
    String resume(String packageName, int maxScreens) = 5;
    String resumable() = 6;
    String startObserve(String packageName) = 7;
    String capture() = 8;
    String statusData() = 9;
    void language(String tag) = 10;
    boolean clear() = 11;
    boolean forget(String packageName, String mode, boolean latest) = 12;
    String captureLong() = 13;
    void endLong() = 14;
    String watch() = 15;
    ParcelFileDescriptor receiveVideo(String about) = 16;
    String videoResult() = 17;
    String capabilities(String packageName) = 18;
    String startAudit(String request) = 19;
    String recoverable() = 20;
    String recover(String packageName, long started) = 21;
    void kept(String packageName, long started) = 22;
}
