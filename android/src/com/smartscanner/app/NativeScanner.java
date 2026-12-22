package com.smartscanner.app;

public final class NativeScanner {
    static {
        System.loadLibrary("smart_scanner_core");
    }

    private NativeScanner() {}

    public static native String nativeVersion();

    /**
     * Decode QR or 1D/2D barcode from raw Y plane of Camera2 YUV_420_888.
     * Returns "FORMAT\tPAYLOAD" or null if no code was detected.
     */
    public static native String nativeScanYuv(
            byte[] yData,
            int width,
            int height,
            int rowStride,
            int pixelStride,
            int rotationDeg
    );

    public static native String nativeBuildJsonPayload(String format, String payload, String source);

    /**
     * Broadcasts UDP discovery packet on LAN port 8788.
     * Returns "ip:port|hostname" or null on timeout.
     */
    public static native String nativeDiscoverPc(int timeoutMs);

    public static native String nativeDiscoverPcInSubnet(int timeoutMs, String localIp);

    public static native String nativePingPc(String host, int port);

    public static native String nativeSendScanWifi(
            String host,
            int port,
            String token,
            String format,
            String payload
    );

    public static native String nativeSendFileFd(
            String host,
            int port,
            String token,
            String filename,
            String idempotencyKey,
            int fd,
            long fileSize
    );
}
