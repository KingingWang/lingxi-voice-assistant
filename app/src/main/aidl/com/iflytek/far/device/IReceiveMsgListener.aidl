package com.iflytek.far.device;

interface IReceiveMsgListener {
    void onReceive(byte sourceType, byte command, in byte[] data);
}
