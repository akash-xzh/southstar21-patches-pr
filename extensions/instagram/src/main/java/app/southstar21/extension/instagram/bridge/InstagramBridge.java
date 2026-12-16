package app.southstar21.extension.instagram.bridge;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("unused")
public final class InstagramBridge {
    private static final String TAG = "InstagramBridge";
    private static final int[] PORTS_MAIN = {48913, 48915, 48917, 48919};
    private static final int[] PORTS_CLONE = {48915, 48917, 48919, 48913};
    private static final int[] PORTS_LITE_MAIN = {
            48918, 48920, 48922, 48924, 48926, 48928,
            48930, 48932, 48934, 48936, 48938, 48940,
            48942, 48944, 48946, 48948, 48950, 48952,
            48954, 48956, 48958, 48960, 48962, 48964
    };
    private static final int[] PORTS_LITE_CLONE = {
            48920, 48922, 48924, 48926, 48928, 48930,
            48932, 48934, 48936, 48938, 48940, 48942,
            48944, 48946, 48948, 48950, 48952, 48954,
            48956, 48958, 48960, 48962, 48964, 48918
    };
    private static final String IG_API = "https://i.instagram.com/api/v1";
    private static final String IG_APP_ID = "567067343352427";
    private static final String SHORTCODE_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final ExecutorService EXEC = Executors.newCachedThreadPool();
    private static volatile int boundPort = 48913;
    private static volatile int androidUserId = 0;
    private static volatile ServerSocket activeServer;
    private static volatile String cachedUsername = "";
    private static volatile Context appContext;
    private static volatile String capturedBearer;
    private static volatile String capturedMid;
    private static volatile boolean litePrefsLoaded = false;
    private static final java.util.concurrent.ConcurrentHashMap<String, String> capturedHeaders =
            new java.util.concurrent.ConcurrentHashMap<>();

    // Native Instagram SyncHttpService + Tigon state
    private static volatile java.lang.reflect.Method syncSendMethod;
    private static volatile Class<?> syncReqClass;
    private static volatile Class<?> igReqClass;
    private static volatile Class<?> headerClass;
    private static volatile Object capturedPolicy;
    private static volatile Integer capturedMethodGet;
    private static volatile Integer capturedMethodPost;

    private InstagramBridge() {}

