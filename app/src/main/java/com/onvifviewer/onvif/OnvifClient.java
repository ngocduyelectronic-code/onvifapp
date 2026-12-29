package com.onvifviewer.onvif;

import com.onvifviewer.onvif.OnvifModels.DeviceInfo;
import com.onvifviewer.onvif.OnvifModels.MediaProfile;
import com.onvifviewer.onvif.OnvifModels.Preset;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Máy khách ONVIF: tìm dịch vụ, đọc thông tin thiết bị, hồ sơ media (Media1/Media2), URL luồng RTSP, PTZ.
 * Các hàm đều chặn (blocking) và phải được gọi từ luồng nền.
 */
public class OnvifClient {

    static final String NS_DEVICE = "http://www.onvif.org/ver10/device/wsdl";
    static final String NS_MEDIA = "http://www.onvif.org/ver10/media/wsdl";
    static final String NS_MEDIA2 = "http://www.onvif.org/ver20/media/wsdl";
    static final String NS_PTZ = "http://www.onvif.org/ver20/ptz/wsdl";
    static final String NS_SCHEMA = "http://www.onvif.org/ver10/schema";

    private final String deviceUrl;
    private final String baseHost;
    private final SoapTransport http;

    private String mediaUrl, media2Url, ptzUrl;
    private long timeOffsetMs;
    private boolean connected;

    public OnvifClient(String deviceServiceUrl, String user, String password) {
        this.deviceUrl = deviceServiceUrl;
        this.baseHost = Net.hostOf(deviceServiceUrl);
        this.http = new SoapTransport(user, password);
    }

    public String getDeviceUrl() { return deviceUrl; }
    public String getMediaUrl() { return media2Url != null ? media2Url : mediaUrl; }
    public boolean hasMedia2() { return media2Url != null; }
    public boolean hasPtzService() { return ptzUrl != null; }
    public long getTimeOffsetMs() { return timeOffsetMs; }
    public String getHost() { return baseHost; }
    public void setTimeoutMs(int ms) { http.timeoutMs = ms; }

    // ------------------------------------------------------------------ kết nối

    /** Đồng bộ giờ với thiết bị rồi dò các dịch vụ. Ném AUTH nếu sai mật khẩu. */
    public void connect() throws OnvifException {
        syncTime();
        discoverServices();
        // Gọi thử một lệnh cần xác thực để báo lỗi sai mật khẩu ngay.
        getDeviceInfo();
        connected = true;
    }

    public boolean isConnected() { return connected; }

    /** GetSystemDateAndTime không cần xác thực; dùng để tính độ lệch giờ cho WS-Security. */
    public void syncTime() throws OnvifException {
        long before = System.currentTimeMillis();
        Element r = http.call(deviceUrl, NS_DEVICE + "/GetSystemDateAndTime",
                "<tds:GetSystemDateAndTime xmlns:tds=\"" + NS_DEVICE + "\"/>", false);
        Element utc = XmlUtil.first(r, "UTCDateTime");
        if (utc == null) {
            timeOffsetMs = 0;
            http.timeOffsetMs = 0;
            return;
        }
        Element d = XmlUtil.first(utc, "Date"), t = XmlUtil.first(utc, "Time");
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        cal.clear();
        cal.set(XmlUtil.toInt(XmlUtil.firstText(d, "Year"), 1970),
                XmlUtil.toInt(XmlUtil.firstText(d, "Month"), 1) - 1,
                XmlUtil.toInt(XmlUtil.firstText(d, "Day"), 1),
                XmlUtil.toInt(XmlUtil.firstText(t, "Hour"), 0),
                XmlUtil.toInt(XmlUtil.firstText(t, "Minute"), 0),
                XmlUtil.toInt(XmlUtil.firstText(t, "Second"), 0));
        long deviceNow = cal.getTimeInMillis();
        long mid = (before + System.currentTimeMillis()) / 2;     // bù độ trễ mạng một nửa
        timeOffsetMs = deviceNow - mid;
        http.timeOffsetMs = timeOffsetMs;
    }

