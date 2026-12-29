package com.onvifviewer.onvif;

import java.util.ArrayList;
import java.util.List;

/** Các lớp dữ liệu đơn giản dùng chung. */
public final class OnvifModels {
    private OnvifModels() {}

    public static final class DeviceInfo {
        public String manufacturer = "", model = "", firmware = "", serial = "", hardwareId = "";
    }

    public static final class MediaProfile {
        public String token = "", name = "";
        public String encoding = "";        // H264, H265, JPEG, MPEG4...
        public int width, height, fps, bitrateKbps;
        public boolean hasPtz;
        /** true nếu lấy từ dịch vụ Media2 (ver20); quyết định dịch vụ dùng cho GetStreamUri. */
        public boolean media2;

        public String summary() {
            StringBuilder sb = new StringBuilder(name.isEmpty() ? token : name);
            if (!encoding.isEmpty()) sb.append(" · ").append(encoding);
            if (width > 0 && height > 0) sb.append(" · ").append(width).append('×').append(height);
            if (fps > 0) sb.append(" · ").append(fps).append("fps");
            if (hasPtz) sb.append(" · PTZ");
            return sb.toString();
        }
    }

    public static final class Preset {
        public String token = "", name = "";
        @Override public String toString() { return name.isEmpty() ? token : name; }
    }

    public static final class DiscoveredDevice {
        public String name = "", hardware = "", location = "";
        /** IP nguồn của gói trả lời. */
        public String sourceIp = "";
        public String endpoint = "";
        public final List<String> xaddrs = new ArrayList<>();
        public final List<String> scopes = new ArrayList<>();

        /** Địa chỉ dịch vụ thiết bị ưu tiên: IPv4, trùng IP nguồn nếu có. */
        public String bestXAddr() {
            String fallback = null;
            for (String x : xaddrs) {
                String host = Net.hostOf(x);
                if (host == null || host.contains(":")) continue;      // bỏ IPv6
                if (host.equals(sourceIp)) return x;
                if (fallback == null) fallback = x;
            }
            return fallback;
        }

        public String title() {
            String t = !name.isEmpty() ? name : (!hardware.isEmpty() ? hardware : "Thiết bị ONVIF");
            return t;
        }
    }
}
