package com.onvifviewer.onvif;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gửi yêu cầu SOAP 1.2 tới thiết bị ONVIF.
 * Xác thực theo thứ tự: WS-Security UsernameToken (PasswordDigest, dùng giờ của thiết bị như ODM),
 * nếu thiết bị trả 401 thì chuyển sang HTTP Digest hoặc HTTP Basic theo thử thách của thiết bị.
 */
final class SoapTransport {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String user;
    private final String pass;
    volatile long timeOffsetMs = 0;
    int timeoutMs = 8000;

    SoapTransport(String user, String pass) {
        this.user = user == null ? "" : user;
        this.pass = pass == null ? "" : pass;
    }

    boolean hasCredentials() {
        return !user.isEmpty();
    }

    /**
     * @param secure true: gắn WS-Security (và dùng HTTP auth khi bị thử thách).
     * @return phần tử gốc (Envelope) của phản hồi.
     */
    Element call(String url, String action, String bodyXml, boolean secure) throws OnvifException {
        boolean wsse = secure && hasCredentials();
        byte[] first = envelope(bodyXml, wsse).getBytes(UTF8);
        Response r = post(url, action, first, null);

        if (r.code == 401 && hasCredentials()) {
            String authz = httpAuthorization(r, url);
            if (authz != null) {
                // Thiết bị đòi HTTP auth: gửi lại; tạo lại envelope để nonce/created mới.
                r = post(url, action, envelope(bodyXml, wsse).getBytes(UTF8), authz);
            }
        }

        Element root = null;
        if (r.body.length > 0) {
            try {
                Document d = XmlUtil.parse(r.body);
                root = d.getDocumentElement();
            } catch (OnvifException e) {
                if (r.code >= 200 && r.code < 300) throw e;
            }
        }
        if (root != null) {
            Element fault = XmlUtil.first(root, "Fault");
            if (fault != null) throw faultToException(fault, r.code);
        }
        if (r.code == 401 || r.code == 403) {
            throw new OnvifException(OnvifException.Kind.AUTH,
                    "Thiết bị từ chối đăng nhập (HTTP " + r.code + "). Kiểm tra tên đăng nhập và mật khẩu.");
        }
        if (r.code < 200 || r.code >= 300) {
            throw new OnvifException(OnvifException.Kind.NETWORK, "Thiết bị trả về HTTP " + r.code);
        }
        if (root == null) {
            throw new OnvifException(OnvifException.Kind.PARSE, "Thiết bị trả về phản hồi rỗng");
        }
        return root;
    }

    // ------------------------------------------------------------------ SOAP + WS-Security

    private String envelope(String bodyXml, boolean wsse) {
        StringBuilder sb = new StringBuilder(bodyXml.length() + 700);
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
          .append("<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\">");
        if (wsse) {
            sb.append("<s:Header>").append(securityHeader()).append("</s:Header>");
        }
        sb.append("<s:Body>").append(bodyXml).append("</s:Body></s:Envelope>");
        return sb.toString();
    }

    private String securityHeader() {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        String created = f.format(new Date(System.currentTimeMillis() + timeOffsetMs));
        String digest = passwordDigest(nonce, created, pass);
        return "<wsse:Security s:mustUnderstand=\"1\""
                + " xmlns:wsse=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\""
                + " xmlns:wsu=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">"
                + "<wsse:UsernameToken>"
                + "<wsse:Username>" + XmlUtil.esc(user) + "</wsse:Username>"
                + "<wsse:Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">"
                + digest + "</wsse:Password>"
                + "<wsse:Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">"
                + B64.encode(nonce) + "</wsse:Nonce>"
                + "<wsu:Created>" + created + "</wsu:Created>"
                + "</wsse:UsernameToken></wsse:Security>";
    }

