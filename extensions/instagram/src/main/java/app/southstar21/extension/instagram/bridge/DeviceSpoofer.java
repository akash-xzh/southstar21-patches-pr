package app.southstar21.extension.instagram.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Process-wide Android device identity spoofer for cloned Instagram / Instagram Lite apps.
 *
 * Runs at Application.onCreate() before Instagram initializes so both Instagram's own
 * native Tigon traffic and InstagramBridge requests report the exact same spoofed device.
 *
 * Priority:
 *  1. Runtime override in SharedPreferences("ig_device_spoof") (via /device endpoint or broadcast)
 *  2. Build-time asset assets/device_spoof.json (written by A-Runner ApkCloner)
 *  3. Default for clones (*.c1, *.c2, ...): 1 device per 2 clones (batch_size = 2)
 *  4. Default for non-clone stock apps: real device (no spoofing)
 */
public final class DeviceSpoofer {
    private static final String TAG = "DeviceSpoofer";
    private static final String PREFS = "ig_device_spoof";
    private static final String ASSET_FILE = "device_spoof.json";
    private static final int DEFAULT_BATCH_SIZE = 2;

    private static final Pattern CLONE_NUM_RE = Pattern.compile("\\.c(\\d+)$");
    private static final AtomicBoolean APPLIED = new AtomicBoolean(false);

    private static volatile DeviceProfile activeProfile = null;
    private static volatile String activeMode = "auto";
    private static volatile int activeBatchSize = DEFAULT_BATCH_SIZE;
    private static volatile String activeSource = "none";

    public static final class DeviceProfile {
        public final String id;
        public final String label;
        public final String manufacturer;
        public final String brand;
        public final String model;
        public final String device;
        public final String product;
        public final String hardware;
        public final String board;
        public final String buildId;
        public final String fingerprint;
        public final int dpi;
        public final String resolution;

        public DeviceProfile(
                String id, String label, String manufacturer, String brand,
                String model, String device, String product, String hardware,
                String board, String buildId, String fingerprint,
                int dpi, String resolution) {
            this.id = id;
            this.label = label;
            this.manufacturer = manufacturer;
            this.brand = brand;
            this.model = model;
            this.device = device;
            this.product = product;
            this.hardware = hardware;
            this.board = board;
            this.buildId = buildId;
            this.fingerprint = fingerprint;
            this.dpi = dpi;
            this.resolution = resolution;
        }
    }

