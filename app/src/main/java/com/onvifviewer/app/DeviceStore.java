package com.onvifviewer.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Danh sách thiết bị đã lưu (tên, địa chỉ dịch vụ, tên đăng nhập). Không lưu mật khẩu. */
final class DeviceStore {
    private DeviceStore() {}

    static final class Saved {
        String name = "";
        String url = "";
        String user = "";

        String label() {
            return (name.isEmpty() ? url : name) + "\n" + url;
        }
    }

    private static final String PREFS = "onvif_devices";
    private static final String KEY = "list";

    static List<Saved> load(Context c) {
        List<Saved> out = new ArrayList<>();
        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray a = new JSONArray(sp.getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Saved s = new Saved();
                s.name = o.optString("name", "");
                s.url = o.optString("url", "");
                s.user = o.optString("user", "");
                if (!s.url.isEmpty()) out.add(s);
            }
        } catch (JSONException ignored) {
            // dữ liệu hỏng: coi như danh sách rỗng
        }
        return out;
    }

    private static void save(Context c, List<Saved> list) {
        JSONArray a = new JSONArray();
        try {
            for (Saved s : list) {
                a.put(new JSONObject().put("name", s.name).put("url", s.url).put("user", s.user));
            }
        } catch (JSONException ignored) {
            return;
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, a.toString()).apply();
    }

    static void upsert(Context c, Saved s) {
        List<Saved> list = load(c);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(s.url)) {
                list.set(i, s);
                save(c, list);
                return;
            }
        }
        list.add(s);
        save(c, list);
    }

    static void remove(Context c, String url) {
        List<Saved> list = load(c);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) list.remove(i);
        }
        save(c, list);
    }
}
