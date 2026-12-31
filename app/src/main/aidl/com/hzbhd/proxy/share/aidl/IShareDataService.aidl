package com.hzbhd.proxy.share.aidl;

import com.hzbhd.proxy.share.aidl.IShareIntCallback;
import com.hzbhd.proxy.share.aidl.IShareStringCallback;

// Binder interface of the head unit firmware. Package, names and method order are part of the
// wire format: transaction codes are assigned in order of declaration.
interface IShareDataService {
    int registerShareIntCallback(String key, IShareIntCallback callback);
    void unregisterShareIntCallback(String key, IShareIntCallback callback);
    int getInt(String key);
    void reportInt(String key, int value);
    String registerShareStringCallback(String key, IShareStringCallback callback);
    void unregisterShareStringCallback(String key, IShareStringCallback callback);
    String getString(String key);
    void reportString(String key, String value);
}