    public static final DeviceProfile[] PROFILES = new DeviceProfile[] {
        new DeviceProfile("galaxy_s24", "Samsung Galaxy S24", "samsung", "samsung", "SM-S921B", "e1s", "e1sxxx", "s5e9945", "s5e9945", "UP1A.231005.007", "samsung/e1sxxx/e1s:14/UP1A.231005.007/S921BXXU3AXFE:user/release-keys", 480, "1080x2340"),
        new DeviceProfile("pixel_9", "Google Pixel 9", "Google", "google", "Pixel 9", "tokay", "tokay", "tokay", "tokay", "AD1A.240905.004", "google/tokay/tokay:14/AD1A.240905.004/12196292:user/release-keys", 420, "1080x2424"),
        new DeviceProfile("oneplus_12", "OnePlus 12", "OnePlus", "OnePlus", "CPH2581", "OP5929L1", "CPH2581EEA", "qcom", "pineapple", "UKQ1.230924.001", "OnePlus/CPH2581EEA/OP5929L1:14/UKQ1.230924.001/U.183e3e4_1:user/release-keys", 480, "1440x3168"),
        new DeviceProfile("xiaomi_14", "Xiaomi 14", "Xiaomi", "Xiaomi", "23127PN0CG", "houji", "houji_global", "qcom", "pineapple", "UKQ1.230804.001", "Xiaomi/houji_global/houji:14/UKQ1.230804.001/V816.0.12.0.UNCMIXM:user/release-keys", 480, "1200x2670"),
        new DeviceProfile("galaxy_a55", "Samsung Galaxy A55", "samsung", "samsung", "SM-A556B", "a55x", "a55xnsxx", "s5e8845", "s5e8845", "UP1A.231005.007", "samsung/a55xnsxx/a55x:14/UP1A.231005.007/A556BXXU4AXF6:user/release-keys", 450, "1080x2340"),
        new DeviceProfile("pixel_8a", "Google Pixel 8a", "Google", "google", "Pixel 8a", "akita", "akita", "akita", "akita", "AP2A.240805.005", "google/akita/akita:14/AP2A.240805.005/12025142:user/release-keys", 420, "1080x2400"),
        new DeviceProfile("redmi_note_13_pro", "Redmi Note 13 Pro", "Xiaomi", "Redmi", "2312DRA50G", "garnet", "garnet_global", "qcom", "parrot", "UKQ1.231003.002", "Redmi/garnet_global/garnet:14/UKQ1.231003.002/V816.0.9.0.UNRMIXM:user/release-keys", 440, "1220x2712"),
        new DeviceProfile("realme_gt6", "Realme GT 6", "realme", "realme", "RMX3851", "RE5C97L1", "RMX3851EEA", "qcom", "cliffs", "UKQ1.230924.001", "realme/RMX3851EEA/RE5C97L1:14/UKQ1.230924.001/U.1924c2_1:user/release-keys", 450, "1264x2780"),
        new DeviceProfile("nothing_2a", "Nothing Phone (2a)", "Nothing", "Nothing", "A142", "Pacman", "PacmanEEA", "mt6886", "mt6886", "UP1A.231005.007", "Nothing/PacmanEEA/Pacman:14/UP1A.231005.007/2407091930:user/release-keys", 420, "1084x2412"),
        new DeviceProfile("moto_edge_50", "Motorola Edge 50 Pro", "motorola", "motorola", "motorola edge 50 pro", "eqe", "eqe_g", "qcom", "crow", "U2UMS34.29-38-1", "motorola/eqe_g/eqe:14/U2UMS34.29-38-1/91d42:user/release-keys", 446, "1220x2712"),
        new DeviceProfile("galaxy_s23", "Samsung Galaxy S23", "samsung", "samsung", "SM-S911B", "dm1q", "dm1qxxx", "qcom", "kalama", "UP1A.231005.007", "samsung/dm1qxxx/dm1q:14/UP1A.231005.007/S911BXXU6CXE1:user/release-keys", 480, "1080x2340"),
        new DeviceProfile("oneplus_nord4", "OnePlus Nord 4", "OnePlus", "OnePlus", "CPH2663", "OP5D2BL1", "CPH2663EEA", "qcom", "pineapple", "UKQ1.230924.001", "OnePlus/CPH2663EEA/OP5D2BL1:14/UKQ1.230924.001/U.188f01_1:user/release-keys", 450, "1240x2772"),
        new DeviceProfile("poco_x6_pro", "POCO X6 Pro", "Xiaomi", "POCO", "2311DRK48G", "duchamp", "duchamp_global", "mt6897", "mt6897", "UP1A.230905.011", "POCO/duchamp_global/duchamp:14/UP1A.230905.011/V816.0.10.0.UNLMIXM:user/release-keys", 446, "1220x2712"),
        new DeviceProfile("vivo_v30", "Vivo V30", "vivo", "vivo", "V2318", "PD2323", "PD2323F_EX", "qcom", "crow", "UP1A.231005.007", "vivo/PD2323F_EX/PD2323:14/UP1A.231005.007/compiler0618:user/release-keys", 450, "1260x2800"),
        new DeviceProfile("pixel_8", "Google Pixel 8", "Google", "google", "Pixel 8", "shiba", "shiba", "shiba", "shiba", "AP2A.240805.005", "google/shiba/shiba:14/AP2A.240805.005/12025142:user/release-keys", 420, "1080x2400"),
        new DeviceProfile("galaxy_a35", "Samsung Galaxy A35", "samsung", "samsung", "SM-A356B", "a35x", "a35xnsxx", "s5e8835", "s5e8835", "UP1A.231005.007", "samsung/a35xnsxx/a35x:14/UP1A.231005.007/A356BXXU2AXE4:user/release-keys", 450, "1080x2340"),
        new DeviceProfile("honor_200", "Honor 200", "HONOR", "HONOR", "ELI-NX9", "HNELI", "ELI-N29", "qcom", "crow", "HONORELI-N29", "HONOR/ELI-N29/HNELI:14/HONORELI-N29/8.0.0.132C431:user/release-keys", 435, "1200x2664"),
        new DeviceProfile("poco_f6", "POCO F6", "Xiaomi", "POCO", "24069PC21G", "peridot", "peridot_global", "qcom", "cliffs", "UKQ1.240116.001", "POCO/peridot_global/peridot:14/UKQ1.240116.001/V816.0.6.0.UNPMIXM:user/release-keys", 446, "1220x2712"),
        new DeviceProfile("oneplus_12r", "OnePlus 12R", "OnePlus", "OnePlus", "CPH2609", "OP5958L1", "CPH2609EEA", "qcom", "kalama", "UKQ1.230924.001", "OnePlus/CPH2609EEA/OP5958L1:14/UKQ1.230924.001/U.17a9e1_1:user/release-keys", 450, "1264x2780"),
        new DeviceProfile("realme_12_pro", "Realme 12 Pro+", "realme", "realme", "RMX3840", "RE58C2L1", "RMX3840EEA", "qcom", "parrot", "UKQ1.230924.001", "realme/RMX3840EEA/RE58C2L1:14/UKQ1.230924.001/U.17d8a3_1:user/release-keys", 420, "1080x2412"),
        new DeviceProfile("galaxy_s24_ultra", "Samsung Galaxy S24 Ultra", "samsung", "samsung", "SM-S928B", "e3q", "e3qxxx", "qcom", "pineapple", "UP1A.231005.007", "samsung/e3qxxx/e3q:14/UP1A.231005.007/S928BXXU3AXFE:user/release-keys", 480, "1440x3120"),
        new DeviceProfile("xiaomi_13t", "Xiaomi 13T", "Xiaomi", "Xiaomi", "2306EPN60G", "aristotle", "aristotle_global", "mt6895", "mt6895", "UP1A.230905.011", "Xiaomi/aristotle_global/aristotle:14/UP1A.230905.011/V816.0.8.0.UMFMIXM:user/release-keys", 446, "1220x2712"),
        new DeviceProfile("pixel_7a", "Google Pixel 7a", "Google", "google", "Pixel 7a", "lynx", "lynx", "lynx", "lynx", "AP2A.240805.005", "google/lynx/lynx:14/AP2A.240805.005/12025142:user/release-keys", 420, "1080x2400"),
        new DeviceProfile("moto_g84", "Motorola Moto G84", "motorola", "motorola", "moto g84 5G", "bangkk", "bangkk_g", "qcom", "holi", "U1TCS34.22-64-6", "motorola/bangkk_g/bangkk:14/U1TCS34.22-64-6/c4d1e:user/release-keys", 400, "1080x2400"),
        new DeviceProfile("nothing_2", "Nothing Phone (2)", "Nothing", "Nothing", "A065", "Pong", "PongEEA", "qcom", "taro", "UKQ1.231207.002", "Nothing/PongEEA/Pong:14/UKQ1.231207.002/2406151412:user/release-keys", 420, "1080x2412"),
        new DeviceProfile("galaxy_a54", "Samsung Galaxy A54", "samsung", "samsung", "SM-A546B", "a54x", "a54xnsxx", "s5e8835", "s5e8835", "UP1A.231005.007", "samsung/a54xnsxx/a54x:14/UP1A.231005.007/A546BXXU8CXE4:user/release-keys", 450, "1080x2340"),
        new DeviceProfile("oneplus_11", "OnePlus 11", "OnePlus", "OnePlus", "CPH2449", "OP594DL1", "CPH2449EEA", "qcom", "kalama", "UKQ1.230924.001", "OnePlus/CPH2449EEA/OP594DL1:14/UKQ1.230924.001/U.16a2b1_1:user/release-keys", 480, "1440x3216"),
        new DeviceProfile("vivo_x100", "Vivo X100", "vivo", "vivo", "V2308", "PD2309", "PD2309F_EX", "mt6989", "mt6989", "UP1A.231005.007", "vivo/PD2309F_EX/PD2309:14/UP1A.231005.007/compiler0712:user/release-keys", 452, "1260x2800"),
        new DeviceProfile("galaxy_m55", "Samsung Galaxy M55", "samsung", "samsung", "SM-M556B", "m55q", "m55qnsxx", "qcom", "waipio", "UP1A.231005.007", "samsung/m55qnsxx/m55q:14/UP1A.231005.007/M556BXXU2AXE1:user/release-keys", 420, "1080x2400"),
        new DeviceProfile("pixel_7", "Google Pixel 7", "Google", "google", "Pixel 7", "panther", "panther", "panther", "panther", "AP2A.240805.005", "google/panther/panther:14/AP2A.240805.005/12025142:user/release-keys", 420, "1080x2400"),
        new DeviceProfile("oneplus_nord_ce4", "OnePlus Nord CE4", "OnePlus", "OnePlus", "CPH2613", "OP5CF9L1", "CPH2613IN", "qcom", "crow", "UKQ1.230924.001", "OnePlus/CPH2613IN/OP5CF9L1:14/UKQ1.230924.001/U.18c3a2_1:user/release-keys", 420, "1080x2412"),
        new DeviceProfile("galaxy_zflip6", "Samsung Galaxy Z Flip6", "samsung", "samsung", "SM-F741B", "b6q", "b6qxxx", "qcom", "pineapple", "UP1A.231005.007", "samsung/b6qxxx/b6q:14/UP1A.231005.007/F741BXXU1AXF9:user/release-keys", 425, "1080x2640"),
    };

