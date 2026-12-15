package com.iflytek.far.device;

import android.os.Bundle;
import com.iflytek.far.device.IEventListener;
import com.iflytek.far.device.IReceiveMsgListener;
import com.iflytek.far.device.IVADListener;
import com.iflytek.far.device.IVoiceCallBack;

interface IDeviceAccess {
    Bundle readDeviceEntities();
    String readDeviceEntity(String key);
    int getDenoisingMode();
    boolean changeDenoisingMode(int mode);
    void registerEventListener(IEventListener listener);
    void unRegisterEventListener(IEventListener listener);
    void startRecord(IVoiceCallBack callback);
    void stopRecord();
    Bundle exe(in Bundle params);
    void registerVadListener(int type, IVADListener listener);
    void releaseVadListener();
    int yk_Serial_SendData(byte sourceType, in byte[] data, int offset, int length);
    void registerReceiveListener(IReceiveMsgListener listener);
    void unregisterReceiveListener(IReceiveMsgListener listener);
}
