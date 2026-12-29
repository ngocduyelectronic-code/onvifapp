package com.onvifviewer.onvif;

import com.onvifviewer.onvif.OnvifModels.*;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

public class SelfTest {
    static int fail = 0, pass = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("  OK   " + name); }
        else { fail++; System.out.println("  FAIL " + name + "  -> " + detail); }
    }

    static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try (InputStream in = c.getInputStream()) { return new String(in.readAllBytes(), "UTF-8"); }
    }

    public static void main(String[] a) throws Exception {
        int wsse = 18081, legacy = 18082, digest = 18083, basic = 18084, disc = 13702;
        String U = "admin", P = "p@ss:w0rd&<>";
        String dev = "http://127.0.0.1:" + wsse + "/onvif/device_service";

        System.out.println("[1] Vector chuẩn WS-Security UsernameToken");
        byte[] nonce = Base64.getDecoder().decode("LKqI6G/AikKCQrN0zqZFlg==");
        String d = SoapTransport.passwordDigest(nonce, "2010-09-16T07:50:45Z", "userpassword");
        check("digest khớp ví dụ trong đặc tả", "tuOSpGlFlIXsozq4HFNeeGeFLEI=".equals(d), d);

        System.out.println("[2] Tiện ích URL");
        check("hostOf", "10.0.0.5".equals(Net.hostOf("rtsp://u:p@10.0.0.5:554/a?x=1")), Net.hostOf("rtsp://u:p@10.0.0.5:554/a"));
        check("replaceHost giữ cổng+đường dẫn", "rtsp://192.168.1.9:554/live/1?x=1&y=2".equals(Net.replaceHost("rtsp://0.0.0.0:554/live/1?x=1&y=2", "192.168.1.9")), Net.replaceHost("rtsp://0.0.0.0:554/live/1?x=1&y=2", "192.168.1.9"));
        String wc = Net.withCredentials("rtsp://1.2.3.4:554/s", "ad min", "p@ss:w/rd#1 %");
        check("withCredentials mã hóa ký tự đặc biệt", "rtsp://ad%20min:p%40ss%3Aw%2Frd%231%20%25@1.2.3.4:554/s".equals(wc), wc);
        check("không chèn lại nếu đã có", Net.withCredentials("rtsp://a:b@h/x", "u", "p").equals("rtsp://a:b@h/x"), "");
        check("maskCredentials", Net.maskCredentials("rtsp://admin:secret@h:554/x").equals("rtsp://admin:****@h:554/x"), Net.maskCredentials("rtsp://admin:secret@h:554/x"));

        System.out.println("[3] WS-Discovery (unicast tới thiết bị giả lập, có gói rác)");
        List<DiscoveredDevice> found = WsDiscovery.probeUnicast(Arrays.asList("127.0.0.1"), disc, 1500);
        check("tìm thấy đúng 1 thiết bị", found.size() == 1, "size=" + found.size());
        if (found.size() == 1) {
            DiscoveredDevice x = found.get(0);
            check("tên giải mã %-escape (UTF-8)", "Cam Trước".equals(x.name), x.name);
            check("hardware/location", "TC-9000".equals(x.hardware) && x.location.endsWith("Hanoi"), x.hardware + "|" + x.location);
            check("bỏ IPv6, chọn XAddr IPv4", dev.equals(x.bestXAddr()), String.valueOf(x.bestXAddr()));
        }

        System.out.println("[4] Kết nối WS-Security khi đồng hồ thiết bị lệch +1 giờ");
        OnvifClient c = new OnvifClient(dev, U, P);
        c.connect();
        check("độ lệch giờ ≈ +3600s", Math.abs(c.getTimeOffsetMs() - 3_600_000L) < 5_000, "offset=" + c.getTimeOffsetMs());
        DeviceInfo info = c.getDeviceInfo();
        check("DeviceInformation", "TestCorp".equals(info.manufacturer) && "TC-9000".equals(info.model) && "1.2.3".equals(info.firmware) && "SN123".equals(info.serial), info.model);
        check("phát hiện Media2 + PTZ", c.hasMedia2() && c.hasPtzService(), "media2=" + c.hasMedia2());
        List<String> nets = c.getNetworkInterfaces();
        check("NetworkInterfaces", nets.size() == 1 && nets.get(0).contains("AA:BB:CC:00:11:22") && nets.get(0).contains("192.168.1.50/24"), nets.toString());

        System.out.println("[5] Hồ sơ Media2 (H.265) và URL luồng");
        List<MediaProfile> ps = c.getProfiles();
        check("2 hồ sơ", ps.size() == 2, "size=" + ps.size());
        MediaProfile main = ps.get(0), sub = ps.get(1);
        check("hồ sơ chính H265 2560x1440 20fps PTZ", main.encoding.equals("H265") && main.width == 2560 && main.height == 1440 && main.fps == 20 && main.hasPtz && main.media2, main.summary());
        check("hồ sơ phụ H264 640x360 không PTZ", sub.encoding.equals("H264") && sub.width == 640 && !sub.hasPtz, sub.summary());
        check("tên tiếng Việt", main.name.equals("Chính H265"), main.name);
        String uri = c.getStreamUri(main);
        check("URI 0.0.0.0 được thay bằng IP đã nhập", uri.equals("rtsp://127.0.0.1:554/stream/Main2"), uri);

        System.out.println("[6] PTZ");
        c.ptzContinuousMove(main.token, 0.5f, -0.25f, 0f);
        c.ptzStop(main.token);
        List<Preset> pr = c.getPresets(main.token);
        c.gotoPreset(main.token, "2");
        String tok = c.setPreset(main.token, "Vị trí <A>");
        check("GetPresets", pr.size() == 2 && pr.get(0).name.equals("Cổng") && pr.get(1).token.equals("2"), pr.toString());
        check("SetPreset trả token", "7".equals(tok), tok);
        String log = get("http://127.0.0.1:" + wsse + "/_log");
        check("ContinuousMove đúng vận tốc", log.contains("x=\\\"0.500\\\" y=\\\"-0.250\\\"") && log.contains("Zoom x=\\\"0.000\\\""), log.substring(0, Math.min(300, log.length())));
        check("Stop gửi PanTilt+Zoom", log.contains("<tptz:PanTilt>true</tptz:PanTilt><tptz:Zoom>true</tptz:Zoom>"), "");
        check("GotoPreset token 2", log.contains("<tptz:PresetToken>2</tptz:PresetToken>"), "");
        check("tên preset được escape XML", log.contains("&lt;A&gt;") && !log.contains("<A>"), "");

        System.out.println("[7] Xác thực lỗi");
        try { new OnvifClient(dev, U, "sai-mat-khau").connect(); check("sai mật khẩu phải ném lỗi", false, "không ném"); }
        catch (OnvifException e) { check("sai mật khẩu -> AUTH", e.kind == OnvifException.Kind.AUTH, e.kind + ": " + e.getMessage()); }
        try { OnvifClient nosync = new OnvifClient(dev, U, P); nosync.getDeviceInfo(); check("không đồng bộ giờ thì bị từ chối", false, "không ném"); }
        catch (OnvifException e) { check("không đồng bộ giờ -> AUTH (chứng minh cần sync)", e.kind == OnvifException.Kind.AUTH, e.kind + ""); }

        System.out.println("[8] Thiết bị cũ: không có GetServices, chỉ Media1, XAddr trỏ IP sai");
        OnvifClient old = new OnvifClient("http://127.0.0.1:" + legacy + "/onvif/device_service", U, P);
        old.setTimeoutMs(1500);
        old.connect();
        check("chỉ có Media1", !old.hasMedia2() && old.hasPtzService(), "media2=" + old.hasMedia2());
        List<MediaProfile> ops = old.getProfiles();           // phải tự thử lại bằng IP đã nhập
        check("Media1 H264 1920x1080 25fps PTZ (sau khi thử lại IP)", ops.size() == 1 && ops.get(0).encoding.equals("H264") && ops.get(0).width == 1920 && ops.get(0).hasPtz && !ops.get(0).media2, ops.toString());
        String ouri = old.getStreamUri(ops.get(0));
        check("URI Media1 giữ nguyên tham số &", ouri.equals("rtsp://127.0.0.1:554/live/Prof1?x=1&y=2"), ouri);

        System.out.println("[9] HTTP Digest và HTTP Basic");
        for (int[] pm : new int[][]{{digest}, {basic}}) {
            String label = pm[0] == digest ? "HTTP Digest" : "HTTP Basic";
            try {
                OnvifClient h = new OnvifClient("http://127.0.0.1:" + pm[0] + "/onvif/device_service", U, P);
                h.connect();
                check(label + " kết nối + lấy hồ sơ", h.getProfiles().size() == 2 && h.getDeviceInfo().model.equals("TC-9000"), "");
            } catch (OnvifException e) { check(label, false, e.kind + ": " + e.getMessage()); }
            try { new OnvifClient("http://127.0.0.1:" + pm[0] + "/onvif/device_service", U, "sai").connect(); check(label + " sai mật khẩu", false, "không ném"); }
            catch (OnvifException e) { check(label + " sai mật khẩu -> AUTH", e.kind == OnvifException.Kind.AUTH, e.kind + ""); }
        }

        System.out.println("[10] Bảo mật & lỗi mạng");
        try {
            new SoapTransport(U, P).call("http://127.0.0.1:" + wsse + "/onvif/evil", "x", "<a/>", false);
            check("DOCTYPE/XXE bị chặn", false, "không ném");
        } catch (OnvifException e) { check("DOCTYPE/XXE bị chặn (PARSE)", e.kind == OnvifException.Kind.PARSE && !String.valueOf(e.getMessage()).contains("root:"), e.kind + ""); }
        long t0 = System.currentTimeMillis();
        try { OnvifClient dead = new OnvifClient("http://127.0.0.1:1/onvif/device_service", U, P); dead.setTimeoutMs(2000); dead.connect(); check("host không tồn tại", false, "không ném"); }
        catch (OnvifException e) { check("cổng đóng -> NETWORK nhanh", e.kind == OnvifException.Kind.NETWORK && System.currentTimeMillis() - t0 < 4000, e.kind + " " + (System.currentTimeMillis() - t0) + "ms"); }

        System.out.println("\nKẾT QUẢ: " + pass + " đạt, " + fail + " lỗi");
        System.exit(fail == 0 ? 0 : 1);
    }
}
