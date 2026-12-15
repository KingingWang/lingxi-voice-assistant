package com.iflytek.far.device;

import android.os.Bundle;

interface IEventListener {
    void onEvent(int event, String message, in Bundle extras);
}
