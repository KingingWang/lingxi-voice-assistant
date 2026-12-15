package com.iflytek.far.device;

interface IVADListener {
    void onVadStart(String id);
    void onData(String id, inout byte[] data, int length, int type);
    void onVadEnd(String id);
}
