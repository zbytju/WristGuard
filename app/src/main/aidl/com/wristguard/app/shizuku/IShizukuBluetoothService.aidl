package com.wristguard.app.shizuku;

interface IShizukuBluetoothService {
    void destroy() = 16777114;
    String dumpBluetoothManager() = 1;
    String probeBluetoothInfo(String macAddress) = 2;
}
