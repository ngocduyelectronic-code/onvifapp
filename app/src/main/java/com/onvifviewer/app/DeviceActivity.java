package com.onvifviewer.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.ui.PlayerView;

import com.onvifviewer.onvif.Net;
import com.onvifviewer.onvif.OnvifClient;
import com.onvifviewer.onvif.OnvifException;
import com.onvifviewer.onvif.OnvifModels.DeviceInfo;
import com.onvifviewer.onvif.OnvifModels.MediaProfile;
import com.onvifviewer.onvif.OnvifModels.Preset;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Xem video RTSP của một camera ONVIF, chụp ảnh, điều khiển PTZ và preset, xem thông tin thiết bị. */
@androidx.annotation.OptIn(markerClass = UnstableApi.class)
public class DeviceActivity extends Activity {

    private OnvifClient client;
    private String user, pass;

    private PlayerView playerView;
    private FrameLayout videoBox;
    private View panel, ptzBox;
    private TextView tvOverlay, tvTitle, tvStatus;
    private Spinner spProfile, spTransport, spPreset;
    private SeekBar sbSpeed;

    private ExoPlayer player;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();      // lệnh ONVIF thường
    private final ExecutorService ptzExec = Executors.newSingleThreadExecutor(); // PTZ riêng để lệnh Stop không bị chặn

    private final List<MediaProfile> profiles = new ArrayList<>();
    private final List<Preset> presets = new ArrayList<>();
    private MediaProfile current;
    private String currentRtsp;
    private boolean wantPlaying;
    private boolean ready;
    private boolean panelUserVisible;

    // ====================================================================== vòng đời

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        client = AppSession.client;
        if (client == null) {                  // phiên đã mất (tiến trình bị thu hồi)
            finish();
            return;
        }
        user = AppSession.user;
        pass = AppSession.password;
        setContentView(R.layout.activity_device);

        playerView = (PlayerView) findViewById(R.id.playerView);
        videoBox = (FrameLayout) findViewById(R.id.videoBox);
        panel = findViewById(R.id.panel);
        ptzBox = findViewById(R.id.ptzBox);
        tvOverlay = (TextView) findViewById(R.id.tvOverlay);
        tvTitle = (TextView) findViewById(R.id.tvTitle);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        spProfile = (Spinner) findViewById(R.id.spProfile);
        spTransport = (Spinner) findViewById(R.id.spTransport);
        spPreset = (Spinner) findViewById(R.id.spPreset);
        sbSpeed = (SeekBar) findViewById(R.id.sbSpeed);

        String host = client.getHost() == null ? "" : client.getHost();
        tvTitle.setText(AppSession.deviceName.isEmpty() ? host : AppSession.deviceName + " · " + host);
        setSpinner(spTransport, new String[]{"TCP (ổn định)", "UDP (nhẹ hơn)"});

        bindButtons();
        applyOrientation();
        loadProfiles();
        ready = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (ready && wantPlaying && currentRtsp != null && player == null) {
            startPlayer(currentRtsp);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!ready) return;
        sendStop();                 // không để camera PTZ tiếp tục quay khi rời màn hình
        releasePlayer();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releasePlayer();
        io.shutdownNow();
        ptzExec.shutdownNow();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (ready) applyOrientation();
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    // ====================================================================== giao diện

    private void setSpinner(Spinner sp, String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
    }

