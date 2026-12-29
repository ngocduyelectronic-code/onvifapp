import base64, hashlib, json, re, socket, sys, threading, time, os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

USER, PASS = "admin", "p@ss:w0rd&<>"
SKEW = 3600                    # đồng hồ thiết bị chạy nhanh 1 giờ
LOG = []                       # nhật ký lệnh PTZ
NSMAP = ('xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl" '
         'xmlns:tt="http://www.onvif.org/ver10/schema" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" '
         'xmlns:tr2="http://www.onvif.org/ver20/media/wsdl" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"')

def env(body): return f'<?xml version="1.0"?><s:Envelope {NSMAP}><s:Body>{body}</s:Body></s:Envelope>'
def fault(code, text): return env(f'<s:Fault><s:Code><s:Value>s:Sender</s:Value><s:Subcode><s:Value>{code}</s:Value></s:Subcode></s:Code><s:Reason><s:Text xml:lang="en">{text}</s:Text></s:Reason></s:Fault>')

class Dev(BaseHTTPRequestHandler):
    mode = "wsse"; port = 0; legacy = False
    def log_message(self, *a): pass
    def send(self, code, body, ctype="application/soap+xml; charset=utf-8", extra=None):
        b = body.encode(); self.send_response(code); self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        for k, v in (extra or {}).items(): self.send_header(k, v)
        self.end_headers(); self.wfile.write(b)

    def do_GET(self):
        if self.path == "/_log": self.send(200, json.dumps(LOG), "application/json")
        else: self.send(404, "no")

    def check_http_auth(self, op):
        a = self.headers.get("Authorization", "")
        if self.mode == "basic":
            if a == "Basic " + base64.b64encode(f"{USER}:{PASS}".encode()).decode(): return True
            self.send(401, "", extra={"WWW-Authenticate": 'Basic realm="onvif"'}); return False
        if self.mode == "digest":
            if a.startswith("Digest "):
                p = {m[0]: (m[1] or m[2]) for m in re.findall(r'(\w+)=(?:"([^"]*)"|([^,\s]*))', a)}
                ha1 = hashlib.md5(f"{USER}:onvif:{PASS}".encode()).hexdigest()
                ha2 = hashlib.md5(f"POST:{p['uri']}".encode()).hexdigest()
                exp = hashlib.md5(f"{ha1}:{p['nonce']}:{p['nc']}:{p['cnonce']}:auth:{ha2}".encode()).hexdigest()
                if p.get("username") == USER and p.get("response") == exp and p["nonce"] == "abc123nonce": return True
            self.send(401, "", extra={"WWW-Authenticate": 'Digest realm="onvif", qop="auth", nonce="abc123nonce", opaque="xyz", algorithm=MD5'}); return False
        return True

    def check_wsse(self, raw):
        m = re.search(r"<wsse:Username>(.*?)</wsse:Username>.*?<wsse:Password[^>]*>(.*?)</wsse:Password>.*?<wsse:Nonce[^>]*>(.*?)</wsse:Nonce>.*?<wsu:Created>(.*?)</wsu:Created>", raw, re.S)
        if not m: return False
        user, digest, nonce, created = m.groups()
        user = user.replace("&amp;", "&")
        t = time.mktime(time.strptime(created, "%Y-%m-%dT%H:%M:%SZ")) - time.timezone
        if abs(t - (time.time() + SKEW)) > 60: return False            # lệch giờ quá 60 giây
        exp = base64.b64encode(hashlib.sha1(base64.b64decode(nonce) + created.encode() + PASS.encode()).digest()).decode()
        return user == USER and digest == exp

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
        mo = re.search(r"Body[^>]*>\s*<(?:\w+:)?(\w+)", raw); op = mo.group(1) if mo else ""
        base = f"http://127.0.0.1:{self.port}"
        if self.path == "/onvif/evil":
            return self.send(200, '<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><x>&e;</x>')
        if self.mode in ("basic", "digest") and not self.check_http_auth(op): return
        if op == "GetSystemDateAndTime":
            t = time.gmtime(time.time() + SKEW)
            return self.send(200, env(f'<tds:GetSystemDateAndTimeResponse><tds:SystemDateAndTime><tt:DateTimeType>NTP</tt:DateTimeType><tt:UTCDateTime><tt:Time><tt:Hour>{t.tm_hour}</tt:Hour><tt:Minute>{t.tm_min}</tt:Minute><tt:Second>{t.tm_sec}</tt:Second></tt:Time><tt:Date><tt:Year>{t.tm_year}</tt:Year><tt:Month>{t.tm_mon}</tt:Month><tt:Day>{t.tm_mday}</tt:Day></tt:Date></tt:UTCDateTime></tds:SystemDateAndTime></tds:GetSystemDateAndTimeResponse>'))
        if self.mode == "wsse" and not self.check_wsse(raw):
            return self.send(400, fault("ter:NotAuthorized", "Sender not Authorized"))
        if op == "GetDeviceInformation":
            return self.send(200, env('<tds:GetDeviceInformationResponse><tds:Manufacturer>TestCorp</tds:Manufacturer><tds:Model>TC-9000</tds:Model><tds:FirmwareVersion>1.2.3</tds:FirmwareVersion><tds:SerialNumber>SN123</tds:SerialNumber><tds:HardwareId>HW9</tds:HardwareId></tds:GetDeviceInformationResponse>'))
        if op == "GetServices":
            if self.legacy: return self.send(400, fault("ter:ActionNotSupported", "Optional Action Not Implemented"))
            return self.send(200, env(f'<tds:GetServicesResponse><tds:Service><tds:Namespace>http://www.onvif.org/ver10/media/wsdl</tds:Namespace><tds:XAddr>{base}/onvif/media_service</tds:XAddr></tds:Service><tds:Service><tds:Namespace>http://www.onvif.org/ver20/media/wsdl</tds:Namespace><tds:XAddr>{base}/onvif/media2_service</tds:XAddr></tds:Service><tds:Service><tds:Namespace>http://www.onvif.org/ver20/ptz/wsdl</tds:Namespace><tds:XAddr>{base}/onvif/ptz_service</tds:XAddr></tds:Service></tds:GetServicesResponse>'))
        if op == "GetCapabilities":
            host = "192.0.2.77" if self.legacy else "127.0.0.1"          # IP nội bộ sai: kiểm tra cơ chế thử lại
            return self.send(200, env(f'<tds:GetCapabilitiesResponse><tds:Capabilities><tt:Media><tt:XAddr>http://{host}:{self.port}/onvif/media_service</tt:XAddr></tt:Media><tt:PTZ><tt:XAddr>http://{host}:{self.port}/onvif/ptz_service</tt:XAddr></tt:PTZ></tds:Capabilities></tds:GetCapabilitiesResponse>'))
        if op == "GetNetworkInterfaces":
            return self.send(200, env('<tds:GetNetworkInterfacesResponse><tds:NetworkInterfaces token="eth0"><tt:Enabled>true</tt:Enabled><tt:Info><tt:Name>eth0</tt:Name><tt:HwAddress>AA:BB:CC:00:11:22</tt:HwAddress></tt:Info><tt:IPv4><tt:Enabled>true</tt:Enabled><tt:Config><tt:Manual><tt:Address>192.168.1.50</tt:Address><tt:PrefixLength>24</tt:PrefixLength></tt:Manual><tt:DHCP>false</tt:DHCP></tt:Config></tt:IPv4></tds:NetworkInterfaces></tds:GetNetworkInterfacesResponse>'))
        if self.path.endswith("media2_service"):
            if op == "GetProfiles":
                return self.send(200, env('<tr2:GetProfilesResponse><tr2:Profiles token="Main2" fixed="true"><tr2:Name>Chính H265</tr2:Name><tr2:Configurations><tr2:VideoEncoder token="v1"><tt:Name>ve</tt:Name><tt:Encoding>H265</tt:Encoding><tt:Resolution><tt:Width>2560</tt:Width><tt:Height>1440</tt:Height></tt:Resolution><tt:RateControl><tt:FrameRateLimit>20</tt:FrameRateLimit><tt:BitrateLimit>4096</tt:BitrateLimit></tt:RateControl></tr2:VideoEncoder><tr2:PTZ token="p1"><tt:Name>ptz</tt:Name></tr2:PTZ></tr2:Configurations></tr2:Profiles><tr2:Profiles token="Sub2" fixed="true"><tr2:Name>Phụ H264</tr2:Name><tr2:Configurations><tr2:VideoEncoder token="v2"><tt:Name>ve2</tt:Name><tt:Encoding>H264</tt:Encoding><tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution><tt:RateControl><tt:FrameRateLimit>10</tt:FrameRateLimit><tt:BitrateLimit>512</tt:BitrateLimit></tt:RateControl></tr2:VideoEncoder></tr2:Configurations></tr2:Profiles></tr2:GetProfilesResponse>'))
            if op == "GetStreamUri":
                tok = re.search(r"<tr2:ProfileToken>(.*?)</tr2:ProfileToken>", raw).group(1)
                return self.send(200, env(f'<tr2:GetStreamUriResponse><tr2:Uri>rtsp://0.0.0.0:554/stream/{tok}</tr2:Uri></tr2:GetStreamUriResponse>'))
        if self.path.endswith("media_service"):
            if op == "GetProfiles":
                return self.send(200, env('<trt:GetProfilesResponse><trt:Profiles token="Prof1" fixed="true"><tt:Name>Luồng 1</tt:Name><tt:VideoEncoderConfiguration token="vec"><tt:Name>vec</tt:Name><tt:Encoding>H264</tt:Encoding><tt:Resolution><tt:Width>1920</tt:Width><tt:Height>1080</tt:Height></tt:Resolution><tt:RateControl><tt:FrameRateLimit>25</tt:FrameRateLimit><tt:BitrateLimit>2048</tt:BitrateLimit></tt:RateControl></tt:VideoEncoderConfiguration><tt:PTZConfiguration token="ptzc"><tt:Name>ptz</tt:Name></tt:PTZConfiguration></trt:Profiles></trt:GetProfilesResponse>'))
            if op == "GetStreamUri":
                tok = re.search(r"<trt:ProfileToken>(.*?)</trt:ProfileToken>", raw).group(1)
                return self.send(200, env(f'<trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>rtsp://127.0.0.1:554/live/{tok}?x=1&amp;y=2</tt:Uri></trt:MediaUri></trt:GetStreamUriResponse>'))
        if self.path.endswith("ptz_service"):
            LOG.append({"op": op, "raw": re.sub(r"\s+", " ", raw[raw.find("<s:Body>"):])})
            if op == "GetPresets":
                return self.send(200, env('<tptz:GetPresetsResponse><tptz:Preset token="1"><tt:Name>Cổng</tt:Name></tptz:Preset><tptz:Preset token="2"><tt:Name>Sân</tt:Name></tptz:Preset></tptz:GetPresetsResponse>'))
            if op == "SetPreset": return self.send(200, env('<tptz:SetPresetResponse><tptz:PresetToken>7</tptz:PresetToken></tptz:SetPresetResponse>'))
            return self.send(200, env(f'<tptz:{op}Response/>'))
        self.send(400, fault("ter:ActionNotSupported", f"op {op} not supported"))