    private void discoverServices() throws OnvifException {
        mediaUrl = media2Url = ptzUrl = null;
        try {
            Element r = http.call(deviceUrl, NS_DEVICE + "/GetServices",
                    "<tds:GetServices xmlns:tds=\"" + NS_DEVICE + "\"><tds:IncludeCapability>false</tds:IncludeCapability></tds:GetServices>", true);
            for (Element s : XmlUtil.all(r, "Service")) {
                String ns = XmlUtil.childText(s, "Namespace");
                String x = XmlUtil.childText(s, "XAddr");
                if (x.isEmpty()) continue;
                if (ns.equals(NS_MEDIA)) mediaUrl = x;
                else if (ns.equals(NS_MEDIA2)) media2Url = x;
                else if (ns.equals(NS_PTZ)) ptzUrl = x;
            }
        } catch (OnvifException e) {
            if (e.kind == OnvifException.Kind.AUTH || e.kind == OnvifException.Kind.NETWORK) throw e;
            // thiết bị cũ không có GetServices: dùng GetCapabilities bên dưới
        }
        if (mediaUrl == null && media2Url == null) {
            Element r = http.call(deviceUrl, NS_DEVICE + "/GetCapabilities",
                    "<tds:GetCapabilities xmlns:tds=\"" + NS_DEVICE + "\"><tds:Category>All</tds:Category></tds:GetCapabilities>", true);
            Element caps = XmlUtil.first(r, "Capabilities");
            mediaUrl = XmlUtil.firstText(XmlUtil.first(caps, "Media"), "XAddr");
            String p = XmlUtil.firstText(XmlUtil.first(caps, "PTZ"), "XAddr");
            ptzUrl = p.isEmpty() ? null : p;
            if (mediaUrl != null && mediaUrl.isEmpty()) mediaUrl = null;
        }
        if (mediaUrl == null && media2Url == null) {
            throw new OnvifException(OnvifException.Kind.UNSUPPORTED, "Thiết bị không có dịch vụ Media");
        }
    }

    /** Gọi dịch vụ; nếu XAddr trỏ IP khác IP đã nhập mà không tới được thì thử lại bằng IP đã nhập. */
    private Element invoke(String url, String action, String body) throws OnvifException {
        try {
            return http.call(url, action, body, true);
        } catch (OnvifException e) {
            String h = Net.hostOf(url);
            if (e.kind == OnvifException.Kind.NETWORK && baseHost != null && h != null && !h.equals(baseHost)) {
                return http.call(Net.replaceHost(url, baseHost), action, body, true);
            }
            throw e;
        }
    }

    // ------------------------------------------------------------------ thiết bị

    public DeviceInfo getDeviceInfo() throws OnvifException {
        Element r = http.call(deviceUrl, NS_DEVICE + "/GetDeviceInformation",
                "<tds:GetDeviceInformation xmlns:tds=\"" + NS_DEVICE + "\"/>", true);
        DeviceInfo i = new DeviceInfo();
        i.manufacturer = XmlUtil.firstText(r, "Manufacturer");
        i.model = XmlUtil.firstText(r, "Model");
        i.firmware = XmlUtil.firstText(r, "FirmwareVersion");
        i.serial = XmlUtil.firstText(r, "SerialNumber");
        i.hardwareId = XmlUtil.firstText(r, "HardwareId");
        return i;
    }

    /** Mô tả ngắn các giao diện mạng (tên, MAC, IP). */
    public List<String> getNetworkInterfaces() throws OnvifException {
        Element r = http.call(deviceUrl, NS_DEVICE + "/GetNetworkInterfaces",
                "<tds:GetNetworkInterfaces xmlns:tds=\"" + NS_DEVICE + "\"/>", true);
        List<String> out = new ArrayList<>();
        for (Element n : XmlUtil.all(r, "NetworkInterfaces")) {
            Element info = XmlUtil.first(n, "Info");
            String name = XmlUtil.firstText(info, "Name");
            String mac = XmlUtil.firstText(info, "HwAddress");
            Element v4 = XmlUtil.first(n, "IPv4");
            String ip = "", mode = "";
            if (v4 != null) {
                Element manual = XmlUtil.first(v4, "Manual");
                Element dhcp = XmlUtil.first(v4, "FromDHCP");
                Element use = manual != null ? manual : dhcp;
                ip = XmlUtil.firstText(use, "Address");
                String pl = XmlUtil.firstText(use, "PrefixLength");
                if (!ip.isEmpty() && !pl.isEmpty()) ip += "/" + pl;
                mode = dhcp != null && manual == null ? "DHCP" : "IP tĩnh";
            }
            out.add((name.isEmpty() ? "Giao diện" : name) + (mac.isEmpty() ? "" : " · " + mac)
                    + (ip.isEmpty() ? "" : " · " + ip) + (mode.isEmpty() ? "" : " · " + mode));
        }
        return out;
    }

