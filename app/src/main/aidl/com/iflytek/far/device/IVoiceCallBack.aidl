package com.iflytek.far.device;

interface IVoiceCallBack {
    void onData(inout byte[] data, int length, int type);
}
