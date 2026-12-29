package com.onvifviewer.onvif;

import com.onvifviewer.onvif.OnvifModels.DiscoveredDevice;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tìm thiết bị ONVIF bằng WS-Discovery (UDP 3702).
 * - probeMulticast: gửi tới 239.255.255.250 qua từng card mạng.
 * - probeUnicast: gửi thẳng tới từng IP, dùng khi router chặn multicast.
 * Trên Android phải giữ WifiManager.MulticastLock trong lúc dò.
 */
public final class WsDiscovery {
    private WsDiscovery() {}

    public static final int PORT = 3702;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String SCOPE_PREFIX_NAME = "onvif://www.onvif.org/name/";
    private static final String SCOPE_PREFIX_HW = "onvif://www.onvif.org/hardware/";
    private static final String SCOPE_PREFIX_LOC = "onvif://www.onvif.org/location/";

    static String probeMessage(boolean typed) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\""
                + " xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\""
                + " xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\""
                + " xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\">"
                + "<e:Header><w:MessageID>uuid:" + UUID.randomUUID() + "</w:MessageID>"
                + "<w:To e:mustUnderstand=\"true\">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>"
                + "<w:Action e:mustUnderstand=\"true\">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>"
                + "</e:Header><e:Body><d:Probe>"
                + (typed ? "<d:Types>dn:NetworkVideoTransmitter</d:Types>" : "")
                + "</d:Probe></e:Body></e:Envelope>";
    }

    // ------------------------------------------------------------------ gửi/nhận

    public static List<DiscoveredDevice> probeMulticast(int waitMs) throws IOException {
        Map<String, DiscoveredDevice> found = new LinkedHashMap<>();
        MulticastSocket s = new MulticastSocket(null);
        try {
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(0));
            s.setTimeToLive(4);
            s.setSoTimeout(300);
            InetAddress group = InetAddress.getByName("239.255.255.250");
            byte[] typed = probeMessage(true).getBytes(UTF8);
            byte[] untyped = probeMessage(false).getBytes(UTF8);

            boolean sent = false;
            for (NetworkInterface ni : interfaces()) {
                try {
                    s.setNetworkInterface(ni);
                    s.send(new DatagramPacket(typed, typed.length, group, PORT));
                    s.send(new DatagramPacket(untyped, untyped.length, group, PORT));
                    sent = true;
                } catch (IOException ignored) {
                    // card mạng này không gửi được multicast, bỏ qua
                }
            }
            if (!sent) {
                s.send(new DatagramPacket(typed, typed.length, group, PORT));
                s.send(new DatagramPacket(untyped, untyped.length, group, PORT));
            }
            receive(s, waitMs, found);
        } finally {
            s.close();
        }
        return new ArrayList<>(found.values());
    }

    /** @param port cổng đích (3702 khi dùng thật; tham số để kiểm thử). */
    public static List<DiscoveredDevice> probeUnicast(Collection<String> hosts, int port, int waitMs) throws IOException {
        Map<String, DiscoveredDevice> found = new LinkedHashMap<>();
        DatagramSocket s = new DatagramSocket();
        try {
            s.setSoTimeout(300);
            byte[] msg = probeMessage(true).getBytes(UTF8);
            for (String h : hosts) {
                try {
                    s.send(new DatagramPacket(msg, msg.length, InetAddress.getByName(h), port));
                } catch (IOException ignored) {
                    // IP không gửi được, bỏ qua
                }
            }
            receive(s, waitMs, found);
        } finally {
            s.close();
        }
        return new ArrayList<>(found.values());
    }

    private static void receive(DatagramSocket s, int waitMs, Map<String, DiscoveredDevice> found) throws IOException {
        long end = System.currentTimeMillis() + waitMs;
        byte[] buf = new byte[65535];
        while (System.currentTimeMillis() < end) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                s.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            }
            byte[] data = new byte[p.getLength()];
            System.arraycopy(buf, 0, data, 0, p.getLength());
            for (DiscoveredDevice d : parse(data, p.getAddress().getHostAddress())) {
                String key = d.xaddrs.isEmpty() ? d.sourceIp : d.xaddrs.get(0);
                if (!found.containsKey(key)) found.put(key, d);
            }
        }
    }

    // ------------------------------------------------------------------ phân tích ProbeMatches

    static List<DiscoveredDevice> parse(byte[] data, String sourceIp) {
        List<DiscoveredDevice> out = new ArrayList<>();
        try {
            Document doc = XmlUtil.parse(data);
            Element root = doc.getDocumentElement();
            for (Element m : XmlUtil.all(root, "ProbeMatch")) {
                DiscoveredDevice d = new DiscoveredDevice();
                d.sourceIp = sourceIp;
                d.endpoint = XmlUtil.firstText(XmlUtil.first(m, "EndpointReference"), "Address");
                for (String x : XmlUtil.childText(m, "XAddrs").split("\\s+")) {
                    if (x.startsWith("http://") || x.startsWith("https://")) d.xaddrs.add(x);
                }
                for (String sc : XmlUtil.childText(m, "Scopes").split("\\s+")) {
                    if (!sc.isEmpty()) d.scopes.add(sc);
                }
                d.name = scopeValue(d.scopes, SCOPE_PREFIX_NAME);
                d.hardware = scopeValue(d.scopes, SCOPE_PREFIX_HW);
                d.location = scopeValue(d.scopes, SCOPE_PREFIX_LOC);
                // Chỉ nhận thiết bị ONVIF thật (có scope onvif.org hoặc kiểu NetworkVideoTransmitter/Device)
                String types = XmlUtil.childText(m, "Types");
                boolean onvif = types.contains("NetworkVideoTransmitter") || types.contains("Device")
                        || types.contains("NetworkVideoDisplay");
                for (String sc : d.scopes) if (sc.contains("onvif.org")) onvif = true;
                if (onvif && !d.xaddrs.isEmpty()) out.add(d);
            }
        } catch (OnvifException ignored) {
            // gói không phải XML (ví dụ từ thiết bị khác), bỏ qua
        }
        return out;
    }

    private static String scopeValue(List<String> scopes, String prefix) {
        String last = "";
        for (String s : scopes) {
            if (s.startsWith(prefix)) last = decode(s.substring(prefix.length()));
        }
        return last;
    }

    private static String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // ------------------------------------------------------------------ mạng cục bộ

    private static List<NetworkInterface> interfaces() {
        List<NetworkInterface> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces();
            while (e != null && e.hasMoreElements()) {
                NetworkInterface ni = e.nextElement();
                if (!ni.isUp() || ni.isLoopback() || !ni.supportsMulticast()) continue;
                boolean v4 = false;
                for (InterfaceAddress a : ni.getInterfaceAddresses()) {
                    if (a.getAddress() instanceof Inet4Address) v4 = true;
                }
                if (v4) out.add(ni);
            }
        } catch (IOException ignored) {
            // không liệt kê được card mạng
        }
        return out;
    }

    /** Tất cả IP trong các mạng IPv4 cục bộ (tối đa /22, không gồm IP của máy), dùng cho quét unicast. */
    public static List<String> localSubnetHosts() {
        List<String> hosts = new ArrayList<>();
        for (NetworkInterface ni : interfaces()) {
            for (InterfaceAddress a : ni.getInterfaceAddresses()) {
                if (!(a.getAddress() instanceof Inet4Address)) continue;
                int prefix = a.getNetworkPrefixLength();
                if (prefix < 22) prefix = 24;                 // mạng lớn: chỉ quét /24 quanh máy
                if (prefix > 30) continue;
                byte[] ip = a.getAddress().getAddress();
                int self = ((ip[0] & 0xff) << 24) | ((ip[1] & 0xff) << 16) | ((ip[2] & 0xff) << 8) | (ip[3] & 0xff);
                int mask = prefix == 0 ? 0 : (-1 << (32 - prefix));
                int net = self & mask;
                int count = 1 << (32 - prefix);
                for (int i = 1; i < count - 1; i++) {
                    int h = net + i;
                    if (h == self) continue;
                    hosts.add(((h >> 24) & 0xff) + "." + ((h >> 16) & 0xff) + "." + ((h >> 8) & 0xff) + "." + (h & 0xff));
                }
            }
        }
        return Collections.unmodifiableList(hosts);
    }
}
