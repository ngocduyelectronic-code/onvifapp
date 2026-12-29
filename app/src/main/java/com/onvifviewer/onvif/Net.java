package com.onvifviewer.onvif;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLEncoder;

/** Tiện ích xử lý URL, không phụ thuộc Android. */
public final class Net {
    private Net() {}

    /** Lấy host của URL http(s)/rtsp, null nếu không phân tích được. */
    public static String hostOf(String url) {
        try {
            String h = new URI(url).getHost();
            if (h != null) {
                return h;
            }
        } catch (Exception ignored) {
            // thử cách thủ công bên dưới
        }
        int s = url.indexOf("://");
        if (s < 0) return null;
        String rest = url.substring(s + 3);
        int slash = rest.indexOf('/');
        if (slash >= 0) rest = rest.substring(0, slash);
        int at = rest.lastIndexOf('@');
        if (at >= 0) rest = rest.substring(at + 1);
        if (rest.startsWith("[")) {
            int e = rest.indexOf(']');
            return e > 0 ? rest.substring(1, e) : null;
        }
        int colon = rest.indexOf(':');
        return colon >= 0 ? rest.substring(0, colon) : rest;
    }

    /** Thay host trong URL, giữ nguyên cổng và đường dẫn. */
    public static String replaceHost(String url, String newHost) {
        int s = url.indexOf("://");
        if (s < 0) return url;
        String scheme = url.substring(0, s + 3);
        String rest = url.substring(s + 3);
        int slash = rest.indexOf('/');
        String auth = slash >= 0 ? rest.substring(0, slash) : rest;
        String tail = slash >= 0 ? rest.substring(slash) : "";
        String userinfo = "";
        int at = auth.lastIndexOf('@');
        if (at >= 0) {
            userinfo = auth.substring(0, at + 1);
            auth = auth.substring(at + 1);
        }
        String port = "";
        if (!auth.startsWith("[")) {
            int colon = auth.indexOf(':');
            if (colon >= 0) port = auth.substring(colon);
        }
        return scheme + userinfo + newHost + port + tail;
    }

    /** Mã hóa phần user/password trong URL (khoảng trắng thành %20, không dùng dấu +). */
    public static String pct(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Chèn user:password vào URL RTSP nếu URL chưa có thông tin đăng nhập. */
    public static String withCredentials(String url, String user, String pass) {
        if (user == null || user.isEmpty()) return url;
        int s = url.indexOf("://");
        if (s < 0) return url;
        String rest = url.substring(s + 3);
        int slash = rest.indexOf('/');
        String auth = slash >= 0 ? rest.substring(0, slash) : rest;
        if (auth.indexOf('@') >= 0) return url;                 // đã có sẵn
        return url.substring(0, s + 3) + pct(user) + ":" + pct(pass == null ? "" : pass) + "@" + rest;
    }

    /** Bỏ mật khẩu khỏi URL để hiển thị. */
    public static String maskCredentials(String url) {
        int s = url.indexOf("://");
        if (s < 0) return url;
        String rest = url.substring(s + 3);
        int slash = rest.indexOf('/');
        String auth = slash >= 0 ? rest.substring(0, slash) : rest;
        int at = auth.lastIndexOf('@');
        if (at < 0) return url;
        String user = auth.substring(0, at);
        int colon = user.indexOf(':');
        if (colon >= 0) user = user.substring(0, colon) + ":****";
        return url.substring(0, s + 3) + user + rest.substring(at);
    }

    /** true nếu host là địa chỉ không dùng được từ máy khác (0.0.0.0, localhost...). */
    public static boolean isUnusableHost(String host) {
        return host == null || host.isEmpty() || host.equals("0.0.0.0") || host.equals("localhost")
                || host.startsWith("127.");
    }
}
