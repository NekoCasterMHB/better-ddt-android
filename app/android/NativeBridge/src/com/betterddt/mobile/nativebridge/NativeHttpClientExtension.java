package com.betterddt.mobile.nativebridge;

import com.adobe.fre.FREContext;
import com.adobe.fre.FREExtension;

/**
 * NativeBridge ANE 入口：HTTP（Host 头伪装）+ SecureStore（M1）+ Toast/通知（M1）。
 * 与 AS3 只走 String 交换（docs/03 约定）。
 */
public class NativeHttpClientExtension implements FREExtension
{
    @Override
    public FREContext createContext(String extId)
    {
        return new NativeBridgeContext();
    }

    @Override
    public void dispose()
    {
    }

    @Override
    public void initialize()
    {
    }
}
