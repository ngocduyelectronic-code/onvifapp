package com.onvifviewer.app;

import com.onvifviewer.onvif.OnvifClient;

/** Phiên kết nối hiện tại, giữ trong bộ nhớ (mật khẩu không bao giờ ghi ra đĩa hoặc đặt trong Intent). */
final class AppSession {
    private AppSession() {}

    static volatile OnvifClient client;
    static volatile String user = "";
    static volatile String password = "";
    static volatile String deviceName = "";

    static void set(OnvifClient c, String u, String p, String name) {
        client = c;
        user = u;
        password = p;
        deviceName = name;
    }

    static void clear() {
        client = null;
        user = "";
        password = "";
        deviceName = "";
    }
}