    private DeviceSpoofer() {}

    /** Applies the resolved device profile to android.os.Build once at process startup. */
    public static void apply(Context context) {
        if (context == null) return;
        if (!APPLIED.compareAndSet(false, true)) return;
        try {
            DeviceProfile p = resolveProfile(context);
            activeProfile = p;
            if (p != null) {
                patchBuildFields(p);
                Log.i(TAG, "Spoofed " + context.getPackageName() + " -> " + p.label
                        + " (" + p.model + ") [src=" + activeSource + ", mode=" + activeMode + "]");
            } else {
                Log.i(TAG, "Real device mode for " + context.getPackageName()
                        + " [src=" + activeSource + ", mode=" + activeMode + "]");
            }
        } catch (Throwable t) {
            Log.w(TAG, "DeviceSpoofer apply error: " + t.getMessage());
        }
    }

    public static DeviceProfile getActiveProfile() {
        return activeProfile;
    }

    public static boolean isSpoofed() {
        return activeProfile != null;
    }

    public static String activeId() {
        DeviceProfile p = activeProfile;
        return p != null ? p.id : "real";
    }

    public static String activeLabel() {
        DeviceProfile p = activeProfile;
        return p != null ? p.label : (Build.MANUFACTURER + " " + Build.MODEL);
    }

