package com.betterddt.mobile.nativebridge
{
    /**
     * ANE 的 AS3 侧占位类（SWC 内容）。
     * 实际调用方是主 SWF 里的 com.betterddt.mobile.protocol.NativeHttpClient，
     * 两者约定同一 extension id（见 extension.xml）。
     */
    public class NativeBridgeLib
    {
        public static const EXTENSION_ID:String = "com.betterddt.mobile.NativeBridge";
    }
}
