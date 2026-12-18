package nafa.nekolabs.nekocore.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Thin typed view over one JSON record of the registry. */
public final class GuestApp {
    final JSONObject j;
    public final String pkg;

    GuestApp(String pkg, JSONObject j) { this.pkg = pkg; this.j = j; }

    public String label() { return j.optString("label", pkg); }
    public String apk() { return j.optString("apk"); }
    public String libDir() { return j.optString("lib"); }
    /** Paths of copied split APKs (App Bundle installs), or null. */
    public String[] splits() { return strs("splits"); }
    public String[] splitNames() { return strs("splitNames"); }

    private String[] strs(String k) {
        JSONArray a = j.optJSONArray(k);
        if (a == null || a.length() == 0) return null;
        String[] r = new String[a.length()];
        for (int i = 0; i < r.length; i++) r[i] = a.optString(i);
        return r;
    }

    public int sharedMode() { return j.optInt("sharedMode", 0); }
    public boolean xposed() { return j.optBoolean("xposed", false); }

    public JSONArray passthrough() {
        JSONArray a = j.optJSONArray("passthrough");
        return a == null ? new JSONArray() : a;
    }

    public FakeLocation fake() {
        JSONObject f = j.optJSONObject("fake");
        return f == null ? new FakeLocation() : FakeLocation.from(f);
    }

    public static final class FakeLocation {
        public boolean on;
        public double lat = -6.2088, lng = 106.8456, alt = 10, accuracy = 5;

        static FakeLocation from(JSONObject f) {
            FakeLocation r = new FakeLocation();
            r.on = f.optBoolean("on");
            r.lat = f.optDouble("lat", r.lat);
            r.lng = f.optDouble("lng", r.lng);
            r.alt = f.optDouble("alt", r.alt);
            r.accuracy = f.optDouble("acc", r.accuracy);
            return r;
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("on", on).put("lat", lat).put("lng", lng).put("alt", alt).put("acc", accuracy);
        }
    }
}