    public static String formatUserAgent(String appVer) {
        DeviceProfile p = activeProfile;
        if (p == null) {
            return "Instagram " + appVer + " Android ("
                    + Build.VERSION.SDK_INT + "/" + Build.VERSION.RELEASE
                    + "; 420dpi; 1080x2400; "
                    + Build.MANUFACTURER + "; " + Build.MODEL + "; "
                    + Build.DEVICE + "; " + Build.HARDWARE + "; en_US)";
        }
        return "Instagram " + appVer + " Android ("
                + Build.VERSION.SDK_INT + "/" + Build.VERSION.RELEASE
                + "; " + p.dpi + "dpi; " + p.resolution + "; "
                + p.manufacturer + "; " + p.model + "; "
                + p.device + "; " + p.hardware + "; en_US)";
    }

    public static int parseCloneNumber(String pkg) {
        if (pkg == null) return -1;
        Matcher m = CLONE_NUM_RE.matcher(pkg);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    public static DeviceProfile findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (DeviceProfile p : PROFILES) {
            if (p.id.equalsIgnoreCase(id)) return p;
        }
        return null;
    }

    public static DeviceProfile profileForClone(int cloneNum, int batchSize) {
        int bs = Math.max(1, batchSize);
        int idx = Math.max(0, (cloneNum - 1) / bs) % PROFILES.length;
        return PROFILES[idx];
    }

    private static DeviceProfile resolveProfile(Context ctx) {
        String pkg = ctx.getPackageName();
        int cloneNum = parseCloneNumber(pkg);

        // 1. Runtime override in SharedPreferences
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String mode = sp.getString("mode", "");
            if (mode != null && !mode.isEmpty()) {
                activeSource = "prefs";
                activeMode = mode;
                int bs = sp.getInt("batch_size", DEFAULT_BATCH_SIZE);
                activeBatchSize = Math.max(1, bs);
                if ("real".equalsIgnoreCase(mode)) {
                    return null;
                }
                if ("preset".equalsIgnoreCase(mode)) {
                    String pid = sp.getString("profile_id", "");
                    DeviceProfile found = findById(pid);
                    if (found != null) return found;
                }
                if ("batch".equalsIgnoreCase(mode)) {
                    int n = cloneNum > 0 ? cloneNum : 1;
                    return profileForClone(n, activeBatchSize);
                }
            }
        } catch (Throwable ignored) {}