    // ------------------------------------------------------------------ media

    public List<MediaProfile> getProfiles() throws OnvifException {
        if (media2Url != null) {
            try {
                return parseProfiles(invoke(media2Url, NS_MEDIA2 + "/GetProfiles",
                        "<tr2:GetProfiles xmlns:tr2=\"" + NS_MEDIA2 + "\"><tr2:Type>All</tr2:Type></tr2:GetProfiles>"), true);
            } catch (OnvifException e) {
                if (mediaUrl == null || e.kind == OnvifException.Kind.AUTH) throw e;
            }
        }
        return parseProfiles(invoke(mediaUrl, NS_MEDIA + "/GetProfiles",
                "<trt:GetProfiles xmlns:trt=\"" + NS_MEDIA + "\"/>"), false);
    }

    private List<MediaProfile> parseProfiles(Element resp, boolean media2) {
        List<MediaProfile> out = new ArrayList<>();
        Element body = XmlUtil.first(resp, "GetProfilesResponse");
        for (Element p : XmlUtil.children(body != null ? body : resp, "Profiles")) {
            MediaProfile m = new MediaProfile();
            m.media2 = media2;
            m.token = p.getAttribute("token");
            m.name = XmlUtil.childText(p, "Name");
            Element ve = XmlUtil.first(p, "VideoEncoderConfiguration");
            if (ve == null) ve = XmlUtil.first(p, "VideoEncoder");
            if (ve != null) {
                m.encoding = XmlUtil.firstText(ve, "Encoding");
                Element res = XmlUtil.first(ve, "Resolution");
                m.width = XmlUtil.toInt(XmlUtil.firstText(res, "Width"), 0);
                m.height = XmlUtil.toInt(XmlUtil.firstText(res, "Height"), 0);
                Element rc = XmlUtil.first(ve, "RateControl");
                m.fps = XmlUtil.toInt(XmlUtil.firstText(rc, "FrameRateLimit"), 0);
                m.bitrateKbps = XmlUtil.toInt(XmlUtil.firstText(rc, "BitrateLimit"), 0);
            }
            m.hasPtz = XmlUtil.first(p, "PTZConfiguration") != null
                    || (media2 && XmlUtil.first(p, "PTZ") != null);
            if (!m.token.isEmpty()) out.add(m);
        }
        return out;
    }

    /** Lấy URL RTSP (chưa kèm tài khoản) của một hồ sơ. */
    public String getStreamUri(MediaProfile p) throws OnvifException {
        Element r;
        if (p.media2 && media2Url != null) {
            r = invoke(media2Url, NS_MEDIA2 + "/GetStreamUri",
                    "<tr2:GetStreamUri xmlns:tr2=\"" + NS_MEDIA2 + "\"><tr2:Protocol>RTSP</tr2:Protocol>"
                            + "<tr2:ProfileToken>" + XmlUtil.esc(p.token) + "</tr2:ProfileToken></tr2:GetStreamUri>");
        } else {
            r = invoke(mediaUrl, NS_MEDIA + "/GetStreamUri",
                    "<trt:GetStreamUri xmlns:trt=\"" + NS_MEDIA + "\" xmlns:tt=\"" + NS_SCHEMA + "\">"
                            + "<trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup>"
                            + "<trt:ProfileToken>" + XmlUtil.esc(p.token) + "</trt:ProfileToken></trt:GetStreamUri>");
        }
        String uri = XmlUtil.firstText(r, "Uri");
        if (uri.isEmpty()) {
            throw new OnvifException(OnvifException.Kind.PARSE, "Thiết bị không trả về địa chỉ luồng");
        }
        // Một số camera trả IP nội bộ/0.0.0.0: dùng IP đã nhập để kết nối.
        String h = Net.hostOf(uri);
        if (Net.isUnusableHost(h) && baseHost != null) uri = Net.replaceHost(uri, baseHost);
        return uri;
    }