    public static void captureSyncRequest(Object syncReq) {
        if (syncReq == null) return;
        try {
            if (syncSendMethod == null) {
                Class<?> reqCls = syncReq.getClass();
                syncReqClass = reqCls;
                StackTraceElement[] st = Thread.currentThread().getStackTrace();
                for (int i = 0; i < st.length; i++) {
                    if (InstagramBridge.class.getName().equals(st[i].getClassName())
                            && "captureSyncRequest".equals(st[i].getMethodName())
                            && i + 1 < st.length) {
                        Class<?> syncCls = Class.forName(st[i + 1].getClassName(), false, reqCls.getClassLoader());
                        for (java.lang.reflect.Method m : syncCls.getDeclaredMethods()) {
                            if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                                    && m.getParameterTypes().length == 1
                                    && m.getParameterTypes()[0] == reqCls) {
                                m.setAccessible(true);
                                syncSendMethod = m;
                                break;
                            }
                        }
                        break;
                    }
                }
            }
            Object igReq = null;
            Object policy = null;
            for (java.lang.reflect.Field f : syncReq.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object v = f.get(syncReq);
                if (v == null) continue;
                String fn = f.getType().getName();
                if (fn.startsWith("java.") || fn.equals("boolean")) continue;
                if (hasUriField(v)) igReq = v;
                else if (hasStringField(v, "i.instagram.com") || v.getClass().getDeclaredFields().length > 10) policy = v;
            }
            if (igReq != null && policy != null) {
                captureNativeRequest(igReq, policy);
            }
        } catch (Throwable ignored) {}
    }

    public static void captureNativeRequest(Object igReq, Object policy) {
        if (igReq == null || policy == null) return;
        try {
            if (capturedPolicy == null) capturedPolicy = policy;
            if (igReqClass == null) igReqClass = igReq.getClass();
            String uriStr = null;
            Integer methodInt = null;
            Object bodyObj = null;
            java.util.List<?> hdrs = null;
            for (java.lang.reflect.Field f : igReq.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object v = f.get(igReq);
                if (v == null) continue;
                if (v instanceof java.net.URI && uriStr == null) {
                    uriStr = v.toString();
                } else if (v instanceof Integer && methodInt == null && !java.lang.reflect.Modifier.isPublic(f.getModifiers()) == false) {
                    if (java.lang.reflect.Modifier.isFinal(f.getModifiers())) methodInt = (Integer) v;
                } else if (v instanceof java.util.List) {
                    hdrs = (java.util.List<?>) v;
                } else if (f.getType().isInterface() && hasInputStreamMethod(f.getType())) {
                    bodyObj = v;
                }
            }
            if (hdrs != null && !hdrs.isEmpty() && headerClass == null) {
                Object first = hdrs.get(0);
                if (first != null) headerClass = first.getClass();
            }
            if (uriStr != null && uriStr.contains("instagram.com/api/v1/")) {
                boolean isFeed = uriStr.contains("/feed/timeline");
                boolean hasCacheKey = hasNonNullPublicString(policy);
                if (capturedPolicy == null || (!isFeed && !hasCacheKey)) {
                    capturedPolicy = policy;
                }
                if (methodInt != null) {
                    if (bodyObj == null && capturedMethodGet == null) capturedMethodGet = methodInt;
                    if (bodyObj != null && capturedMethodPost == null) capturedMethodPost = methodInt;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean hasNonNullPublicString(Object o) {
        for (java.lang.reflect.Field f : o.getClass().getDeclaredFields()) {
            int mod = f.getModifiers();
            if (!java.lang.reflect.Modifier.isStatic(mod)
                    && !java.lang.reflect.Modifier.isFinal(mod)
                    && f.getType() == String.class) {
                try {
                    f.setAccessible(true);
                    if (f.get(o) != null) return true;
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private static boolean hasUriField(Object o) {
        for (java.lang.reflect.Field f : o.getClass().getDeclaredFields()) {
            if (f.getType() == java.net.URI.class) return true;
        }
        return false;
    }

    private static boolean hasStringField(Object o, String sub) {
        return false;
    }

    private static boolean hasInputStreamMethod(Class<?> cls) {
        for (java.lang.reflect.Method m : cls.getMethods()) {
            if (m.getParameterTypes().length == 0 && m.getReturnType() == InputStream.class) return true;
        }
        return false;
    }

    public static void captureHeader(String name, String value) {
        if (name == null || value == null || value.isEmpty()) return;
        if ("Authorization".equalsIgnoreCase(name)) {
            captureToken(value);
            return;
        }
        if ("X-MID".equalsIgnoreCase(name)) {
            capturedMid = value;
        }
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.equals("user-agent")
                || lower.startsWith("x-ig-")
                || lower.startsWith("ig-")
                || lower.startsWith("x-bloks-")
                || lower.equals("accept-language")
                || lower.equals("x-fb-connection-type")) {
            capturedHeaders.put(name, value);
        }
    }

    public static void captureToken(String token) {
        if (token != null && token.startsWith("Bearer IGT:2:") && token.length() > 20) {
            if (!token.equals(capturedBearer)) {
                capturedBearer = token;
                Context ctx = appContext;
                if (ctx != null) {
                    try {
                        ctx.getSharedPreferences("ig_bridge_cache", Context.MODE_PRIVATE)
                                .edit().putString("bearer", token).apply();
                    } catch (Throwable ignored) {}
                }
            }
        }
    }

    /** Starts the bridge from an activity and asks for the foreground service that keeps it alive. */
    public static void install(Activity activity) {
        if (activity == null) return;
        install((Context) activity);
        BridgeService.start(activity.getApplicationContext());
    }

    public static void install(Context context) {
        if (context != null && appContext == null) {
            appContext = context.getApplicationContext();
        }
        startServer();
    }

    private static final AtomicBoolean LIFECYCLE_REGISTERED = new AtomicBoolean(false);

    /** Starts the bridge and the keep-alive service from a plain context (Instagram Lite's hook). */
    public static void installAndKeepAlive(Context context) {
        if (context == null) return;
        install(context);
        BridgeService.start(context.getApplicationContext());
        // On Android 12+, starting a foreground service from Application.onCreate can be rejected
        // if the process started in the background (common for clones & Work Profile). Register
        // an ActivityLifecycleCallbacks so BridgeService also starts once any Activity is resumed.
        if (context instanceof android.app.Application && LIFECYCLE_REGISTERED.compareAndSet(false, true)) {
            ((android.app.Application) context).registerActivityLifecycleCallbacks(
                    new android.app.Application.ActivityLifecycleCallbacks() {
                        @Override public void onActivityCreated(Activity a, android.os.Bundle b) {}
                        @Override public void onActivityStarted(Activity a) {}
                        @Override public void onActivityResumed(Activity a) {
                            if (!BridgeService.isRunning()) {
                                BridgeService.start(a.getApplicationContext());
                            }
                        }
                        @Override public void onActivityPaused(Activity a) {}
                        @Override public void onActivityStopped(Activity a) {}
                        @Override public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) {}
                        @Override public void onActivityDestroyed(Activity a) {}
                    });
        }
    }

    public static boolean isLiteBridgeApp(Context ctx) {
        if (ctx == null) return false;
        String pkg = ctx.getPackageName();
        if ("com.instagram.lite".equals(pkg) || (pkg != null && pkg.startsWith("com.instagram.lite."))) {
            return true;
        }
        if ("com.instagram.android".equals(pkg)) return false;
        try {
            Class.forName("com.facebook.lite.ClientApplicationSplittedShell", false, ctx.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isLiteApp() {
        return isLiteBridgeApp(appContext);
    }

    public static int getBoundPort() {
        return boundPort;
    }

    public static String getCachedUsername() {
        return cachedUsername;
    }

    public static String resolveUsernameForNotification() {
        if (cachedUsername != null && !cachedUsername.isEmpty()) return cachedUsername;
        try {
            JSONObject sc = handleSelfCheck();
            if (sc != null && sc.optBoolean("ok", false)) {
                String u = sc.optString("username", "").trim();
                if (!u.isEmpty()) {
                    cachedUsername = u;
                    return u;
                }
            }
        } catch (Throwable ignored) {}
        return cachedUsername;
    }

    public static void stopServer() {
        STARTED.set(false);
        ServerSocket s = activeServer;
        activeServer = null;
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private static void startServer() {
        androidUserId = android.os.Process.myUid() / 100000;
        if (!STARTED.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            int[] candidates = isLiteApp()
                    ? (androidUserId == 0 ? PORTS_LITE_MAIN : PORTS_LITE_CLONE)
                    : (androidUserId == 0 ? PORTS_MAIN : PORTS_CLONE);
            ServerSocket server = null;
            for (int p : candidates) {
                try {
                    server = new ServerSocket(p, 16, InetAddress.getByName("127.0.0.1"));
                    boundPort = p;
                    break;
                } catch (Throwable ignored) {}
            }
            if (server == null) {
                STARTED.set(false);
                Log.e(TAG, "No free port available");
                return;
            }
            activeServer = server;
            try (ServerSocket s = server) {
                Log.i(TAG, "Listening on 127.0.0.1:" + boundPort + " (user=" + androidUserId + ")");
                while (STARTED.get()) {
                    Socket client = s.accept();
                    EXEC.submit(() -> handleClient(client));
                }
            } catch (Throwable ex) {
                if (STARTED.get()) {
                    Log.e(TAG, "Server failed", ex);
                }
            } finally {
                activeServer = null;
                STARTED.set(false);
            }
        }, "ig-bridge-http");
        t.setDaemon(true);
        t.start();
    }

    private static void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(45000);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String reqLine = reader.readLine();
            if (reqLine == null || reqLine.isEmpty()) return;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                // drain headers
            }
            String[] parts = reqLine.split(" ");
            String target = parts.length > 1 ? parts[1] : "/";
            int qIdx = target.indexOf('?');
            String path = qIdx >= 0 ? target.substring(0, qIdx) : target;
            Map<String, String> params = parseQuery(qIdx >= 0 ? target.substring(qIdx + 1) : "");

            JSONObject respJson;
            int httpStatus = 200;
            try {
                if ("/ping".equals(path)) {
                    AuthInfo a = findAuth();
                    respJson = new JSONObject()
                            .put("ok", true)
                            .put("bridge", isLiteApp() ? "instagram_lite" : "instagram")
                            .put("package", appContext != null ? appContext.getPackageName() : "")
                            .put("android_user", androidUserId)
                            .put("port", boundPort)
                            .put("transport", nativeVerified ? "native_tigon" : "httpurlconnection")
                            .put("my_uid", a != null ? a.myUid : "");
                } else if ("/auth_check".equals(path)) {
                    respJson = handleAuthCheck();
                } else if ("/self_check".equals(path)) {
                    respJson = handleSelfCheck();
                } else if ("/profile".equals(path)) {
                    respJson = handleProfile(params);
                } else if ("/follow".equals(path)) {
                    respJson = handleFollow(params);
                } else if ("/like".equals(path)) {
                    respJson = handleLike(params);
                } else if ("/browse".equals(path)) {
                    respJson = handleBrowse(params);
                } else if ("/following".equals(path)) {
                    respJson = handleFollowing(params);
                } else if ("/lite_diag".equals(path)) {
                    respJson = handleLiteDiag();
                } else {
                    httpStatus = 404;
                    respJson = new JSONObject().put("ok", false).put("error", "unknown endpoint: " + path);
                }
            } catch (Throwable ex) {
                httpStatus = 500;
                Throwable root = ex;
                while (root.getCause() != null && root.getMessage() == null) root = root.getCause();
                Log.e(TAG, "Request failed: " + target, root);
                respJson = new JSONObject()
                        .put("ok", false)
                        .put("error", root.getClass().getSimpleName() + ": " + String.valueOf(root.getMessage()));
            }

            byte[] body = respJson.toString().getBytes(StandardCharsets.UTF_8);
            String hdr = "HTTP/1.1 " + httpStatus + " OK\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            OutputStream out = s.getOutputStream();
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    private static final class AuthInfo {
        String bearer;
        String myUid;
        String prefFile;
    }

    private static AuthInfo findAuth() {
        Context ctx = appContext;
        if (ctx != null && !litePrefsLoaded && isLiteBridgeApp(ctx)) {
            litePrefsLoaded = true;
            populateLiteDeviceHeaders(ctx);
            if (capturedMid == null || capturedMid.isEmpty()) {
                try { scanDirForLiteHeaders(ctx.getFilesDir(), 0); } catch (Throwable ignored) {}
            }
        }
        String live = capturedBearer;
        if (live != null && live.startsWith("Bearer IGT:2:") && live.length() > 20) {
            AuthInfo info = new AuthInfo();
            info.bearer = live;
            info.prefFile = "memory_hook";
            info.myUid = extractUidFromIgt(live);
            return info;
        }
        if (ctx == null) return null;
        try {
            String cached = ctx.getSharedPreferences("ig_bridge_cache", Context.MODE_PRIVATE)
                    .getString("bearer", null);
            if (cached != null && cached.startsWith("Bearer IGT:2:") && cached.length() > 20) {
                capturedBearer = cached;
                AuthInfo info = new AuthInfo();
                info.bearer = cached;
                info.prefFile = "ig_bridge_cache";
                info.myUid = extractUidFromIgt(cached);
                return info;
            }
        } catch (Throwable ignored) {}
        File prefsDir = new File(ctx.getApplicationInfo().dataDir, "shared_prefs");
        File[] files = prefsDir.listFiles((d, name) -> name.endsWith(".xml"));
        if (files == null) return null;

        // Prefer AuthHeaderPrefs first
        java.util.Arrays.sort(files, (a, b) -> {
            boolean aAuth = a.getName().contains("AuthHeader");
            boolean bAuth = b.getName().contains("AuthHeader");
            if (aAuth != bAuth) return aAuth ? -1 : 1;
            return a.getName().compareTo(b.getName());
        });

        java.util.List<String> debugPrefs = new java.util.ArrayList<>();
        for (File f : files) {
            String prefName = f.getName().substring(0, f.getName().length() - 4);
            try {
                SharedPreferences sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                Map<String, ?> all = sp.getAll();
                if (prefName.toLowerCase().contains("auth") || prefName.toLowerCase().contains("session")) {
                    debugPrefs.add(prefName + ":" + all.keySet());
                }
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    Object v = e.getValue();
                    if (!(v instanceof String)) continue;
                    String s = ((String) v).trim();
                    int idx = s.indexOf("IGT:2:");
                    if (idx >= 0) {
                        String token = s.startsWith("Bearer ") ? s : ("Bearer " + s.substring(idx));
                        AuthInfo info = new AuthInfo();
                        info.bearer = token.trim();
                        info.prefFile = prefName + "#" + e.getKey();
                        info.myUid = extractUidFromIgt(info.bearer);
                        return info;
                    }
                    // Instagram often stores the raw Base64 JSON without the "Bearer IGT:2:" prefix
                    if (s.startsWith("eyJ") && s.length() > 30) {
                        try {
                            byte[] decoded = Base64.decode(s, Base64.DEFAULT);
                            String jsonStr = new String(decoded, StandardCharsets.UTF_8);
                            if (jsonStr.contains("ds_user_id") || jsonStr.contains("sessionid")) {
                                AuthInfo info = new AuthInfo();
                                info.bearer = "Bearer IGT:2:" + s;
                                info.prefFile = prefName + "#" + e.getKey();
                                info.myUid = extractUidFromIgt(info.bearer);
                                return info;
                            }
                        } catch (Throwable ignored) {}
                    }
                    // Fallback: raw sessionid cookie value in SharedPreferences (e.g. Instagram Lite)
                    if (s.contains("sessionid=") && s.length() > 20) {
                        AuthInfo info = new AuthInfo();
                        info.bearer = "Cookie:" + s;
                        info.prefFile = prefName + "#" + e.getKey();
                        info.myUid = extractCookieParam(s, "ds_user_id");
                        return info;
                    }
                }
            } catch (Throwable ignored) {}
        }
        // Fallback: WebView CookieManager (Instagram Lite / Bloks WebView sessions)
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            if (cm != null) {
                String[] urls = {"https://i.instagram.com/", "https://www.instagram.com/", "https://instagram.com/"};
                for (String u : urls) {
                    String ck = cm.getCookie(u);
                    if (ck != null && ck.contains("sessionid=")) {
                        AuthInfo info = new AuthInfo();
                        info.bearer = "Cookie:" + ck;
                        info.prefFile = "cookie_manager:" + u;
                        info.myUid = extractCookieParam(ck, "ds_user_id");
                        return info;
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (debugPrefs.isEmpty()) {
            for (File f : files) {
                debugPrefs.add(f.getName());
            }
        }
        // Fallback: scan dataDir/files (Instagram Lite stores session/prefs in files/PropertiesStore* or light_prefs)
        try {
            File filesDir = ctx.getFilesDir();
            AuthInfo fromFiles = scanDirForAuth(filesDir, 0);
            if (fromFiles != null) return fromFiles;
        } catch (Throwable ignored) {}
        lastDebugPrefs = debugPrefs.toString();
        return null;
    }

    private static AuthInfo scanDirForAuth(File dir, int depth) {
        if (dir == null || !dir.isDirectory() || depth > 2) return null;
        File[] children = dir.listFiles();
        if (children == null) return null;
        for (File f : children) {
            if (f.isDirectory()) {
                AuthInfo sub = scanDirForAuth(f, depth + 1);
                if (sub != null) return sub;
            } else if (f.isFile() && f.length() > 16 && f.length() < 524288) {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                    byte[] raw = new byte[(int) f.length()];
                    int off = 0, n;
                    while (off < raw.length && (n = fis.read(raw, off, raw.length - off)) > 0) off += n;
                    String txt = new String(raw, 0, off, StandardCharsets.ISO_8859_1);
                    int idx = txt.indexOf("IGT:2:");
                    if (idx >= 0) {
                        String tok = extractTokenAt(txt, idx);
                        if (tok.length() > 25) {
                            extractLiteHeaders(txt);
                            AuthInfo info = new AuthInfo();
                            info.bearer = "Bearer " + tok;
                            info.prefFile = "file:" + f.getName();
                            info.myUid = extractUidFromIgt(info.bearer);
                            return info;
                        }
                    }
                    int sidx = txt.indexOf("sessionid=");
                    if (sidx >= 0) {
                        String ck = extractCookieLineAt(txt, sidx);
                        if (ck.length() > 20) {
                            AuthInfo info = new AuthInfo();
                            info.bearer = "Cookie:" + ck;
                            info.prefFile = "file:" + f.getName();
                            info.myUid = extractCookieParam(ck, "ds_user_id");
                            return info;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static void populateLiteDeviceHeaders(Context ctx) {
        if (ctx == null) return;
        try {
            String[] prefNames = {"com.instagram.lite", ctx.getPackageName()};
            for (String pn : prefNames) {
                if (pn == null || pn.isEmpty()) continue;
                SharedPreferences sp = ctx.getSharedPreferences(pn, Context.MODE_PRIVATE);
                String devId = sp.getString("device_id", "").trim();
                String famId = sp.getString("secure_family_device_id", "").trim();
                if (!devId.isEmpty()) capturedHeaders.putIfAbsent("X-IG-Device-ID", devId);
                if (!famId.isEmpty()) capturedHeaders.putIfAbsent("X-IG-Family-Device-ID", famId);
            }
            String androidId = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
            if (androidId != null && !androidId.isEmpty()) {
                capturedHeaders.putIfAbsent("X-IG-Android-ID", "android-" + androidId);
            }
        } catch (Throwable ignored) {}
    }

    private static void scanDirForLiteHeaders(File dir, int depth) {
        if (dir == null || !dir.isDirectory() || depth > 2) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) {
                scanDirForLiteHeaders(f, depth + 1);
            } else if (f.isFile() && f.getName().contains("PropertiesStore") && f.length() > 16 && f.length() < 524288) {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                    byte[] raw = new byte[(int) f.length()];
                    int off = 0, n;
                    while (off < raw.length && (n = fis.read(raw, off, raw.length - off)) > 0) off += n;
                    extractLiteHeaders(new String(raw, 0, off, StandardCharsets.ISO_8859_1));
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void extractLiteHeaders(String txt) {
        if (txt == null || txt.isEmpty()) return;
        try {
            // PropertiesStore_v02 stores JSON objects like {"is_secure":"true","value":"...","name":"x-mid"}
            // where "value" appears BEFORE "name" inside the same {...} object.
            String[][] targets = {
                {"x-mid", "X-MID"},
                {"x-ig-www-claim", "X-IG-WWW-Claim"},
                {"ig-u-rur", "IG-U-RUR"},
                {"ig-u-shbid", "IG-U-SHBID"},
                {"ig-u-shbts", "IG-U-SHBTS"},
                {"ig-u-ig-direct-region-hint", "IG-U-IG-DIRECT-REGION-HINT"},
                {"ig-u-ds-user-id", "IG-U-DS-USER-ID"}
            };
            String low = txt.toLowerCase(java.util.Locale.US);
            for (String[] pair : targets) {
                String needle = "\"name\":\"" + pair[0] + "\"";
                int pos = low.indexOf(needle);
                if (pos < 0) continue;
                int objStart = txt.lastIndexOf('{', pos);
                int objEnd = txt.indexOf('}', pos);
                if (objStart < 0 || objEnd <= objStart || (objEnd - objStart) > 512) continue;
                String obj = txt.substring(objStart, objEnd + 1);
                int vIdx = obj.indexOf("\"value\":\"");
                if (vIdx < 0) continue;
                int vStart = vIdx + 9;
                int vEnd = obj.indexOf('"', vStart);
                if (vEnd > vStart && vEnd - vStart < 256) {
                    String val = obj.substring(vStart, vEnd).trim();
                    if (!val.isEmpty()) {
                        if ("X-MID".equals(pair[1])) {
                            capturedMid = val;
                        }
                        capturedHeaders.put(pair[1], val);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static String extractTokenAt(String txt, int start) {
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < txt.length() && sb.length() < 1024; i++) {
            char c = txt.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == ':' || c == '+' || c == '/' || c == '=' || c == '-' || c == '_') {
                sb.append(c);
            } else {
                break;
            }
        }
        return sb.toString();
    }

    private static String extractCookieLineAt(String txt, int start) {
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < txt.length() && sb.length() < 1024; i++) {
            char c = txt.charAt(i);
            if (c >= 32 && c < 127 && c != '"' && c != '\'' && c != '<' && c != '>') {
                sb.append(c);
            } else {
                break;
            }
        }
        return sb.toString().trim();
    }

    private static JSONObject handleBrowse(Map<String, String> params) throws Exception {
        AuthInfo auth = requireAuth();
        int reelsToScroll = parseInt(params.get("reels"), 2);
        if (reelsToScroll < 1) reelsToScroll = 1;
        if (reelsToScroll > 4) reelsToScroll = 4;
        java.util.Random rng = new java.util.Random();

        // 1. Refresh Search / Explore feed
        String exploreSession = newUuid();
        pendingNavChain = "XNavChainingStart->Instagram_MainFeedFragment->Instagram_ExploreFragment";
        HttpResult expRes;
        try {
            expRes = request(auth, "GET",
                    IG_API + "/discover/topical_explore/?is_prefetch=false&omit_cover_media=true&use_sectional_payload=true&timezone_offset=21600&session_id="
                            + URLEncoder.encode(exploreSession, "UTF-8") + "&include_fixed_destinations=true",
                    null);
        } finally {
            pendingNavChain = "";
        }
        JSONObject expJson = parseJson(expRes.body);
        if (isLockedError(expRes.code, expJson, expRes.body)) {
            return lockedJson(expRes.code, expJson != null ? expJson.optString("message", "") : "", expRes.body);
        }

        Thread.sleep(1800 + rng.nextInt(2200));

        // 2. Refresh Reels feed
        Map<String, String> clipsForm = new LinkedHashMap<>();
        clipsForm.put("container_module", "clips_viewer_clips_tab");
        clipsForm.put("seen_reels", "[]");
        clipsForm.put("enable_mixed_media_chaining", "true");
        if (!auth.myUid.isEmpty()) clipsForm.put("_uid", auth.myUid);

        pendingNavChain = "XNavChainingStart->Instagram_ExploreFragment->Instagram_ClipsFragment";
        HttpResult reelsRes;
        try {
            reelsRes = request(auth, "POST", IG_API + "/clips/discover/", clipsForm);
        } finally {
            pendingNavChain = "";
        }
        JSONObject reelsJson = parseJson(reelsRes.body);
        if (isLockedError(reelsRes.code, reelsJson, reelsRes.body)) {
            return lockedJson(reelsRes.code, reelsJson != null ? reelsJson.optString("message", "") : "", reelsRes.body);
        }

        // 3. Scroll up N reels (watch delay + media info + paginate next batch with seen_reels)
        java.util.List<String> seenIds = new java.util.ArrayList<>();
        String maxId = "";
        if (reelsJson != null) {
            JSONObject paging = reelsJson.optJSONObject("paging_info");
            if (paging != null) maxId = paging.optString("max_id", "");
            JSONArray items = reelsJson.optJSONArray("items");
            if (items == null) items = reelsJson.optJSONArray("clips_items");
            if (items != null) {
                for (int i = 0; i < items.length() && seenIds.size() < reelsToScroll; i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    JSONObject media = it.optJSONObject("media");
                    if (media == null) media = it.optJSONObject("media_or_ad");
                    if (media == null) media = it;
                    String mid = media.optString("id", media.optString("pk", ""));
                    if (mid.isEmpty() && media.has("pk_id")) mid = media.optString("pk_id", "");
                    if (!mid.isEmpty()) seenIds.add(mid);
                }
            }
        }
        // Fallback: extract media IDs from Explore sectional_items if clips_items was empty
        if (seenIds.isEmpty() && expJson != null) {
            JSONArray sections = expJson.optJSONArray("sectional_items");
            if (sections != null) {
                for (int i = 0; i < sections.length() && seenIds.size() < reelsToScroll; i++) {
                    JSONObject sec = sections.optJSONObject(i);
                    if (sec == null) continue;
                    JSONObject lc = sec.optJSONObject("layout_content");
                    if (lc == null) continue;
                    JSONArray medias = lc.optJSONArray("medias");
                    if (medias == null) continue;
                    for (int j = 0; j < medias.length() && seenIds.size() < reelsToScroll; j++) {
                        JSONObject mWrap = medias.optJSONObject(j);
                        JSONObject m = mWrap != null ? mWrap.optJSONObject("media") : null;
                        if (m == null) continue;
                        String mid = m.optString("id", m.optString("pk", ""));
                        if (!mid.isEmpty()) seenIds.add(mid);
                    }
                }
            }
        }

        int scrolled = 0;
        for (String mid : seenIds) {
            Thread.sleep(3000 + rng.nextInt(3500));
            try {
                request(auth, "GET", IG_API + "/media/" + mid + "/info/", null);
            } catch (Throwable ignored) {}
            scrolled++;
        }

        int nextCode = 0;
        if (!maxId.isEmpty() || !seenIds.isEmpty()) {
            Thread.sleep(1500 + rng.nextInt(2000));
            JSONArray seenArr = new JSONArray();
            for (String id : seenIds) {
                JSONObject o = new JSONObject();
                o.put("id", id);
                seenArr.put(o);
            }
            Map<String, String> nextForm = new LinkedHashMap<>();
            nextForm.put("container_module", "clips_viewer_clips_tab");
            nextForm.put("seen_reels", seenArr.toString());
            if (!maxId.isEmpty()) nextForm.put("max_id", maxId);
            if (!auth.myUid.isEmpty()) nextForm.put("_uid", auth.myUid);
            pendingNavChain = "XNavChainingStart->Instagram_ExploreFragment->Instagram_ClipsFragment";
            try {
                HttpResult nr = request(auth, "POST", IG_API + "/clips/discover/", nextForm);
                nextCode = nr.code;
            } finally {
                pendingNavChain = "";
            }
        }

        return new JSONObject()
                .put("ok", true)
                .put("explore_code", expRes.code)
                .put("reels_code", reelsRes.code)
                .put("scrolled_reels", scrolled)
                .put("next_code", nextCode);
    }

    private static JSONObject handleLiteDiag() throws Exception {
        Context ctx = appContext;
        JSONObject out = new JSONObject();
        if (ctx == null) return out.put("ok", false).put("error", "no context");
        out.put("ok", true);
        out.put("dataDir", ctx.getApplicationInfo().dataDir);
        File dataDir = new File(ctx.getApplicationInfo().dataDir);
        JSONArray topDirs = new JSONArray();
        File[] list = dataDir.listFiles();
        if (list != null) {
            for (File f : list) topDirs.put(f.getName() + (f.isDirectory() ? "/" : ":" + f.length()));
        }
        out.put("data_entries", topDirs);

        JSONArray filesList = new JSONArray();
        File[] fl = ctx.getFilesDir().listFiles();
        if (fl != null) {
            for (File f : fl) filesList.put(f.getName() + (f.isDirectory() ? "/" : ":" + f.length()));
        }
        out.put("files_entries", filesList);

        JSONArray litePrefKeys = new JSONArray();
        try {
            SharedPreferences sp = ctx.getSharedPreferences("com.instagram.lite", Context.MODE_PRIVATE);
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                String v = String.valueOf(e.getValue());
                litePrefKeys.put(e.getKey() + "=" + truncate(v, 40));
            }
        } catch (Throwable ignored) {}
        out.put("lite_prefs", litePrefKeys);

        JSONArray hits = new JSONArray();
        scanDirDiag(ctx.getFilesDir(), 0, hits);
        out.put("token_hits", hits);
        return out;
    }

    private static void scanDirDiag(File dir, int depth, JSONArray hits) {
        if (dir == null || !dir.isDirectory() || depth > 2 || hits.length() > 30) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) {
                scanDirDiag(f, depth + 1, hits);
            } else if (f.isFile() && f.length() > 8 && f.length() < 524288) {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                    byte[] raw = new byte[(int) f.length()];
                    int off = 0, n;
                    while (off < raw.length && (n = fis.read(raw, off, raw.length - off)) > 0) off += n;
                    String txt = new String(raw, 0, off, StandardCharsets.ISO_8859_1);
                    String low = txt.toLowerCase(java.util.Locale.US);
                    String[] ks = {"igt:2:", "sessionid", "ds_user_id", "csrftoken", "x-mid", "c_user", "authorization", "ig_u_ds_user_id"};
                    for (String k : ks) {
                        int idx = low.indexOf(k);
                        if (idx >= 0) {
                            int s = Math.max(0, idx - 8);
                            int e = Math.min(txt.length(), idx + 48);
                            String snip = txt.substring(s, e).replaceAll("[^\\x20-\\x7E]", ".");
                            hits.put(f.getName() + "[" + k + "]:" + snip);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    private static String extractCookieParam(String cookie, String key) {
        if (cookie == null) return "";
        String prefix = key + "=";
        for (String part : cookie.split(";")) {
            String p = part.trim();
            if (p.startsWith(prefix)) {
                return p.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static volatile String lastDebugPrefs = "";

    private static String extractUidFromIgt(String bearer) {
        try {
            int idx = bearer.indexOf("IGT:2:");
            if (idx < 0) return "";
            String b64 = bearer.substring(idx + 6).trim();
            byte[] decoded = Base64.decode(b64, Base64.DEFAULT);
            JSONObject obj = new JSONObject(new String(decoded, StandardCharsets.UTF_8));
            return obj.optString("ds_user_id", "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String userAgent() {
        String ver = "456.1.0.56.78";
        try {
            if (appContext != null) {
                PackageInfo pi = appContext.getPackageManager()
                        .getPackageInfo(appContext.getPackageName(), 0);
                if (pi != null && pi.versionName != null) ver = pi.versionName;
            }
        } catch (Throwable ignored) {}
        return "Instagram " + ver + " Android ("
                + Build.VERSION.SDK_INT + "/" + Build.VERSION.RELEASE
                + "; 420dpi; 1080x2400; "
                + Build.MANUFACTURER + "; " + Build.MODEL + "; "
                + Build.DEVICE + "; " + Build.HARDWARE + "; en_US)";
    }

    private static JSONObject handleAuthCheck() throws Exception {
        AuthInfo auth = findAuth();
        if (auth == null) {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", "no IGT:2 token in shared_prefs")
                    .put("debug_prefs", lastDebugPrefs);
        }
        String masked = auth.bearer.length() > 24
                ? auth.bearer.substring(0, 20) + "..."
                : "***";
        boolean nativeReady = USE_NATIVE && syncSendMethod != null && syncReqClass != null
                && igReqClass != null && capturedPolicy != null && headerClass != null;
        return new JSONObject()
                .put("ok", true)
                .put("pref_file", auth.prefFile)
                .put("my_uid", auth.myUid)
                .put("token_prefix", masked)
                .put("transport", nativeReady ? "native_tigon" : "httpurlconnection")
                .put("has_get", capturedMethodGet != null)
                .put("has_post", capturedMethodPost != null)
                .put("captured_headers", capturedHeaders.size())
                .put("ua", capturedHeaders.getOrDefault("User-Agent", userAgent()));
    }

    private static final class AccountLockedException extends Exception {
        final int httpCode;
        final String raw;
        AccountLockedException(int httpCode, String msg, String raw) {
            super(msg);
            this.httpCode = httpCode;
            this.raw = raw;
        }
    }

    private static final class RateLimitedException extends Exception {
        final int httpCode;
        final String raw;
        RateLimitedException(int httpCode, String raw) {
            super("rate_limited");
            this.httpCode = httpCode;
            this.raw = raw;
        }
    }

    private static boolean isLockedError(int code, JSONObject j, String body) {
        String msg = j != null ? j.optString("message", "") : "";
        String errType = j != null ? j.optString("error_type", "") : "";
        String combined = (msg + " " + errType + " " + (body == null ? "" : body)).toLowerCase();
        if (combined.contains("checkpoint_required")
                || combined.contains("challenge_required")
                || combined.contains("login_required")
                || combined.contains("user_has_logged_out")
                || combined.contains("consent_required")
                || combined.contains("account_suspended")) {
            return true;
        }
        return code == 401 || code == 403;
    }

    private static JSONObject lockedJson(int code, String msg, String raw) throws Exception {
        return new JSONObject()
                .put("ok", false)
                .put("locked", true)
                .put("http_code", code)
                .put("error", msg == null || msg.isEmpty() ? "checkpoint_required" : msg)
                .put("raw", truncate(raw, 300));
    }

    private static JSONObject handleSelfCheck() throws Exception {
        AuthInfo auth = requireAuth();
        HttpResult r = request(auth, "GET", IG_API + "/accounts/current_user/?edit=true", null);
        JSONObject j = parseJson(r.body);
        if (r.code >= 200 && r.code < 300 && j != null && "ok".equalsIgnoreCase(j.optString("status"))) {
            JSONObject u = j.optJSONObject("user");
            String uname = u != null ? u.optString("username", "") : "";
            if (!uname.isEmpty()) {
                cachedUsername = uname;
                BridgeService.updateNotification(uname);
            }
            return new JSONObject()
                    .put("ok", true)
                    .put("locked", false)
                    .put("my_uid", auth.myUid)
                    .put("username", uname);
        }
        boolean locked = isLockedError(r.code, j, r.body);
        String msg = j != null ? j.optString("message", "") : "";
        return new JSONObject()
                .put("ok", false)
                .put("locked", locked)
                .put("http_code", r.code)
                .put("error", msg.isEmpty() ? ("http_" + r.code) : msg)
                .put("raw", truncate(r.body, 300));
    }

    private static JSONObject handleProfile(Map<String, String> params) throws Exception {
        AuthInfo auth = requireAuth();
        String uid = params.getOrDefault("uid", "").trim();
        String username = cleanUsername(params.getOrDefault("username", ""));
        JSONObject user;
        try {
            user = resolveUser(auth, uid, username);
        } catch (AccountLockedException ale) {
            return lockedJson(ale.httpCode, ale.getMessage(), ale.raw);
        } catch (RateLimitedException rle) {
            return new JSONObject()
                    .put("ok", false)
                    .put("http_code", rle.httpCode)
                    .put("error", "rate_limited")
                    .put("lookup", rle.raw);
        }
        if (user == null) {
            return new JSONObject().put("ok", false).put("http_code", 404).put("error", "user not found").put("lookup", lastLookup);
        }
        String pk = user.optString("pk", user.optString("id", ""));
        if (pk.isEmpty() && user.has("pk_id")) pk = user.optString("pk_id", "");
        JSONObject fs = friendshipShow(auth, pk);
        return new JSONObject()
                .put("ok", true)
                .put("pk", pk)
                .put("username", user.optString("username", username))
                .put("following", fs != null && fs.optBoolean("following", false));
    }

    private static JSONObject handleFollow(Map<String, String> params) throws Exception {
        AuthInfo auth = requireAuth();
        String uid = params.getOrDefault("uid", "").trim();
        String username = cleanUsername(params.getOrDefault("username", ""));
        String type = params.getOrDefault("type", "1").trim();
        int verifyDelay = parseInt(params.get("verify_delay"), 2500);

        if (uid.isEmpty()) {
            JSONObject user;
            try {
                user = resolveUser(auth, "", username);
            } catch (AccountLockedException ale) {
                return lockedJson(ale.httpCode, ale.getMessage(), ale.raw);
            } catch (RateLimitedException rle) {
                return new JSONObject()
                        .put("ok", false)
                        .put("http_code", rle.httpCode)
                        .put("error", "rate_limited")
                        .put("lookup", rle.raw);
            }
            if (user == null) {
                return new JSONObject().put("ok", false).put("error", "user not found").put("lookup", lastLookup);
            }
            uid = user.optString("pk", user.optString("id", ""));
            if (uid.isEmpty() && user.has("pk_id")) uid = user.optString("pk_id", "");
        }
        if (uid.isEmpty()) {
            return new JSONObject().put("ok", false).put("error", "missing uid/username");
        }

        boolean wantFollow = "1".equals(type);
        String actionPath = wantFollow
                ? "/friendships/create/" + uid + "/"
                : "/friendships/destroy/" + uid + "/";

        if (wantFollow) {
            // Human-like flow: feed warm-up -> open profile by numeric uid (/users/{uid}/info/) -> follow.
            // Using /users/{uid}/info/ avoids hammering the heavily rate-limited /usernameinfo/ endpoint
            // especially when the runner supplies a cached pk across multiple accounts.
            warmUpFeed(auth);
            try {
                request(auth, "GET", IG_API + "/users/" + uid + "/info/", null);
            } catch (Throwable ignored) {}
        }

        Map<String, String> form = new LinkedHashMap<>();
        form.put("user_id", uid);
        if (!auth.myUid.isEmpty()) form.put("_uid", auth.myUid);
        form.put("radio_type", radioType());
        String containerModule = params.getOrDefault("container_module", "").trim();
        if (containerModule.isEmpty()) containerModule = "profile";
        form.put("container_module", containerModule);
        if (wantFollow) {
            form.put("include_follow_friction_check", "1");
            // Full telemetry params copied from real app follow builder LX/0GiT;->A01
            form.put("nav_chain", navChainSearchToProfile());
            if (!lastSearchSessionId.isEmpty()) form.put("chaining_session_id", lastSearchSessionId);
            if (!lastSearchSessionId.isEmpty()) form.put("search_session_id", lastSearchSessionId);
            if (!lastQueryText.isEmpty()) form.put("query_text", lastQueryText);
            if (!lastRankToken.isEmpty()) form.put("rank_token", lastRankToken);
            form.put("follow_source", "search");
            form.put("entrypoint", "search_result");
            form.put("delivery_class", "organic");
            form.put("check_pastis", "false");
            form.put("is_suggested_user", "false");
            form.put("keep_notification_subscription", "false");
            pendingNavChain = navChainSearchToProfile();
        } else if ("following".equals(containerModule)) {
            pendingNavChain = "XNavChainingStart->Instagram_ProfileFragment->Instagram_FollowListFragment";
        }

        HttpResult res;
        try {
            res = request(auth, "POST", IG_API + actionPath, form);
        } finally {
            pendingNavChain = "";
        }
        JSONObject json = parseJson(res.body);
        String apiStatus = json != null ? json.optString("status", "") : "";
        if (res.code < 200 || res.code >= 300 || !"ok".equalsIgnoreCase(apiStatus)) {
            if (isLockedError(res.code, json, res.body)) {
                return lockedJson(res.code, json != null ? json.optString("message", "") : "", res.body);
            }
            return new JSONObject()
                    .put("ok", false)
                    .put("reverted", false)
                    .put("http_code", res.code)
                    .put("status", apiStatus)
                    .put("pk", uid)
                    .put("raw", truncate(res.body, 300));
        }

        if (verifyDelay > 0) Thread.sleep(verifyDelay);

        JSONObject fs = friendshipShow(auth, uid);
        boolean following = fs != null && fs.optBoolean("following", false);
        boolean persisted = wantFollow ? following : !following;
        return new JSONObject()
                .put("ok", persisted)
                .put("verified", persisted)
                .put("reverted", wantFollow && !persisted)
                .put("following", following)
                .put("pk", uid)
                .put("status", apiStatus);
    }

    private static JSONObject handleFollowing(Map<String, String> params) throws Exception {
        AuthInfo auth = requireAuth();
        String uid = params.getOrDefault("uid", "").trim();
        if (uid.isEmpty()) uid = auth.myUid != null ? auth.myUid.trim() : "";
        if (uid.isEmpty()) {
            return new JSONObject().put("ok", false).put("error", "missing my_uid");
        }
        String order = params.getOrDefault("order", "date_followed_earliest").trim();
        if (order.isEmpty()) order = "date_followed_earliest";
        int count = parseInt(params.get("count"), 50);
        if (count < 1) count = 1;
        if (count > 100) count = 100;
        String maxId = params.getOrDefault("max_id", "").trim();

        StringBuilder url = new StringBuilder(IG_API)
                .append("/friendships/").append(uid).append("/following/")
                .append("?count=").append(count)
                .append("&search_surface=follow_list_page")
                .append("&query=")
                .append("&enable_groups=true");
        if (!"default".equalsIgnoreCase(order)) {
            url.append("&order=").append(URLEncoder.encode(order, "UTF-8"));
        }
        if (!maxId.isEmpty()) {
            url.append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"));
        }

        HttpResult res;
        pendingNavChain = "XNavChainingStart->Instagram_ProfileFragment->Instagram_FollowListFragment";
        try {
            res = request(auth, "GET", url.toString(), null);
        } finally {
            pendingNavChain = "";
        }
        JSONObject j = parseJson(res.body);
        if (res.code < 200 || res.code >= 300 || j == null || !"ok".equalsIgnoreCase(j.optString("status"))) {
            if (isLockedError(res.code, j, res.body)) {
                return lockedJson(res.code, j != null ? j.optString("message", "") : "", res.body);
            }
            return new JSONObject()
                    .put("ok", false)
                    .put("http_code", res.code)
                    .put("rate_limited", res.code == 429)
                    .put("error", j != null && !j.optString("message", "").isEmpty()
                            ? j.optString("message", "") : ("http_" + res.code))
                    .put("raw", truncate(res.body, 300));
        }

        JSONArray rawUsers = j.optJSONArray("users");
        JSONArray users = new JSONArray();
        if (rawUsers != null) {
            for (int i = 0; i < rawUsers.length(); i++) {
                JSONObject u = rawUsers.optJSONObject(i);
                if (u == null) continue;
                String pk = u.optString("pk", u.optString("id", ""));
                if (pk.isEmpty() && u.has("pk_id")) pk = u.optString("pk_id", "");
                if (pk.isEmpty()) continue;
                users.put(new JSONObject()
                        .put("pk", pk)
                        .put("username", u.optString("username", ""))
                        .put("full_name", u.optString("full_name", ""))
                        .put("is_private", u.optBoolean("is_private", false))
                        .put("is_verified", u.optBoolean("is_verified", false)));
            }
        }
        String nextMaxId = j.optString("next_max_id", "");
        if ("null".equals(nextMaxId)) nextMaxId = "";
        return new JSONObject()
                .put("ok", true)
                .put("my_uid", uid)
                .put("order", order)
                .put("count", users.length())
                .put("next_max_id", nextMaxId)
                .put("has_more", !nextMaxId.isEmpty() || j.optBoolean("has_more", false))
                .put("big_list", j.optBoolean("big_list", false))
                .put("users", users);
    }

    private static JSONObject handleLike(Map<String, String> params) throws Exception {
        AuthInfo auth = requireAuth();
        String mediaId = params.getOrDefault("media_id", "").trim();
        String shortcode = params.getOrDefault("shortcode", "").trim();
        String url = params.getOrDefault("url", "").trim();
        String type = params.getOrDefault("type", "1").trim();
        int verifyDelay = parseInt(params.get("verify_delay"), 2000);

        if (shortcode.isEmpty() && !url.isEmpty()) {
            shortcode = extractShortcode(url);
        }
        if (mediaId.isEmpty() && !shortcode.isEmpty()) {
            mediaId = shortcodeToMediaId(shortcode);
        }
        if (mediaId.isEmpty()) {
            return new JSONObject().put("ok", false).put("error", "missing media_id/shortcode/url");
        }

        // Pre-fetch media info like opening the post/reel before liking
        try {
            request(auth, "GET", IG_API + "/media/" + mediaId + "/info/", null);
        } catch (Throwable ignored) {}

        boolean isReel = url.toLowerCase(java.util.Locale.US).contains("/reel");
        String module = isReel ? "clips_viewer_clips_tab" : "feed_timeline";
        boolean wantLike = "1".equals(type);
        String actionPath = wantLike
                ? "/media/" + mediaId + "/like/"
                : "/media/" + mediaId + "/unlike/";

        // Human-like: feed warm-up before liking (real app always has feed traffic)
        if (wantLike) warmUpFeed(auth);

        // Real nav chain from DEX: feed like comes from MainFeed, reel like passes through Clips viewer
        String navChain = isReel
                ? "XNavChainingStart->Instagram_MainFeedFragment->Instagram_ClipsFragment"
                : "XNavChainingStart->Instagram_MainFeedFragment";

        Map<String, String> form = new LinkedHashMap<>();
        form.put("d", "0");
        form.put("media_id", mediaId);
        if (!auth.myUid.isEmpty()) form.put("_uid", auth.myUid);
        form.put("is_offline_request", "false");
        form.put("module_name", module);
        form.put("container_module", module);
        form.put("radio_type", radioType());
        if (wantLike) {
            form.put("nav_chain", navChain);
            pendingNavChain = navChain;
        }

        HttpResult res;
        try {
            res = request(auth, "POST", IG_API + actionPath, form);
        } finally {
            pendingNavChain = "";
        }
        JSONObject json = parseJson(res.body);
        String apiStatus = json != null ? json.optString("status", "") : "";
        if (res.code < 200 || res.code >= 300 || !"ok".equalsIgnoreCase(apiStatus)) {
            if (isLockedError(res.code, json, res.body)) {
                return lockedJson(res.code, json != null ? json.optString("message", "") : "", res.body);
            }
            return new JSONObject()
                    .put("ok", false)
                    .put("reverted", false)
                    .put("http_code", res.code)
                    .put("status", apiStatus)
                    .put("media_id", mediaId)
                    .put("shortcode", shortcode)
                    .put("raw", truncate(res.body, 300));
        }

        if (verifyDelay > 0) Thread.sleep(verifyDelay);

        HttpResult infoRes = request(auth, "GET", IG_API + "/media/" + mediaId + "/info/", null);
        JSONObject infoJson = parseJson(infoRes.body);
        boolean hasLiked = false;
        boolean checked = false;
        if (infoJson != null) {
            JSONArray items = infoJson.optJSONArray("items");
            if (items != null && items.length() > 0) {
                JSONObject item = items.optJSONObject(0);
                if (item != null && item.has("has_liked")) {
                    hasLiked = item.optBoolean("has_liked", false);
                    checked = true;
                }
            }
        }
        boolean persisted = checked ? (wantLike ? hasLiked : !hasLiked) : true;
        return new JSONObject()
                .put("ok", persisted)
                .put("verified", persisted)
                .put("reverted", wantLike && checked && !hasLiked)
                .put("checked", checked)
                .put("has_liked", hasLiked)
                .put("media_id", mediaId)
                .put("shortcode", shortcode)
                .put("status", apiStatus);
    }

    private static AuthInfo requireAuth() {
        AuthInfo auth = findAuth();
        if (auth == null || auth.bearer == null || auth.bearer.isEmpty()) {
            throw new IllegalStateException("Instagram session token not found");
        }
        return auth;
    }

    private static JSONObject resolveUser(AuthInfo auth, String uid, String username) throws Exception {
        boolean saw429 = false;
        if (!uid.isEmpty()) {
            HttpResult r = request(auth, "GET", IG_API + "/users/" + uid + "/info/", null);
            JSONObject j = parseJson(r.body);
            if (isLockedError(r.code, j, r.body)) {
                throw new AccountLockedException(r.code, j != null ? j.optString("message", "") : "", r.body);
            }
            if (j != null && j.has("user")) return j.optJSONObject("user");
            if (r.code == 429) saw429 = true;
            lastLookup = "uid " + r.code + " " + truncate(r.body, 200);
        }
        if (!username.isEmpty()) {
            String enc = URLEncoder.encode(username, "UTF-8");
            // 1. Primary: /users/search/ matching real app LX/0Sxn;->A01 params.
            // Real app generates search_session_id + rank_token per search and reuses
            // them in the follow request (LX/0GiT;->A01), so we do the same.
            lastSearchSessionId = newUuid();
            lastRankToken = newUuid();
            lastQueryText = username;
            HttpResult sr = request(auth, "GET",
                    IG_API + "/users/search/?q=" + enc + "&count=20&search_surface=top_search_page&return_unconnected_private=true",
                    null);
            JSONObject sj = parseJson(sr.body);
            if (isLockedError(sr.code, sj, sr.body)) {
                throw new AccountLockedException(sr.code, sj != null ? sj.optString("message", "") : "", sr.body);
            }
            if (sj != null && sj.has("users")) {
                JSONArray arr = sj.optJSONArray("users");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject u = arr.optJSONObject(i);
                        if (u != null && username.equalsIgnoreCase(u.optString("username", ""))) {
                            return u;
                        }
                    }
                }
            }
            if (sr.code == 429) saw429 = true;
            lastLookup = "search " + sr.code + " " + truncate(sr.body, 180);

            // 2. Fallback: authenticated in-app /users/{username}/usernameinfo/
            // (Do NOT call /users/web_profile_info/ - Instagram always returns 429 on mobile UA,
            // turning dead/404 accounts into false rate-limit cooldowns.)
            HttpResult r = request(auth, "GET", IG_API + "/users/" + enc + "/usernameinfo/", null);
            JSONObject j = parseJson(r.body);
            if (isLockedError(r.code, j, r.body)) {
                throw new AccountLockedException(r.code, j != null ? j.optString("message", "") : "", r.body);
            }
            if (j != null && j.has("user")) return j.optJSONObject("user");
            if (r.code == 404) {
                lastLookup = "user 404 " + truncate(r.body, 180);
                return null;
            }
            if (r.code == 429) saw429 = true;
            lastLookup = "user " + r.code + " " + truncate(r.body, 180);
        }
        if (saw429) {
            throw new RateLimitedException(429, lastLookup);
        }
        return null;
    }

    private static volatile String lastLookup = "";
    // v3: route all requests through Instagram's own Tigon/SyncHttpService stack so
    // TLS (JA3), header ordering, and signing are byte-identical to the real app.
    // USE_NATIVE is enabled only after a successful capture of the request machinery;
    // until then we fall back to HttpURLConnection (marked in /ping).
    private static volatile boolean nativeVerified = false;
    private static final boolean USE_NATIVE = true;
    // v2 human-like session state: search -> open profile -> follow, like the real app
    private static volatile String lastSearchSessionId = "";
    private static volatile String lastRankToken = "";
    private static volatile String lastQueryText = "";
    private static volatile String pendingNavChain = "";

    private static String newUuid() {
        return java.util.UUID.randomUUID().toString();
    }

    // Real nav chain format from DEX (LX/03ct; navigation logger): modules joined by ->
    private static String navChainSearchToProfile() {
        return "XNavChainingStart->Instagram_Search_SearchFragment->Instagram_UserDetailFragment";
    }

    // Warm-up: real app fetches feed constantly in background; do one before acting
    private static void warmUpFeed(AuthInfo auth) {
        try {
            request(auth, "GET", IG_API + "/feed/timeline/", null);
        } catch (Throwable ignored) {}
    }

    private static String radioType() {
        try {
            Context ctx = appContext;
            if (ctx != null) {
                android.net.ConnectivityManager cm =
                        (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
                    if (ni != null && ni.getType() == android.net.ConnectivityManager.TYPE_MOBILE) {
                        return "mobile-lte";
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "wifi-none";
    }

    private static JSONObject friendshipShow(AuthInfo auth, String uid) throws Exception {
        if (uid == null || uid.isEmpty()) return null;
        HttpResult r = request(auth, "GET",
                IG_API + "/friendships/show/" + uid + "/?is_external_deeplink_profile_view=false", null);
        return parseJson(r.body);
    }

    private static final class HttpResult {
        int code;
        String body;
    }

    private static HttpResult request(AuthInfo auth, String method, String urlStr, Map<String, String> form)
            throws Exception {
        // v3: prefer the app's own Tigon/SyncHttpService transport (identical TLS/JA3,
        // header order, and request signing). Fall back to HttpURLConnection only if
        // the native machinery was never captured (e.g. app just installed, no traffic yet).
        if (USE_NATIVE && nativeVerified && syncSendMethod != null && syncReqClass != null
                && igReqClass != null && capturedPolicy != null && headerClass != null) {
            try {
                HttpResult nr = nativeRequest(auth, method, urlStr, form);
                if (nr != null && nr.body != null && !nr.body.isEmpty()) return nr;
            } catch (Throwable ex) {
                Log.w(TAG, "native failed, falling back: " + ex.getMessage());
            }
        }
        return javaRequest(auth, method, urlStr, form);
    }

    private static HttpResult javaRequest(AuthInfo auth, String method, String urlStr, Map<String, String> form)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        if (auth.bearer != null && auth.bearer.startsWith("Cookie:")) {
            String ck = auth.bearer.substring(7);
            conn.setRequestProperty("Cookie", ck);
            String csrf = extractCookieParam(ck, "csrftoken");
            if (!csrf.isEmpty()) conn.setRequestProperty("X-CSRFToken", csrf);
        } else {
            conn.setRequestProperty("Authorization", auth.bearer);
        }
        if (capturedMid != null && !capturedMid.isEmpty()) {
            conn.setRequestProperty("X-MID", capturedMid);
        }
        conn.setRequestProperty("User-Agent", capturedHeaders.getOrDefault("User-Agent", userAgent()));
        conn.setRequestProperty("X-IG-App-ID", capturedHeaders.getOrDefault("X-IG-App-ID", IG_APP_ID));
        conn.setRequestProperty("X-IG-Connection-Type", "WIFI");
        conn.setRequestProperty("Accept-Language", capturedHeaders.getOrDefault("Accept-Language", "en-US"));
        if (!pendingNavChain.isEmpty()) {
            conn.setRequestProperty("X-IG-Nav-Chain", pendingNavChain);
        }
        for (Map.Entry<String, String> h : capturedHeaders.entrySet()) {
            String k = h.getKey();
            if ("Authorization".equalsIgnoreCase(k) || "User-Agent".equalsIgnoreCase(k)
                    || "X-IG-App-ID".equalsIgnoreCase(k) || "Accept-Language".equalsIgnoreCase(k)
                    || "X-MID".equalsIgnoreCase(k) || "X-IG-Connection-Type".equalsIgnoreCase(k)) continue;
            conn.setRequestProperty(k, h.getValue());
        }
        if (form != null && "POST".equals(method)) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : form.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue(), "UTF-8"));
            }
            byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(data);
            }
        }
        int code = conn.getResponseCode();
        InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = "";
        if (is != null) {
            try (InputStream in = is) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
                body = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        HttpResult res = new HttpResult();
        res.code = code;
        res.body = body;
        return res;
    }

    private static Object newHeader(String name, String value) throws Exception {
        Object h = headerClass.getDeclaredConstructor().newInstance();
        int strIdx = 0;
        for (java.lang.reflect.Field f : headerClass.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType() == String.class) {
                f.setAccessible(true);
                if (strIdx == 0) f.set(h, name);
                else if (strIdx == 1) f.set(h, value);
                strIdx++;
            }
        }
        return h;
    }

    private static HttpResult nativeRequest(AuthInfo auth, String method, String urlStr, Map<String, String> form)
            throws Exception {
        boolean isPost = "POST".equalsIgnoreCase(method);
        Integer methodInt = isPost
                ? (capturedMethodPost != null ? capturedMethodPost : Integer.valueOf(1))
                : (capturedMethodGet != null ? capturedMethodGet : Integer.valueOf(2));

        java.lang.reflect.Constructor<?> igCtor = null;
        for (java.lang.reflect.Constructor<?> c : igReqClass.getDeclaredConstructors()) {
            if (c.getParameterTypes().length == 9) {
                igCtor = c;
                break;
            }
        }
        if (igCtor == null) return null;
        igCtor.setAccessible(true);
        Class<?>[] pTypes = igCtor.getParameterTypes();
        Class<?> bodyIface = pTypes[1];

        Object bodyProxy = null;
        if (isPost && form != null) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : form.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8"));
                sb.append('=');
                sb.append(URLEncoder.encode(e.getValue(), "UTF-8"));
            }
            final byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
            final Object contentTypeHdr = newHeader("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            bodyProxy = java.lang.reflect.Proxy.newProxyInstance(
                    bodyIface.getClassLoader(),
                    new Class<?>[]{bodyIface},
                    (proxy, m, args) -> {
                        if (m.getReturnType() == InputStream.class) {
                            return new java.io.ByteArrayInputStream(data);
                        }
                        if (m.getReturnType() == long.class) {
                            return (long) data.length;
                        }
                        if (m.getReturnType() == headerClass) {
                            return "Bup".equals(m.getName()) ? contentTypeHdr : null;
                        }
                        return null;
                    });
        }

        java.util.List<Object> hdrs = new java.util.ArrayList<>();
        hdrs.add(newHeader("Authorization", auth.bearer));
        if (capturedMid != null && !capturedMid.isEmpty()) {
            hdrs.add(newHeader("X-MID", capturedMid));
        }
        hdrs.add(newHeader("User-Agent", capturedHeaders.getOrDefault("User-Agent", userAgent())));
        hdrs.add(newHeader("X-IG-App-ID", capturedHeaders.getOrDefault("X-IG-App-ID", IG_APP_ID)));
        hdrs.add(newHeader("X-IG-Connection-Type", "WIFI"));
        hdrs.add(newHeader("Accept-Language", capturedHeaders.getOrDefault("Accept-Language", "en-US")));
        for (Map.Entry<String, String> h : capturedHeaders.entrySet()) {
            String k = h.getKey();
            if ("Authorization".equalsIgnoreCase(k) || "User-Agent".equalsIgnoreCase(k)
                    || "X-IG-App-ID".equalsIgnoreCase(k) || "Accept-Language".equalsIgnoreCase(k)
                    || "X-MID".equalsIgnoreCase(k) || "X-IG-Connection-Type".equalsIgnoreCase(k)) continue;
            hdrs.add(newHeader(k, h.getValue()));
        }

        Object igReq = igCtor.newInstance(
                null, bodyProxy, methodInt, urlStr, hdrs, new LinkedHashMap<>(),
                Boolean.TRUE, Boolean.TRUE, Boolean.FALSE);
        java.lang.reflect.Constructor<?> syncCtor =
                syncReqClass.getDeclaredConstructor(igReqClass, capturedPolicy.getClass());
        syncCtor.setAccessible(true);
        Object syncReq = syncCtor.newInstance(igReq, capturedPolicy);

        Object resp = syncSendMethod.invoke(null, syncReq);
        if (resp == null) return null;

        int statusCode = 0;
        Object respBody = null;
        for (java.lang.reflect.Field f : resp.getClass().getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            if (f.getType() == int.class) {
                int v = f.getInt(resp);
                if ("A02".equals(f.getName())) {
                    statusCode = v;
                } else if (statusCode == 0 && v >= 100 && v <= 599) {
                    statusCode = v;
                }
            } else if (f.getType().isInterface() && hasInputStreamMethod(f.getType())) {
                respBody = f.get(resp);
            }
        }
        String bodyStr = "";
        if (respBody != null) {
            java.lang.reflect.Method inMethod = null;
            for (java.lang.reflect.Method m : respBody.getClass().getMethods()) {
                if (m.getParameterTypes().length == 0 && m.getReturnType() == InputStream.class) {
                    inMethod = m;
                    break;
                }
            }
            if (inMethod != null) {
                try (InputStream is = (InputStream) inMethod.invoke(respBody)) {
                    if (is != null) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
                        byte[] rawBytes = baos.toByteArray();
                        if (rawBytes.length >= 2 && rawBytes[0] == (byte) 0x1f && rawBytes[1] == (byte) 0x8b) {
                            try (java.util.zip.GZIPInputStream gis =
                                         new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(rawBytes))) {
                                ByteArrayOutputStream ungzip = new ByteArrayOutputStream();
                                while ((n = gis.read(buf)) > 0) ungzip.write(buf, 0, n);
                                rawBytes = ungzip.toByteArray();
                            }
                        }
                        bodyStr = new String(rawBytes, StandardCharsets.UTF_8);
                    }
                }
            }
        }
        HttpResult out = new HttpResult();
        out.code = statusCode > 0 ? statusCode : 200;
        out.body = bodyStr;
        // v3: mark native transport verified only when a response actually carries a
        // non-empty body — earlier versions saw empty bodies from SyncHttpService on
        // 456.x, which is why it was disabled. If it works, TLS/JA3 is now identical
        // to the real app for every bridge request.
        if (out.body != null && !out.body.isEmpty()) {
            nativeVerified = true;
        }
        Log.i(TAG, "native " + method + " " + urlStr + " -> " + out.code
                + " bodyObj=" + (respBody != null ? respBody.getClass().getName() : "null")
                + " len=" + bodyStr.length()
                + " head=" + truncate(bodyStr, 120).replace('\n', ' '));
        return out;
    }

    private static String cleanUsername(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int idx = s.indexOf("instagram.com/");
        if (idx >= 0) {
            s = s.substring(idx + "instagram.com/".length());
            int q = s.indexOf('?');
            if (q >= 0) s = s.substring(0, q);
            int sl = s.indexOf('/');
            if (sl >= 0) s = s.substring(0, sl);
        }
        return s.startsWith("@") ? s.substring(1) : s;
    }

    private static String extractShortcode(String url) {
        if (url == null) return "";
        String[] prefixes = {"/p/", "/reel/", "/reels/", "/tv/"};
        for (String p : prefixes) {
            int idx = url.indexOf(p);
            if (idx >= 0) {
                String rest = url.substring(idx + p.length());
                int q = rest.indexOf('?');
                if (q >= 0) rest = rest.substring(0, q);
                int sl = rest.indexOf('/');
                if (sl >= 0) rest = rest.substring(0, sl);
                return rest.trim();
            }
        }
        return "";
    }

    private static String shortcodeToMediaId(String shortcode) {
        BigInteger id = BigInteger.ZERO;
        BigInteger base = BigInteger.valueOf(64);
        for (int i = 0; i < shortcode.length(); i++) {
            int val = SHORTCODE_ALPHABET.indexOf(shortcode.charAt(i));
            if (val < 0) return "";
            id = id.multiply(base).add(BigInteger.valueOf(val));
        }
        return id.toString();
    }

    private static JSONObject parseJson(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return new JSONObject(s);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static Map<String, String> parseQuery(String qs) {
        Map<String, String> map = new LinkedHashMap<>();
        if (qs == null || qs.isEmpty()) return map;
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                map.put(k, v);
            } catch (Throwable ignored) {}
        }
        return map;
    }
}