        // 2. Build-time asset assets/device_spoof.json (injected by ApkCloner)
        try {
            JSONObject cfg = readAssetConfig(ctx);
            if (cfg != null) {
                String mode = cfg.optString("mode", "");
                if (!mode.isEmpty()) {
                    activeSource = "asset";
                    activeMode = mode;
                    int bs = cfg.optInt("batch_size", DEFAULT_BATCH_SIZE);
                    activeBatchSize = Math.max(1, bs);
                    if ("real".equalsIgnoreCase(mode)) {
                        return null;
                    }
                    if ("preset".equalsIgnoreCase(mode)) {
                        DeviceProfile found = findById(cfg.optString("profile_id", ""));
                        if (found != null) return found;
                    }
                    if ("batch".equalsIgnoreCase(mode)) {
                        int n = cloneNum > 0 ? cloneNum : 1;
                        return profileForClone(n, activeBatchSize);
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 3. Automatic default: clones (*.c1, *.c2, ...) get 1 device per 2 clones; stock app stays real.
        activeBatchSize = DEFAULT_BATCH_SIZE;
        if (cloneNum > 0) {
            activeSource = "default_clone";
            activeMode = "batch";
            return profileForClone(cloneNum, DEFAULT_BATCH_SIZE);
        }
        activeSource = "default_stock";
        activeMode = "real";
        return null;
    }

    private static JSONObject readAssetConfig(Context ctx) {
        try (InputStream is = ctx.getAssets().open(ASSET_FILE)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
            return new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Saves a runtime device configuration; takes effect on next process start (also updates activeProfile in memory). */
    public static JSONObject saveConfig(Context ctx, String mode, String profileId, int batchSize) throws Exception {
        if (ctx == null) return new JSONObject().put("ok", false).put("error", "no context");
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.US);
        if ("auto".equals(m) || "clear".equals(m) || m.isEmpty()) {
            ed.clear().commit();
        } else {
            ed.putString("mode", m);
            if (profileId != null && !profileId.isEmpty()) {
                ed.putString("profile_id", profileId.trim());
            } else {
                ed.remove("profile_id");
            }
            if (batchSize > 0) {
                ed.putInt("batch_size", batchSize);
            }
            ed.commit();
        }
        // Re-resolve immediately so /device and userAgent() reflect the change,
        // and patch Build fields best-effort (full restart recommended for native libs).
        DeviceProfile next = resolveProfile(ctx);
        activeProfile = next;
        if (next != null) {
            patchBuildFields(next);
        }
        return statusJson(ctx, false).put("restart_recommended", true);
    }

    public static JSONObject statusJson(Context ctx, boolean includePresets) throws Exception {
        JSONObject j = new JSONObject();
        DeviceProfile p = activeProfile;
        j.put("ok", true);
        j.put("package", ctx != null ? ctx.getPackageName() : "");
        j.put("clone_num", ctx != null ? parseCloneNumber(ctx.getPackageName()) : -1);
        j.put("spoofed", p != null);
        j.put("mode", activeMode);
        j.put("source", activeSource);
        j.put("batch_size", activeBatchSize);
        j.put("id", p != null ? p.id : "real");
        j.put("label", activeLabel());
        j.put("manufacturer", p != null ? p.manufacturer : Build.MANUFACTURER);
        j.put("brand", p != null ? p.brand : Build.BRAND);
        j.put("model", p != null ? p.model : Build.MODEL);
        j.put("device", p != null ? p.device : Build.DEVICE);
        j.put("hardware", p != null ? p.hardware : Build.HARDWARE);
        j.put("dpi", p != null ? p.dpi : 420);
        j.put("resolution", p != null ? p.resolution : "1080x2400");
        j.put("build_model_now", Build.MODEL);
        j.put("build_manufacturer_now", Build.MANUFACTURER);
        if (includePresets) {
            JSONArray arr = new JSONArray();
            for (DeviceProfile pr : PROFILES) {
                arr.put(new JSONObject()
                        .put("id", pr.id)
                        .put("label", pr.label)
                        .put("model", pr.model)
                        .put("manufacturer", pr.manufacturer));
            }
            j.put("presets", arr);
        }
        return j;
    }

    private static void patchBuildFields(DeviceProfile p) {
        setStaticString(Build.class, "MANUFACTURER", p.manufacturer);
        setStaticString(Build.class, "BRAND", p.brand);
        setStaticString(Build.class, "MODEL", p.model);
        setStaticString(Build.class, "DEVICE", p.device);
        setStaticString(Build.class, "PRODUCT", p.product);
        setStaticString(Build.class, "HARDWARE", p.hardware);
        setStaticString(Build.class, "BOARD", p.board);
        setStaticString(Build.class, "FINGERPRINT", p.fingerprint);
        setStaticString(Build.class, "ID", p.buildId);
        setStaticString(Build.class, "DISPLAY", p.buildId);
        setStaticString(Build.class, "TAGS", "release-keys");
        setStaticString(Build.class, "TYPE", "user");
    }

    private static void setStaticString(Class<?> cls, String fieldName, String value) {
        if (value == null || value.isEmpty()) return;
        try {
            Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(null, value);
        } catch (Throwable ignored) {}
    }
}