    /** Base64(SHA1(nonce + created + password)), đúng công thức ODM dùng. */
    static String passwordDigest(byte[] nonce, String created, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(nonce);
            md.update(created.getBytes(UTF8));
            md.update(password.getBytes(UTF8));
            return B64.encode(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private OnvifException faultToException(Element fault, int httpCode) {
        String reason = XmlUtil.firstText(fault, "Text");
        if (reason.isEmpty()) reason = XmlUtil.firstText(fault, "faultstring");
        StringBuilder codes = new StringBuilder();
        for (Element v : XmlUtil.all(fault, "Value")) codes.append(XmlUtil.text(v)).append(' ');
        for (Element v : XmlUtil.all(fault, "faultcode")) codes.append(XmlUtil.text(v)).append(' ');
        String all = (codes + " " + reason).toLowerCase(Locale.ROOT);
        boolean auth = all.contains("notauthorized") || all.contains("not authorized")
                || all.contains("authentication") || all.contains("sender not authorized")
                || all.contains("failedauthentication") || all.contains("invalidsecurity");
        boolean unsupported = all.contains("actionnotsupported") || all.contains("notsupported")
                || all.contains("optionalactionnotimplemented");
        OnvifException.Kind k = auth ? OnvifException.Kind.AUTH
                : unsupported ? OnvifException.Kind.UNSUPPORTED : OnvifException.Kind.FAULT;
        String msg = reason.isEmpty() ? "Thiết bị báo lỗi SOAP (HTTP " + httpCode + ")" : reason;
        if (auth) msg = "Sai tên đăng nhập/mật khẩu hoặc không đủ quyền (" + msg + ")";
        return new OnvifException(k, msg);
    }

    // ------------------------------------------------------------------ HTTP

    private static final class Response {
        int code;
        byte[] body = new byte[0];
        List<String> wwwAuthenticate;
    }

    private Response post(String url, String action, byte[] payload, String authorization) throws OnvifException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setDoOutput(true);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8; action=\"" + action + "\"");
            c.setRequestProperty("Accept", "application/soap+xml, text/xml, */*");
            c.setRequestProperty("Connection", "close");
            if (authorization != null) c.setRequestProperty("Authorization", authorization);
            c.setFixedLengthStreamingMode(payload.length);
            OutputStream os = c.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();

            Response r = new Response();
            r.code = c.getResponseCode();
            r.wwwAuthenticate = c.getHeaderFields().get("WWW-Authenticate");
            if (r.wwwAuthenticate == null) r.wwwAuthenticate = c.getHeaderFields().get("www-authenticate");
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) r.body = readAll(in);
            return r;
        } catch (SocketTimeoutException e) {
            throw new OnvifException(OnvifException.Kind.NETWORK, "Hết thời gian chờ thiết bị phản hồi", e);
        } catch (IOException e) {
            throw new OnvifException(OnvifException.Kind.NETWORK,
                    "Không kết nối được tới thiết bị: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_RESPONSE) throw new IOException("Phản hồi quá lớn");
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    // ------------------------------------------------------------------ HTTP Basic / Digest

    private String httpAuthorization(Response r, String url) {
        if (r.wwwAuthenticate == null) return null;
        String digest = null, basic = null;
        for (String h : r.wwwAuthenticate) {
            if (h == null) continue;
            String t = h.trim();
            if (t.regionMatches(true, 0, "Digest", 0, 6)) digest = t.substring(6).trim();
            else if (t.regionMatches(true, 0, "Basic", 0, 5)) basic = t;
        }
        if (digest != null) return digestHeader(digest, url);
        if (basic != null) return "Basic " + B64.encode((user + ":" + pass).getBytes(UTF8));
        return null;
    }

    private static final Pattern PARAM = Pattern.compile("(\\w+)=(?:\"([^\"]*)\"|([^,\\s]*))");

    private String digestHeader(String challenge, String url) {
        String realm = "", nonce = "", qop = null, opaque = null, algorithm = "MD5";
        Matcher m = PARAM.matcher(challenge);
        while (m.find()) {
            String k = m.group(1).toLowerCase(Locale.ROOT);
            String v = m.group(2) != null ? m.group(2) : m.group(3);
            if (k.equals("realm")) realm = v;
            else if (k.equals("nonce")) nonce = v;
            else if (k.equals("qop")) qop = v;
            else if (k.equals("opaque")) opaque = v;
            else if (k.equals("algorithm")) algorithm = v;
        }
        String hashAlg = algorithm.equalsIgnoreCase("SHA-256") ? "SHA-256" : "MD5";
        String uri;
        try {
            URL u = new URL(url);
            uri = u.getFile().isEmpty() ? "/" : u.getFile();
        } catch (Exception e) {
            uri = "/";
        }
        String ha1 = hex(hashAlg, user + ":" + realm + ":" + pass);
        String ha2 = hex(hashAlg, "POST:" + uri);
        String cnonce = Long.toHexString(RANDOM.nextLong());
        String nc = "00000001";
        boolean useQop = qop != null && qop.toLowerCase(Locale.ROOT).contains("auth");
        String response = useQop
                ? hex(hashAlg, ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2)
                : hex(hashAlg, ha1 + ":" + nonce + ":" + ha2);
        StringBuilder sb = new StringBuilder("Digest username=\"").append(user).append("\", realm=\"").append(realm)
                .append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uri)
                .append("\", response=\"").append(response).append("\", algorithm=").append(algorithm);
        if (useQop) sb.append(", qop=auth, nc=").append(nc).append(", cnonce=\"").append(cnonce).append('"');
        if (opaque != null) sb.append(", opaque=\"").append(opaque).append('"');
        return sb.toString();
    }

    private static String hex(String alg, String s) {
        try {
            byte[] d = MessageDigest.getInstance(alg).digest(s.getBytes(UTF8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
