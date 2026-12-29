package com.onvifviewer.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.onvifviewer.onvif.OnvifClient;
import com.onvifviewer.onvif.OnvifException;
import com.onvifviewer.onvif.OnvifModels.DiscoveredDevice;
import com.onvifviewer.onvif.WsDiscovery;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Danh sách thiết bị đã lưu, quét WS-Discovery, thêm thủ công và đăng nhập. */
public class MainActivity extends Activity {

    private ListView lvDevices;
    private TextView tvEmpty, tvScanStatus;
    private ProgressBar progress;
    private Button btnScan, btnAdd;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private List<DeviceStore.Saved> saved = new ArrayList<>();
    private AlertDialog busyDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        lvDevices = (ListView) findViewById(R.id.lvDevices);
        tvEmpty = (TextView) findViewById(R.id.tvEmpty);
        tvScanStatus = (TextView) findViewById(R.id.tvScanStatus);
        progress = (ProgressBar) findViewById(R.id.progress);
        btnScan = (Button) findViewById(R.id.btnScan);
        btnAdd = (Button) findViewById(R.id.btnAdd);

        btnScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scan();
            }
        });
        btnAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addManually();
            }
        });
        lvDevices.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                DeviceStore.Saved s = saved.get(position);
                askCredentials(s.name, s.url, s.user);
            }
        });
        lvDevices.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                final DeviceStore.Saved s = saved.get(position);
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage("Xóa \"" + (s.name.isEmpty() ? s.url : s.name) + "\" khỏi danh sách?")
                        .setPositiveButton("Xóa", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                DeviceStore.remove(MainActivity.this, s.url);
                                reload();
                            }
                        })
                        .setNegativeButton("Hủy", null)
                        .show();
                return true;
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        AppSession.clear();         // quay lại danh sách thì ngắt phiên cũ
        reload();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    private void reload() {
        saved = DeviceStore.load(this);
        String[] labels = new String[saved.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = saved.get(i).label();
        lvDevices.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
        tvEmpty.setVisibility(saved.isEmpty() ? View.VISIBLE : View.GONE);
    }

    // ====================================================================== quét mạng

    private void scan() {
        btnScan.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        tvScanStatus.setText("Đang tìm thiết bị ONVIF trong mạng (khoảng 6 giây)...");
        io.execute(new Runnable() {
            @Override
            public void run() {
                WifiManager.MulticastLock lock = null;
                final Map<String, DiscoveredDevice> merged = new LinkedHashMap<>();
                String error = null;
                try {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        lock = wm.createMulticastLock("onvif-discovery");
                        lock.setReferenceCounted(false);
                        lock.acquire();
                    }
                } catch (Exception ignored) {
                    // không có Wi-Fi: vẫn thử qua mạng khác
                }
                try {
                    try {
                        for (DiscoveredDevice d : WsDiscovery.probeMulticast(3000)) put(merged, d);
                    } catch (Exception e) {
                        error = "Multicast lỗi: " + e.getMessage();
                    }
                    // Router chặn multicast thì dò từng IP trong mạng (unicast)
                    List<String> hosts = WsDiscovery.localSubnetHosts();
                    if (!hosts.isEmpty() && hosts.size() <= 1100) {
                        try {
                            for (DiscoveredDevice d : WsDiscovery.probeUnicast(hosts, WsDiscovery.PORT, 2500)) put(merged, d);
                        } catch (Exception e) {
                            error = "Dò từng IP lỗi: " + e.getMessage();
                        }
                    }
                } finally {
                    if (lock != null && lock.isHeld()) lock.release();
                }
                final String err = error;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        btnScan.setEnabled(true);
                        progress.setVisibility(View.GONE);
                        tvScanStatus.setText(merged.isEmpty() ? (err != null ? err : "Không tìm thấy thiết bị nào.")
                                : "Tìm thấy " + merged.size() + " thiết bị.");
                        showFound(new ArrayList<>(merged.values()));
                    }
                });
            }
        });
    }

    private static void put(Map<String, DiscoveredDevice> m, DiscoveredDevice d) {
        String key = d.bestXAddr();
        if (key != null && !m.containsKey(key)) m.put(key, d);
    }

    private void showFound(final List<DiscoveredDevice> list) {
        if (list.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("Không tìm thấy thiết bị")
                    .setMessage("Điện thoại phải cùng mạng LAN/Wi-Fi với camera, và camera cần bật ONVIF "
                            + "(một số hãng mặc định tắt). Có thể dùng \"Thêm thủ công\" nếu biết địa chỉ IP.")
                    .setPositiveButton("Đóng", null)
                    .show();
            return;
        }
        String[] items = new String[list.size()];
        for (int i = 0; i < items.length; i++) {
            DiscoveredDevice d = list.get(i);
            String host = com.onvifviewer.onvif.Net.hostOf(d.bestXAddr());
            items[i] = d.title() + "  ·  " + host
                    + (d.hardware.isEmpty() || d.hardware.equals(d.title()) ? "" : "\n" + d.hardware)
                    + (d.location.isEmpty() ? "" : "  ·  " + d.location);
        }
        new AlertDialog.Builder(this)
                .setTitle("Chọn thiết bị")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        DiscoveredDevice d = list.get(which);
                        String user = "";
                        for (DeviceStore.Saved s : saved) if (s.url.equals(d.bestXAddr())) user = s.user;
                        askCredentials(d.title(), d.bestXAddr(), user);
                    }
                })
                .setNegativeButton("Đóng", null)
                .show();
    }

    // ====================================================================== thêm thủ công

    private EditText field(String hint, int inputType, String text) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setSingleLine(true);
        e.setText(text);
        return e;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Math.round(20 * getResources().getDisplayMetrics().density);
        l.setPadding(p, p / 2, p, 0);
        return l;
    }

    private void addManually() {
        LinearLayout box = column();
        final EditText name = field("Tên gợi nhớ (tùy chọn)", InputType.TYPE_CLASS_TEXT, "");
        final EditText host = field("Địa chỉ IP hoặc URL", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, "");
        final EditText port = field("Cổng ONVIF", InputType.TYPE_CLASS_NUMBER, "80");
        box.addView(name);
        box.addView(host);
        box.addView(port);
        new AlertDialog.Builder(this)
                .setTitle("Thêm thiết bị")
                .setView(box)
                .setPositiveButton("Tiếp tục", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String h = host.getText().toString().trim();
                        int p;
                        try {
                            p = Integer.parseInt(port.getText().toString().trim());
                        } catch (NumberFormatException e) {
                            p = -1;
                        }
                        if (h.isEmpty() || p < 1 || p > 65535) {
                            toastLong("Địa chỉ hoặc cổng không hợp lệ.");
                            return;
                        }
                        String url = (h.startsWith("http://") || h.startsWith("https://")) ? h
                                : "http://" + h + ":" + p + "/onvif/device_service";
                        String n = name.getText().toString().trim();
                        askCredentials(n.isEmpty() ? h : n, url, "");
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    // ====================================================================== đăng nhập

    private void askCredentials(final String name, final String url, String defaultUser) {
        LinearLayout box = column();
        final EditText user = field("Tên đăng nhập", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, defaultUser);
        final EditText pass = field("Mật khẩu", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, "");
        box.addView(user);
        box.addView(pass);
        new AlertDialog.Builder(this)
                .setTitle(name.isEmpty() ? url : name)
                .setView(box)
                .setPositiveButton("Kết nối", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        connect(name, url, user.getText().toString().trim(), pass.getText().toString());
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void connect(final String name, final String url, final String user, final String pass) {
        busyDialog = new AlertDialog.Builder(this)
                .setMessage("Đang kết nối tới " + com.onvifviewer.onvif.Net.hostOf(url) + "...")
                .setCancelable(false)
                .show();
        io.execute(new Runnable() {
            @Override
            public void run() {
                final OnvifClient client = new OnvifClient(url, user, pass);
                client.setTimeoutMs(8000);
                OnvifException failure = null;
                try {
                    client.connect();
                } catch (OnvifException e) {
                    failure = e;
                }
                final OnvifException f = failure;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (busyDialog != null) busyDialog.dismiss();
                        if (f != null) {
                            showConnectError(f);
                            return;
                        }
                        DeviceStore.Saved s = new DeviceStore.Saved();
                        s.name = name;
                        s.url = url;
                        s.user = user;
                        DeviceStore.upsert(MainActivity.this, s);
                        AppSession.set(client, user, pass, name);
                        startActivity(new Intent(MainActivity.this, DeviceActivity.class));
                    }
                });
            }
        });
    }

    private void showConnectError(OnvifException e) {
        String title, msg;
        switch (e.kind) {
            case AUTH:
                title = "Sai tên đăng nhập hoặc mật khẩu";
                msg = "Kiểm tra lại tài khoản. Tài khoản ONVIF có thể khác tài khoản đăng nhập web của camera; "
                        + "một số hãng phải tạo riêng người dùng ONVIF.\n\n" + e.getMessage();
                break;
            case NETWORK:
                title = "Không kết nối được";
                msg = "Kiểm tra địa chỉ IP, cổng ONVIF và việc điện thoại cùng mạng với thiết bị.\n\n" + e.getMessage();
                break;
            case UNSUPPORTED:
                title = "Thiết bị không hỗ trợ";
                msg = e.getMessage();
                break;
            default:
                title = "Lỗi ONVIF";
                msg = e.getMessage();
        }
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("Đóng", null).show();
    }

    private void toastLong(String m) {
        android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show();
    }
}