def start(port, mode, legacy=False):
    h = type("H", (Dev,), {"mode": mode, "port": port, "legacy": legacy})
    srv = ThreadingHTTPServer(("127.0.0.1", port), h); threading.Thread(target=srv.serve_forever, daemon=True).start(); return srv

def discovery(port, dev_port):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.bind(("127.0.0.1", port))
    def run():
        while True:
            data, addr = s.recvfrom(65535)
            if b"Probe" not in data: continue
            match = (f'<?xml version="1.0"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:a="http://schemas.xmlsoap.org/ws/2004/08/addressing" '
                     f'xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl" xmlns:tds="http://www.onvif.org/ver10/device/wsdl">'
                     f'<s:Body><d:ProbeMatches><d:ProbeMatch><a:EndpointReference><a:Address>urn:uuid:1234</a:Address></a:EndpointReference>'
                     f'<d:Types>dn:NetworkVideoTransmitter tds:Device</d:Types>'
                     f'<d:Scopes>onvif://www.onvif.org/name/Cam%20Tr%C6%B0%E1%BB%9Bc onvif://www.onvif.org/hardware/TC-9000 onvif://www.onvif.org/location/city/Hanoi</d:Scopes>'
                     f'<d:XAddrs>http://[fe80::1]/onvif/device_service http://127.0.0.1:{dev_port}/onvif/device_service</d:XAddrs>'
                     f'<d:MetadataVersion>1</d:MetadataVersion></d:ProbeMatch></d:ProbeMatches></s:Body></s:Envelope>')
            s.sendto(b"garbage not xml", addr)                     # gói rác phải được bỏ qua
            s.sendto(match.encode(), addr)
    threading.Thread(target=run, daemon=True).start()

if __name__ == "__main__":
    P = dict(wsse=18081, legacy=18082, digest=18083, basic=18084, disc=13702)
    start(P["wsse"], "wsse"); start(P["legacy"], "wsse", legacy=True); start(P["digest"], "digest"); start(P["basic"], "basic")
    discovery(P["disc"], P["wsse"])
    print("READY", json.dumps(P), flush=True); time.sleep(float(sys.argv[1]) if len(sys.argv) > 1 else 120)