    private void applyOrientation() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) videoBox.getLayoutParams();
        if (land) {
            lp.height = 0;
            lp.weight = 1;
            panel.setVisibility(panelUserVisible ? View.VISIBLE : View.GONE);
        } else {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            lp.height = Math.round(dm.widthPixels * 9f / 16f);
            lp.weight = 0;
            panel.setVisibility(View.VISIBLE);
        }
        videoBox.setLayoutParams(lp);
    }

    private void status(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                tvStatus.setText(msg);
            }
        });
    }

    private void overlay(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (msg == null) {
                    tvOverlay.setVisibility(View.GONE);
                } else {
                    tvOverlay.setText(msg);
                    tvOverlay.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void toast(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(DeviceActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void bindButtons() {
        findViewById(R.id.btnClose).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btnPanel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                panelUserVisible = !panelUserVisible;
                applyOrientation();
            }
        });
        findViewById(R.id.btnInfo).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showInfo();
            }
        });
        findViewById(R.id.btnPlay).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                wantPlaying = true;
                play();
            }
        });
        findViewById(R.id.btnStop).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                wantPlaying = false;
                releasePlayer();
                overlay("Đã dừng. Bấm Phát để xem lại.");
            }
        });
        findViewById(R.id.btnSnap).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                snapshot();
            }
        });
        spProfile.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= profiles.size()) return;
                MediaProfile p = profiles.get(position);
                if (p == current) return;               // lần gọi đầu khi vừa gán adapter
                current = p;
                refreshPresets();
                if (wantPlaying) play();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        float h = 1f;
        bindPtz(R.id.ptzU, 0, h, 0);
        bindPtz(R.id.ptzD, 0, -h, 0);
        bindPtz(R.id.ptzL, -h, 0, 0);
        bindPtz(R.id.ptzR, h, 0, 0);
        bindPtz(R.id.ptzLU, -h, h, 0);
        bindPtz(R.id.ptzRU, h, h, 0);
        bindPtz(R.id.ptzLD, -h, -h, 0);
        bindPtz(R.id.ptzRD, h, -h, 0);
        bindPtz(R.id.ptzZoomIn, 0, 0, h);
        bindPtz(R.id.ptzZoomOut, 0, 0, -h);
        findViewById(R.id.ptzStop).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendStop();
            }
        });
        findViewById(R.id.btnGoto).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                gotoPreset();
            }
        });
        findViewById(R.id.btnSavePreset).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                savePreset();
            }
        });
        findViewById(R.id.btnRefreshPreset).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshPresets();
            }
        });
    }

    // ====================================================================== hồ sơ và phát video

    private void loadProfiles() {
        status("Đang lấy danh sách hồ sơ video...");
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<MediaProfile> ps = client.getProfiles();
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            onProfiles(ps);
                        }
                    });
                } catch (OnvifException e) {
                    status("Không lấy được hồ sơ video: " + e.getMessage());
                    overlay("Không lấy được hồ sơ video");
                }
            }
        });
    }

    private void onProfiles(List<MediaProfile> ps) {
        profiles.clear();
        profiles.addAll(ps);
        if (profiles.isEmpty()) {
            status("Thiết bị không có hồ sơ video nào.");
            overlay("Không có hồ sơ video");
            return;
        }
        String[] names = new String[profiles.size()];
        boolean anyPtz = false;
        for (int i = 0; i < names.length; i++) {
            names[i] = profiles.get(i).summary();
            anyPtz |= profiles.get(i).hasPtz;
        }
        // Mặc định chọn hồ sơ nhẹ nhất (độ phân giải thấp nhất) để lên hình nhanh trên điện thoại.
        int best = 0;
        long bestPixels = Long.MAX_VALUE;
        for (int i = 0; i < profiles.size(); i++) {
            long px = (long) profiles.get(i).width * profiles.get(i).height;
            if (px > 0 && px < bestPixels) {
                bestPixels = px;
                best = i;
            }
        }
        current = profiles.get(best);
        setSpinner(spProfile, names);
        spProfile.setSelection(best);
        ptzBox.setVisibility(client.hasPtzService() && anyPtz ? View.VISIBLE : View.GONE);
        status("Có " + profiles.size() + " hồ sơ video. Chọn hồ sơ rồi bấm Phát.");
        if (client.hasPtzService() && anyPtz) refreshPresets();
        wantPlaying = true;
        play();
    }

    private void play() {
        final MediaProfile p = current;
        if (p == null) return;
        overlay("Đang lấy địa chỉ luồng...");
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String uri = client.getStreamUri(p);
                    final String full = Net.withCredentials(uri, user, pass);
                    final String shown = Net.maskCredentials(full);
                    status("Luồng: " + shown);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (wantPlaying && p == current) {
                                currentRtsp = full;
                                startPlayer(full);
                            }
                        }
                    });
                } catch (OnvifException e) {
                    status("Lỗi lấy địa chỉ luồng: " + e.getMessage());
                    overlay("Không lấy được địa chỉ luồng");
                }
            }
        });
    }

    private void startPlayer(String rtspUrl) {
        releasePlayer();
        overlay("Đang kết nối luồng video...");
        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);
        boolean tcp = spTransport.getSelectedItemPosition() == 0;
        RtspMediaSource source = new RtspMediaSource.Factory()
                .setForceUseRtpTcp(tcp)
                .setTimeoutMs(15000)
                .createMediaSource(MediaItem.fromUri(Uri.parse(rtspUrl)));
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    overlay(null);
                } else if (state == Player.STATE_BUFFERING) {
                    overlay("Đang tải hình...");
                }
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                if (size.width > 0) {
                    status("Đang phát " + size.width + "×" + size.height + " · " + (spTransport.getSelectedItemPosition() == 0 ? "TCP" : "UDP"));
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                showPlayError(error);
            }
        });
        player.setMediaSource(source);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void showPlayError(PlaybackException error) {
        String m = error.getMessage() == null ? error.getErrorCodeName() : error.getMessage();
        String low = m.toLowerCase(Locale.ROOT);
        String hint;
        if (low.contains("401") || low.contains("unauthorized")) {
            hint = "Sai tài khoản/mật khẩu cho luồng RTSP.";
        } else if (low.contains("decoder") || low.contains("mediacodec")) {
            hint = "Điện thoại không giải mã được luồng này (thường là H.265 độ phân giải cao). Chọn hồ sơ phụ.";
        } else {
            hint = "Thử đổi TCP/UDP, hoặc chọn hồ sơ phụ (H.264, độ phân giải thấp).";
        }
        overlay("Không phát được video.\n" + hint);
        status("Lỗi phát video: " + m);
        releasePlayer();
    }

    private void releasePlayer() {
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
    }

    private void snapshot() {
        View v = playerView.getVideoSurfaceView();
        if (!(v instanceof TextureView) || player == null) {
            Toast.makeText(this, "Chưa có hình để chụp.", Toast.LENGTH_SHORT).show();
            return;
        }
        Bitmap b = ((TextureView) v).getBitmap();
        if (b == null) {
            Toast.makeText(this, "Không chụp được hình lúc này.", Toast.LENGTH_SHORT).show();
            return;
        }
        File base = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (base == null) base = getFilesDir();
        File dir = new File(base, "ONVIF");
        if (!dir.exists()) dir.mkdirs();
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File f = new File(dir, "snap_" + ts + ".png");
        try {
            FileOutputStream out = new FileOutputStream(f);
            try {
                b.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally {
                out.close();
            }
            Toast.makeText(this, "Đã lưu ảnh: " + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Lưu ảnh thất bại: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // ====================================================================== PTZ

    private float speed() {
        return (sbSpeed.getProgress() + 10) / 100f;          // 0.10 .. 1.00
    }

    private void bindPtz(int id, final float pan, final float tilt, final float zoom) {
        findViewById(id).setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setPressed(true);
                        float s = speed();
                        sendMove(pan * s, tilt * s, zoom * s);
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.setPressed(false);
                        v.performClick();
                        sendStop();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        sendStop();
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    private void sendMove(final float pan, final float tilt, final float zoom) {
        final MediaProfile p = current;
        if (p == null) return;
        try {
            ptzExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        client.ptzContinuousMove(p.token, pan, tilt, zoom);
                    } catch (OnvifException e) {
                        status("Lệnh PTZ lỗi: " + e.getMessage());
                    }
                }
            });
        } catch (RuntimeException ignored) {
            // activity đang đóng
        }
    }

    private void sendStop() {
        final MediaProfile p = current;
        if (p == null) return;
        try {
            ptzExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        client.ptzStop(p.token);
                    } catch (OnvifException e) {
                        status("Lệnh dừng PTZ lỗi: " + e.getMessage());
                    }
                }
            });
        } catch (RuntimeException ignored) {
            // activity đang đóng
        }
    }

    private void refreshPresets() {
        final MediaProfile p = current;
        if (p == null || !client.hasPtzService()) return;
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<Preset> list = client.getPresets(p.token);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            presets.clear();
                            presets.addAll(list);
                            String[] names = new String[presets.size()];
                            for (int i = 0; i < names.length; i++) names[i] = presets.get(i).toString();
                            setSpinner(spPreset, names);
                        }
                    });
                } catch (OnvifException e) {
                    status("Không đọc được preset: " + e.getMessage());
                }
            }
        });
    }

    private void gotoPreset() {
        final MediaProfile p = current;
        int pos = spPreset.getSelectedItemPosition();
        if (p == null || pos < 0 || pos >= presets.size()) {
            Toast.makeText(this, "Chưa có preset nào để chọn.", Toast.LENGTH_SHORT).show();
            return;
        }
        final Preset pr = presets.get(pos);
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    client.gotoPreset(p.token, pr.token);
                    status("Đã chuyển tới \"" + pr + "\".");
                } catch (OnvifException e) {
                    status("Chuyển preset lỗi: " + e.getMessage());
                }
            }
        });
    }

    private void savePreset() {
        final MediaProfile p = current;
        if (p == null) return;
        final EditText name = new EditText(this);
        name.setHint("Tên vị trí, ví dụ: Cổng chính");
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this)
                .setTitle("Lưu vị trí hiện tại")
                .setView(name)
                .setPositiveButton("Lưu", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        final String n = name.getText().toString().trim();
                        if (n.isEmpty()) return;
                        io.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    client.setPreset(p.token, n);
                                    status("Đã lưu vị trí \"" + n + "\".");
                                    refreshPresets();
                                } catch (OnvifException e) {
                                    status("Lưu preset lỗi: " + e.getMessage());
                                }
                            }
                        });
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    // ====================================================================== thông tin thiết bị

    private void showInfo() {
        io.execute(new Runnable() {
            @Override
            public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    DeviceInfo i = client.getDeviceInfo();
                    sb.append("Nhà sản xuất: ").append(i.manufacturer)
                      .append("\nModel: ").append(i.model)
                      .append("\nFirmware: ").append(i.firmware)
                      .append("\nSố serial: ").append(i.serial)
                      .append("\nHardware ID: ").append(i.hardwareId).append('\n');
                } catch (OnvifException e) {
                    sb.append("Không đọc được thông tin thiết bị: ").append(e.getMessage()).append('\n');
                }
                sb.append("\nĐịa chỉ dịch vụ: ").append(client.getDeviceUrl())
                  .append("\nMedia2 (H.265): ").append(client.hasMedia2() ? "có" : "không")
                  .append(" · PTZ: ").append(client.hasPtzService() ? "có" : "không")
                  .append("\nLệch giờ so với thiết bị: ").append(client.getTimeOffsetMs() / 1000).append(" giây\n");
                try {
                    List<String> nets = client.getNetworkInterfaces();
                    if (!nets.isEmpty()) {
                        sb.append("\nGiao diện mạng:");
                        for (String n : nets) sb.append("\n  ").append(n);
                        sb.append('\n');
                    }
                } catch (OnvifException ignored) {
                    // thiết bị không cho đọc cấu hình mạng với tài khoản này
                }
                sb.append("\nHồ sơ video:");
                for (MediaProfile p : profiles) sb.append("\n  ").append(p.summary());
                if (currentRtsp != null) sb.append("\n\nLuồng hiện tại:\n").append(Net.maskCredentials(currentRtsp));
                final String text = sb.toString();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        new AlertDialog.Builder(DeviceActivity.this)
                                .setTitle("Thông tin thiết bị")
                                .setMessage(text)
                                .setPositiveButton("Đóng", null)
                                .show();
                    }
                });
            }
        });
    }
}