    // ------------------------------------------------------------------ PTZ

    private String requirePtz() throws OnvifException {
        if (ptzUrl == null) {
            throw new OnvifException(OnvifException.Kind.UNSUPPORTED, "Thiết bị không có dịch vụ PTZ");
        }
        return ptzUrl;
    }

    private static String f(float v) {
        return String.format(Locale.US, "%.3f", Math.max(-1f, Math.min(1f, v)));
    }

    /** Vận tốc từ -1 đến 1 theo từng trục; chạy cho tới khi gọi ptzStop. */
    public void ptzContinuousMove(String profileToken, float pan, float tilt, float zoom) throws OnvifException {
        invoke(requirePtz(), NS_PTZ + "/ContinuousMove",
                "<tptz:ContinuousMove xmlns:tptz=\"" + NS_PTZ + "\" xmlns:tt=\"" + NS_SCHEMA + "\">"
                        + "<tptz:ProfileToken>" + XmlUtil.esc(profileToken) + "</tptz:ProfileToken>"
                        + "<tptz:Velocity><tt:PanTilt x=\"" + f(pan) + "\" y=\"" + f(tilt) + "\"/>"
                        + "<tt:Zoom x=\"" + f(zoom) + "\"/></tptz:Velocity></tptz:ContinuousMove>");
    }

    public void ptzStop(String profileToken) throws OnvifException {
        invoke(requirePtz(), NS_PTZ + "/Stop",
                "<tptz:Stop xmlns:tptz=\"" + NS_PTZ + "\"><tptz:ProfileToken>" + XmlUtil.esc(profileToken)
                        + "</tptz:ProfileToken><tptz:PanTilt>true</tptz:PanTilt><tptz:Zoom>true</tptz:Zoom></tptz:Stop>");
    }

    public List<Preset> getPresets(String profileToken) throws OnvifException {
        Element r = invoke(requirePtz(), NS_PTZ + "/GetPresets",
                "<tptz:GetPresets xmlns:tptz=\"" + NS_PTZ + "\"><tptz:ProfileToken>" + XmlUtil.esc(profileToken)
                        + "</tptz:ProfileToken></tptz:GetPresets>");
        List<Preset> out = new ArrayList<>();
        for (Element e : XmlUtil.all(r, "Preset")) {
            Preset p = new Preset();
            p.token = e.getAttribute("token");
            p.name = XmlUtil.childText(e, "Name");
            if (!p.token.isEmpty()) out.add(p);
        }
        return out;
    }

    public void gotoPreset(String profileToken, String presetToken) throws OnvifException {
        invoke(requirePtz(), NS_PTZ + "/GotoPreset",
                "<tptz:GotoPreset xmlns:tptz=\"" + NS_PTZ + "\"><tptz:ProfileToken>" + XmlUtil.esc(profileToken)
                        + "</tptz:ProfileToken><tptz:PresetToken>" + XmlUtil.esc(presetToken)
                        + "</tptz:PresetToken></tptz:GotoPreset>");
    }

    /** Lưu vị trí hiện tại thành preset mới, trả về token của preset. */
    public String setPreset(String profileToken, String name) throws OnvifException {
        Element r = invoke(requirePtz(), NS_PTZ + "/SetPreset",
                "<tptz:SetPreset xmlns:tptz=\"" + NS_PTZ + "\"><tptz:ProfileToken>" + XmlUtil.esc(profileToken)
                        + "</tptz:ProfileToken><tptz:PresetName>" + XmlUtil.esc(name) + "</tptz:PresetName></tptz:SetPreset>");
        return XmlUtil.firstText(r, "PresetToken");
    }
}
