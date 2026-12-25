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
import app.southstar21.extension.instagram.proxy.AppProxy;

import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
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
    private static final String BLOKS_VERSION_ID =
            "7d4779af40caac4ed68a9769594a4648d4606e705861bab63830698ce63954d1";
    private static final String DEFAULT_CAPABILITIES = "3brTv10C";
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
    private static volatile String capturedDeviceUuid;
    private static volatile boolean litePrefsLoaded = false;
    private static final String SESSION_PIGEON_ID =
            "UFS-" + java.util.UUID.randomUUID().toString() + "-0";
    private static final java.util.concurrent.ConcurrentHashMap<String, String> capturedHeaders =
            new java.util.concurrent.ConcurrentHashMap<>();

    // Native Instagram AsyncHttpService (LX/01xx -> TigonServiceLayer) & SyncHttpService state
    private static volatile java.lang.reflect.Method syncSendMethod;
    private static volatile Class<?> syncReqClass;
    private static volatile Object capturedAsyncService;
    private static volatile java.lang.reflect.Method asyncStartMethod;
    private static volatile Class<?> slClass;
    private static volatile java.lang.reflect.Constructor<?> slCtor;
    private static volatile Class<?> nMgIface;
    private static volatile Class<?> igReqClass;
    private static volatile Class<?> headerClass;
    private static volatile Object capturedPolicy;
    private static volatile Object capturedAuthHandler;
    private static volatile Integer capturedMethodGet;
    private static volatile Integer capturedMethodPost;
    private static volatile String capturedContentTypeMethod;
    private static volatile String capturedContentEncodingMethod;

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
                else if (v.getClass().getDeclaredFields().length > 10) policy = v;
            }
            if (igReq != null && policy != null) {
                captureNativeRequest(igReq, policy);
            }
        } catch (Throwable ignored) {}
    }

    public static void captureNativeRequest4(Object asyncService, Object igReq, Object policy, Object sl) {
        try {
            if (asyncService != null && igReq != null && policy != null && sl != null) {
                if (capturedAsyncService == null) capturedAsyncService = asyncService;
                if (slClass == null) slClass = sl.getClass();
                if (nMgIface == null) {
                    for (java.lang.reflect.Field f : sl.getClass().getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        Class<?> ft = f.getType();
                        if (ft.isInterface() && hasMethodNamed(ft, "onResponseStarted")) {
                            nMgIface = ft;
                            break;
                        }
                    }
                }
                if (slCtor == null && nMgIface != null) {
                    try {
                        java.lang.reflect.Constructor<?> c =
                                sl.getClass().getDeclaredConstructor(nMgIface, policy.getClass());
                        c.setAccessible(true);
                        slCtor = c;
                    } catch (Throwable ignored) {}
                }
                if (asyncStartMethod == null) {
                    for (java.lang.reflect.Method m : asyncService.getClass().getDeclaredMethods()) {
                        Class<?>[] pts = m.getParameterTypes();
                        if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())
                                && "startRequest".equals(m.getName())
                                && pts.length == 3
                                && pts[0] == igReq.getClass()
                                && pts[1] == policy.getClass()
                                && pts[2] == sl.getClass()) {
                            m.setAccessible(true);
                            asyncStartMethod = m;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        captureNativeRequest(igReq, policy);
    }

    public static void captureNativeRequest(Object igReq, Object policy) {
        if (igReq == null || policy == null) return;
        try {
            if (capturedPolicy == null) capturedPolicy = policy;
            if (igReqClass == null) igReqClass = igReq.getClass();
            String uriStr = null;
            Integer methodInt = null;
            Object bodyObj = null;
            Object authObj = null;
            java.util.List<?> hdrs = null;
            for (java.lang.reflect.Field f : igReq.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object v = f.get(igReq);
                if (v == null) continue;
                Class<?> ft = f.getType();
                if (v instanceof java.net.URI && uriStr == null) {
                    uriStr = v.toString();
                } else if (ft == Integer.class && methodInt == null) {
                    // Only capture boxed Integer (HTTP method enum in LX/03qk; 1=POST, 3=GET),
                    // NOT primitive int A03 (random requestId).
                    int iv = ((Integer) v).intValue();
                    if (iv >= 0 && iv <= 4) methodInt = (Integer) v;
                } else if (v instanceof java.util.List) {
                    hdrs = (java.util.List<?>) v;
                } else if (ft.isInterface() && hasInputStreamMethod(ft)) {
                    bodyObj = v;
                } else if (ft.isInterface() && !ft.getName().startsWith("java.")) {
                    authObj = v;
                }
            }
            if (capturedAuthHandler == null && authObj != null) {
                capturedAuthHandler = authObj;
            }
            if (hdrs != null && !hdrs.isEmpty()) {
                if (headerClass == null) {
                    Object first = hdrs.get(0);
                    if (first != null) headerClass = first.getClass();
                }
                for (Object h : hdrs) {
                    if (h != null) extractAndCaptureHeaderObj(h);
                }
            }
            if (bodyObj != null && headerClass != null
                    && (capturedContentTypeMethod == null || capturedContentEncodingMethod == null)) {
                for (java.lang.reflect.Method m : bodyObj.getClass().getMethods()) {
                    if (m.getParameterTypes().length == 0 && m.getReturnType() == headerClass) {
                        try {
                            Object hdr = m.invoke(bodyObj);
                            if (hdr != null) {
                                String[] kv = readHeaderPair(hdr);
                                if (kv != null) {
                                    if ("Content-Type".equalsIgnoreCase(kv[0])) {
                                        capturedContentTypeMethod = m.getName();
                                    } else if ("Content-Encoding".equalsIgnoreCase(kv[0])) {
                                        capturedContentEncodingMethod = m.getName();
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
            if (uriStr != null && uriStr.contains("instagram.com/api/v1/")) {
                boolean isFeed = uriStr.contains("/feed/timeline");
                boolean hasCacheKey = hasNonNullPublicString(policy);
                if (capturedPolicy == null || (!isFeed && !hasCacheKey)) {
                    capturedPolicy = policy;
                }
                if (methodInt != null) {
                    if (bodyObj == null && capturedMethodGet == null && methodInt.intValue() == 3) {
                        capturedMethodGet = methodInt;
                    }
                    if (bodyObj != null && capturedMethodPost == null && methodInt.intValue() == 1) {
                        capturedMethodPost = methodInt;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean hasMethodNamed(Class<?> cls, String name) {
        for (java.lang.reflect.Method m : cls.getMethods()) {
            if (name.equals(m.getName())) return true;
        }
        return false;
    }

    private static String[] readHeaderPair(Object h) {
        if (h == null) return null;
        try {
            String k = null, v = null;
            int idx = 0;
            for (java.lang.reflect.Field f : h.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == String.class) {
                    f.setAccessible(true);
                    String val = (String) f.get(h);
                    if (idx == 0) k = val;
                    else if (idx == 1) v = val;
                    idx++;
                    if (idx >= 2) break;
                }
            }
            if (k != null && !k.isEmpty() && v != null) return new String[]{k, v};
        } catch (Throwable ignored) {}
        return null;
    }

    private static void extractAndCaptureHeaderObj(Object h) {
        String[] kv = readHeaderPair(h);
        if (kv != null) captureHeader(kv[0], kv[1]);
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
        if ("X-IG-Device-ID".equalsIgnoreCase(name)) {
            capturedDeviceUuid = value;
        }
        String lower = name.toLowerCase(java.util.Locale.US);
        // Skip per-request ephemeral headers so we never replay stale values
        if (lower.equals("x-ig-nav-chain")
                || lower.equals("x-pigeon-rawclienttime")
                || lower.equals("x-ig-client-endpoint")
                || lower.equals("x-ig-salt-ids")
                || lower.equals("x-ig-qpl-id-mapping")
                || lower.equals("x-meta-zca")
                || lower.equals("x-ig-session-visitation")
                || lower.equals("x-ig-attest-params")
                || lower.equals("x-ig-accept-hint")
                || lower.equals("x-ig-d")
                || lower.equals("content-length")
                || lower.equals("content-type")
                || lower.equals("content-encoding")
                || lower.startsWith("x-ig-app-start-")
                || lower.startsWith("x-ig-primed-")
                || lower.startsWith("x-ig-feed-")
                || lower.startsWith("x-ig-tail-")
                || lower.startsWith("x-fb-product-")
                || lower.startsWith("x-dsp-")) {
            return;
        }
        if (lower.equals("user-agent")
                || lower.startsWith("x-ig-")
                || lower.startsWith("ig-")
                || lower.startsWith("x-bloks-")
                || lower.startsWith("x-fb-")
                || lower.equals("accept-language")
                || lower.equals("x-pigeon-session-id")) {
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
        DeviceSpoofer.apply(activity.getApplicationContext());
        BridgeService.setStopped(activity.getApplicationContext(), false);
        install((Context) activity);
        BridgeService.start(activity.getApplicationContext());
    }

    public static void install(Context context) {
        if (context != null) {
            DeviceSpoofer.apply(context.getApplicationContext());
            if (appContext == null) {
                appContext = context.getApplicationContext();
            }
        }
        AppProxy.route(appContext);
        startServer();
    }

    private static final AtomicBoolean LIFECYCLE_REGISTERED = new AtomicBoolean(false);

    /** Starts the bridge and the keep-alive service from a plain context (Instagram Lite's hook). */
    public static void installAndKeepAlive(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        // Always apply spoofed Build fields first, before IG Lite initializes, even if bridge is stopped.
        DeviceSpoofer.apply(appCtx);
        // Register lifecycle callbacks first so manually opening the app clears a prior Kill All.
        if (context instanceof android.app.Application && LIFECYCLE_REGISTERED.compareAndSet(false, true)) {
            ((android.app.Application) context).registerActivityLifecycleCallbacks(
                    new android.app.Application.ActivityLifecycleCallbacks() {
                        @Override public void onActivityCreated(Activity a, android.os.Bundle b) {}
                        @Override public void onActivityStarted(Activity a) {}
                        @Override public void onActivityResumed(Activity a) {
                            Context ctx = a.getApplicationContext();
                            BridgeService.setStopped(ctx, false);
                            install(ctx);
                            if (!BridgeService.isRunning()) {
                                BridgeService.start(ctx);
                            }
                        }
                        @Override public void onActivityPaused(Activity a) {}
                        @Override public void onActivityStopped(Activity a) {}
                        @Override public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) {}
                        @Override public void onActivityDestroyed(Activity a) {}
                    });
        }
        // Respect explicit Kill All / Stop when woken by IG Lite's own KeepWarmReceiver/alarms.
        if (BridgeService.isStopped(appCtx)) {
            android.util.Log.i("InstagramBridge", "Skipping auto-start (bridge stopped) for " + appCtx.getPackageName());
            return;
        }
        install(context);
        BridgeService.start(appCtx);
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
            boolean lite = isLiteApp();
            int[] preferred = lite
                    ? (androidUserId == 0 ? PORTS_LITE_MAIN : PORTS_LITE_CLONE)
                    : (androidUserId == 0 ? PORTS_MAIN : PORTS_CLONE);
            ServerSocket server = null;
            for (int p : preferred) {
                try {
                    server = new ServerSocket(p, 16, InetAddress.getByName("127.0.0.1"));
                    boundPort = p;
                    break;
                } catch (Throwable ignored) {}
            }
            // Wide overflow pool so 500+ clones never run out of bridge ports:
            // IG Lite -> even ports 48966..49998; IG Main -> odd ports 48921..49999.
            if (server == null) {
                int start = lite ? 48966 : 48921;
                for (int p = start; p <= 49999; p += 2) {
                    try {
                        server = new ServerSocket(p, 16, InetAddress.getByName("127.0.0.1"));
                        boundPort = p;
                        break;
                    } catch (Throwable ignored) {}
                }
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

    private static String readHttpLine(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
            if (baos.size() > 16384) break;
        }
        if (b == -1 && baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] readExactBytes(InputStream in, int len) throws Exception {
        if (len <= 0) return new byte[0];
        if (len > 64 * 1024 * 1024) throw new IllegalArgumentException("body too large: " + len);
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        if (off == len) return buf;
        byte[] out = new byte[off];
        System.arraycopy(buf, 0, out, 0, off);
        return out;
    }

    private static void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(90000);
            java.io.BufferedInputStream bis = new java.io.BufferedInputStream(s.getInputStream(), 16384);
            String reqLine = readHttpLine(bis);
            if (reqLine == null || reqLine.isEmpty()) return;
            int contentLength = 0;
            String line;
            while ((line = readHttpLine(bis)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String hk = line.substring(0, colon).trim().toLowerCase(java.util.Locale.US);
                    if ("content-length".equals(hk)) {
                        contentLength = parseInt(line.substring(colon + 1).trim(), 0);
                    }
                }
            }
            byte[] reqBody = contentLength > 0 ? readExactBytes(bis, contentLength) : new byte[0];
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
                            .put("proxy", AppProxy.currentServer(appContext))
                            .put("username", cachedUsername != null ? cachedUsername : "")
                            .put("my_uid", a != null ? a.myUid : "")
                            .put("device_id", DeviceSpoofer.activeId())
                            .put("device_label", DeviceSpoofer.activeLabel())
                            .put("device_spoofed", DeviceSpoofer.isSpoofed());
                } else if ("/device".equals(path)) {
                    String mode = params.get("mode");
                    if (mode != null && !mode.isEmpty()) {
                        String pid = params.get("id");
                        int bs = parseInt(params.get("batch_size"), 0);
                        respJson = DeviceSpoofer.saveConfig(appContext, mode, pid, bs);
                    } else {
                        boolean presets = "1".equals(params.get("presets")) || "true".equalsIgnoreCase(params.get("presets"));
                        respJson = DeviceSpoofer.statusJson(appContext, presets);
                    }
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
                } else if ("/warmup".equals(path)) {
                    respJson = handleWarmup(params);
                } else if ("/upload_cover".equals(path)) {
                    respJson = handleUploadCover(params, reqBody);
                } else if ("/upload_media".equals(path)) {
                    respJson = handleUploadMedia(params, reqBody);
                } else if ("/following".equals(path)) {
                    respJson = handleFollowing(params);
                } else if ("/lite_diag".equals(path)) {
                    respJson = handleLiteDiag();
                } else if ("/proxy".equals(path)) {
                    respJson = handleProxy(params);
                } else if ("/ip".equals(path)) {
                    respJson = handleIp();
                } else if ("/stop".equals(path)) {
                    respJson = new JSONObject().put("ok", true).put("stopping", true).put("port", boundPort);
                    final Context ctx = appContext;
                    new Thread(() -> {
                        try { Thread.sleep(150); } catch (Throwable ignored) {}
                        BridgeService.stop(ctx);
                    }, "ig-bridge-stop").start();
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

        // 1. Refresh Search / Explore feed (LX/0C52)
        String exploreSession = newUuid();
        pendingNavChain = navChainExplore();
        HttpResult expRes;
        try {
            expRes = request(auth, "GET",
                    IG_API + "/discover/topical_explore/?is_prefetch=false&omit_cover_media=true&use_sectional_payload=true&timezone_offset="
                            + timezoneOffsetSec()
                            + "&session_id=" + URLEncoder.encode(exploreSession, "UTF-8")
                            + "&include_fixed_destinations=true&reels_configuration=hide_hero&is_ptr=false&is_auto_refresh=false",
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
        clipsForm.put("_uuid", getDeviceUuid(appContext));
        if (!auth.myUid.isEmpty()) clipsForm.put("_uid", auth.myUid);

        pendingNavChain = navChainClips();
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
            nextForm.put("_uuid", getDeviceUuid(appContext));
            if (!auth.myUid.isEmpty()) nextForm.put("_uid", auth.myUid);
            pendingNavChain = navChainClips();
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
        return DeviceSpoofer.formatUserAgent(ver);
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
        boolean nativeReady = isNativeReady();
        return new JSONObject()
                .put("ok", true)
                .put("pref_file", auth.prefFile)
                .put("my_uid", auth.myUid)
                .put("token_prefix", masked)
                .put("transport", nativeReady ? "native_tigon" : "httpurlconnection")
                .put("has_async", capturedAsyncService != null && asyncStartMethod != null && slCtor != null)
                .put("has_sync", syncSendMethod != null && syncReqClass != null)
                .put("has_get", capturedMethodGet != null)
                .put("has_post", capturedMethodPost != null)
                .put("ct_method", capturedContentTypeMethod != null ? capturedContentTypeMethod : "")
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
        String mode = params.getOrDefault("mode", "v1").trim();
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
            pendingNavChain = navChainSearchToProfile();
            try {
                try {
                    request(auth, "GET", IG_API + "/users/" + uid + "/info/", null);
                } catch (Throwable ignored) {}
                if ("v2".equalsIgnoreCase(mode)) {
                    try {
                        friendshipShow(auth, uid);
                    } catch (Throwable ignored) {}
                    try {
                        request(auth, "GET", IG_API + "/feed/user/" + uid + "/?count=12", null);
                    } catch (Throwable ignored) {}
                    try {
                        Thread.sleep(1500 + new java.util.Random().nextInt(1700));
                    } catch (InterruptedException ignored) {}
                }
            } finally {
                pendingNavChain = "";
            }
        }

        String containerModule = params.getOrDefault("container_module", "").trim();
        if (containerModule.isEmpty()) containerModule = "profile";

        if (!wantFollow) {
            // Human-like unfollow flow (mirrors v2 follow click so destroy never fires cold):
            // throttled feed warm-up -> open user's profile from following list -> friendship/feed view -> dwell delay.
            warmUpFeed(auth);
            boolean useFollowingRow = "following".equals(containerModule) && !"v2".equalsIgnoreCase(mode);
            if ("v2".equalsIgnoreCase(mode) && ("following".equals(containerModule) || containerModule.isEmpty())) {
                containerModule = "profile";
            }
            if (!useFollowingRow) {
                pendingNavChain = navChainFollowingToProfile();
                try {
                    try {
                        request(auth, "GET", IG_API + "/users/" + uid + "/info/", null);
                    } catch (Throwable ignored) {}
                    if ("v2".equalsIgnoreCase(mode)) {
                        try {
                            friendshipShow(auth, uid);
                        } catch (Throwable ignored) {}
                        try {
                            request(auth, "GET", IG_API + "/feed/user/" + uid + "/?count=12", null);
                        } catch (Throwable ignored) {}
                        try {
                            Thread.sleep(1500 + new java.util.Random().nextInt(1700));
                        } catch (InterruptedException ignored) {}
                    }
                } finally {
                    pendingNavChain = "";
                }
            } else if ("v2".equalsIgnoreCase(mode)) {
                try {
                    Thread.sleep(1200 + new java.util.Random().nextInt(1300));
                } catch (InterruptedException ignored) {}
            }
        }

        String devUuid = getDeviceUuid(appContext);
        String androidId = getAndroidId(appContext);
        String navChain = wantFollow
                ? navChainSearchToProfile()
                : (("following".equals(containerModule) || "self_following".equals(containerModule))
                        ? navChainFollowing()
                        : navChainFollowingToProfile());

        Map<String, String> signedFields = new LinkedHashMap<>();
        signedFields.put("user_id", uid);
        signedFields.put("radio_type", radioType());
        signedFields.put("container_module", containerModule);
        // Real app DEX (LX/0GiT->A01 & gnv_generic_click validation_rule) requires nav_chain != null
        // for BOTH follow ("create") and unfollow ("destroy").
        signedFields.put("nav_chain", navChain);
        pendingNavChain = navChain;
        if (wantFollow) {
            signedFields.put("include_follow_friction_check", "1");
            if (!androidId.isEmpty()) signedFields.put("device_id", androidId);
            if (!lastSearchSessionId.isEmpty()) signedFields.put("chaining_session_id", lastSearchSessionId);
            if (!lastSearchSessionId.isEmpty()) signedFields.put("search_session_id", lastSearchSessionId);
            if (!lastQueryText.isEmpty()) signedFields.put("query_text", lastQueryText);
            if (!lastRankToken.isEmpty()) signedFields.put("rank_token", lastRankToken);
            signedFields.put("follow_source", "search");
            signedFields.put("entrypoint", "search_result");
            signedFields.put("delivery_class", "organic");
            signedFields.put("check_pastis", "false");
            signedFields.put("is_suggested_user", "false");
            signedFields.put("keep_notification_subscription", "false");
        }
        if (!devUuid.isEmpty()) signedFields.put("_uuid", devUuid);
        if (!auth.myUid.isEmpty()) signedFields.put("_uid", auth.myUid);

        // Real app (LX/0GjJ;->A01 & LX/02qE;->A0L) sets A0V=true -> signed_body=SIGNATURE.<json>
        Map<String, String> form = signForm(signedFields, null);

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
            boolean rateLimited = res.code == 429 || (res.body != null
                    && res.body.toLowerCase(java.util.Locale.US).contains("feedback_required"));
            return new JSONObject()
                    .put("ok", false)
                    .put("reverted", false)
                    .put("http_code", res.code)
                    .put("rate_limited", rateLimited)
                    .put("status", apiStatus)
                    .put("pk", uid)
                    .put("raw", truncate(res.body, 300));
        }

        // Unfollow responses already carry friendship_status; avoid an unnatural extra GET unless missing/still following.
        if (!wantFollow && json != null && json.has("friendship_status")) {
            JSONObject fsInline = json.optJSONObject("friendship_status");
            if (fsInline != null && !fsInline.optBoolean("following", true)) {
                return new JSONObject()
                        .put("ok", true)
                        .put("verified", true)
                        .put("reverted", false)
                        .put("following", false)
                        .put("pk", uid)
                        .put("status", apiStatus);
            }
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
        String rankToken = params.getOrDefault("rank_token", "").trim();
        if (rankToken.isEmpty()) rankToken = newUuid();

        if (maxId.isEmpty()) {
            warmUpFeed(auth);
        }

        // Matches IG DEX LX/0NuS->A05 parameters
        StringBuilder url = new StringBuilder(IG_API)
                .append("/friendships/").append(uid).append("/following/")
                .append("?count=").append(count)
                .append("&search_surface=follow_list_page")
                .append("&query=")
                .append("&includes_hashtags=false")
                .append("&enable_groups=true")
                .append("&rank_token=").append(URLEncoder.encode(rankToken, "UTF-8"));
        if (!"default".equalsIgnoreCase(order)) {
            url.append("&order=").append(URLEncoder.encode(order, "UTF-8"));
        }
        if (!maxId.isEmpty()) {
            url.append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"));
        }

        HttpResult res;
        pendingNavChain = navChainFollowing();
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
                .put("rank_token", rankToken)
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
        String mode = params.getOrDefault("mode", "v1").trim();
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
        String authorPk = "";
        try {
            HttpResult preInfo = request(auth, "GET", IG_API + "/media/" + mediaId + "/info/", null);
            JSONObject preJson = parseJson(preInfo.body);
            JSONArray preItems = preJson != null ? preJson.optJSONArray("items") : null;
            if (preItems != null && preItems.length() > 0) {
                JSONObject item0 = preItems.optJSONObject(0);
                JSONObject u0 = item0 != null ? item0.optJSONObject("user") : null;
                if (u0 != null) authorPk = u0.optString("pk", u0.optString("id", ""));
            }
        } catch (Throwable ignored) {}

        boolean isReel = url.toLowerCase(java.util.Locale.US).contains("/reel");
        String module = isReel ? "clips_viewer_clips_tab" : "feed_timeline";
        boolean wantLike = "1".equals(type);
        String actionPath = wantLike
                ? "/media/" + mediaId + "/like/"
                : "/media/" + mediaId + "/unlike/";

        // Human-like: feed warm-up before liking (real app always has feed traffic)
        if (wantLike) {
            warmUpFeed(auth);
            if ("v2".equalsIgnoreCase(mode)) {
                if (!authorPk.isEmpty()) {
                    try {
                        request(auth, "GET", IG_API + "/users/" + authorPk + "/info/", null);
                    } catch (Throwable ignored) {}
                }
                try {
                    Thread.sleep(1200 + new java.util.Random().nextInt(1300));
                } catch (InterruptedException ignored) {}
            }
        }

        // Real nav chain from DEX (LX/03dc / LX/03b1): comma-separated colon tuples
        String navChain = isReel ? navChainClips() : navChainMainFeed();
        String devUuid = getDeviceUuid(appContext);

        // Real app (LX/02ps;->A0L + LX/06uJ;->A0O(["d"])) keeps "d" unsigned and signs all other params
        Map<String, String> unsignedFields = new LinkedHashMap<>();
        unsignedFields.put("d", "0");

        Map<String, String> signedFields = new LinkedHashMap<>();
        signedFields.put("media_id", mediaId);
        signedFields.put("is_offline_request", "false");
        signedFields.put("module_name", module);
        signedFields.put("container_module", module);
        signedFields.put("nav_chain", navChain);
        signedFields.put("radio_type", radioType());
        if (!devUuid.isEmpty()) signedFields.put("_uuid", devUuid);
        if (!auth.myUid.isEmpty()) signedFields.put("_uid", auth.myUid);

        pendingNavChain = navChain;
        Map<String, String> form = signForm(signedFields, unsignedFields);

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

    // Real nav chain format from DEX (LX/03dc / LX/03b1): comma-separated colon tuples
    // matching ^(?:[^:,]+(?::[^:,]*){0,7})(?:,[^:,]+(?::[^:,]*){0,7})*$
    private static String navChainTs() {
        return Long.toString(System.currentTimeMillis() / 1000L);
    }

    private static String navChainTsOffset(long deltaSec) {
        return Long.toString((System.currentTimeMillis() / 1000L) + deltaSec);
    }

    private static String navChainMainFeed() {
        return "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTs();
    }

    private static String navChainExplore() {
        return "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-3)
                + ",ExploreFragment:explore_popular:1:tab_click:::" + navChainTs();
    }

    private static String navChainClips() {
        return "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-3)
                + ",ClipsViewerFragment:clips_viewer_clips_tab:1:clips_tab:::" + navChainTs();
    }

    private static String navChainSearchToProfile() {
        return "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-6)
                + ",SearchFragment:search:1:search_click:::" + navChainTsOffset(-3)
                + ",UserDetailFragment:profile:2:search_result:::" + navChainTs();
    }

    private static String navChainFollowing() {
        return "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-5)
                + ",UserDetailFragment:profile:1:profile_click:::" + navChainTsOffset(-2)
                + ",FollowListFragment:following:2:following_click:::" + navChainTs();
    }

    private static String navChainFollowingToProfile() {
        return "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-7)
                + ",UserDetailFragment:profile:1:profile_click:::" + navChainTsOffset(-5)
                + ",FollowListFragment:following:2:following_click:::" + navChainTsOffset(-2)
                + ",UserDetailFragment:profile:3:following_user_row:::" + navChainTs();
    }

    private static String timezoneOffsetSec() {
        try {
            java.util.TimeZone tz = java.util.TimeZone.getDefault();
            return Long.toString(tz.getOffset(System.currentTimeMillis()) / 1000L);
        } catch (Throwable ignored) {
            return "21600";
        }
    }

    private static String pigeonRawClientTime() {
        return String.format(java.util.Locale.US, "%.3f", System.currentTimeMillis() / 1000.0);
    }

    private static String getAndroidId(Context ctx) {
        String cap = capturedHeaders.get("X-IG-Android-ID");
        if (cap != null && !cap.isEmpty()) return cap;
        if (ctx != null) {
            try {
                String aid = android.provider.Settings.Secure.getString(
                        ctx.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
                if (aid != null && !aid.isEmpty()) return "android-" + aid;
            } catch (Throwable ignored) {}
        }
        return "";
    }

    private static String getDeviceUuid(Context ctx) {
        String cached = capturedDeviceUuid;
        if (cached != null && !cached.isEmpty()) return cached;
        String cap = capturedHeaders.get("X-IG-Device-ID");
        if (cap != null && !cap.isEmpty()) {
            capturedDeviceUuid = cap;
            return cap;
        }
        if (ctx != null) {
            try {
                String[] prefNames = {"com.instagram.lite", ctx.getPackageName(), "ig_bridge_cache", "AuthHeaderPrefs"};
                String[] keys = {"device_id", "bridge_device_uuid", "analytics_device_id", "uuid"};
                for (String pn : prefNames) {
                    if (pn == null || pn.isEmpty()) continue;
                    SharedPreferences sp = ctx.getSharedPreferences(pn, Context.MODE_PRIVATE);
                    for (String k : keys) {
                        String v = sp.getString(k, "").trim();
                        if (v.length() >= 16) {
                            capturedDeviceUuid = v;
                            capturedHeaders.putIfAbsent("X-IG-Device-ID", v);
                            return v;
                        }
                    }
                }
                String gen = newUuid();
                ctx.getSharedPreferences("ig_bridge_cache", Context.MODE_PRIVATE)
                        .edit().putString("bridge_device_uuid", gen).apply();
                capturedDeviceUuid = gen;
                return gen;
            } catch (Throwable ignored) {}
        }
        return newUuid();
    }

    /**
     * Real IG API signing wrapper (LX/06uJ;->A05 + LX/03Gy;->A00):
     * serializes signedFields into JSON and sends signed_body=SIGNATURE.<json>,
     * preserving any unsignedFields (like "d" on media like/unlike) as plain form params.
     */
    private static Map<String, String> signForm(Map<String, String> signedFields, Map<String, String> unsignedFields)
            throws Exception {
        JSONObject payload = new JSONObject();
        if (signedFields != null) {
            for (Map.Entry<String, String> e : signedFields.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    payload.put(e.getKey(), e.getValue());
                }
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        if (unsignedFields != null) {
            for (Map.Entry<String, String> e : unsignedFields.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    out.put(e.getKey(), e.getValue());
                }
            }
        }
        out.put("signed_body", "SIGNATURE." + payload.toString());
        return out;
    }

    private static volatile long lastFeedWarmupAt = 0L;

    // Warm-up: real app uses POST /api/v1/feed/timeline/ (LX/02wu;->A01 + LX/03cd;->A01)
    private static void warmUpFeed(AuthInfo auth) {
        long now = System.currentTimeMillis();
        if (now - lastFeedWarmupAt < 90_000L) return;
        lastFeedWarmupAt = now;
        String prevNav = pendingNavChain;
        pendingNavChain = navChainMainFeed();
        try {
            Map<String, String> feedForm = new LinkedHashMap<>();
            feedForm.put("reason", "cold_start_fetch");
            feedForm.put("is_pull_to_refresh", "0");
            feedForm.put("is_first_request_after_signup", "0");
            feedForm.put("bloks_versioning_id", BLOKS_VERSION_ID);
            feedForm.put("timezone_offset", timezoneOffsetSec());
            feedForm.put("feed_view_info", "[]");
            feedForm.put("client_recorded_request_time_ms", Long.toString(System.currentTimeMillis()));
            String devUuid = getDeviceUuid(appContext);
            if (!devUuid.isEmpty()) feedForm.put("_uuid", devUuid);
            if (!auth.myUid.isEmpty()) feedForm.put("_uid", auth.myUid);
            request(auth, "POST", IG_API + "/feed/timeline/", feedForm);
        } catch (Throwable ignored) {
        } finally {
            pendingNavChain = prevNav;
        }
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

    private static boolean isNativeReady() {
        boolean hasAsync = capturedAsyncService != null && asyncStartMethod != null
                && slCtor != null && nMgIface != null;
        boolean hasSync = syncSendMethod != null && syncReqClass != null;
        return USE_NATIVE && (hasAsync || hasSync)
                && igReqClass != null && capturedPolicy != null && headerClass != null;
    }

    private static HttpResult request(AuthInfo auth, String method, String urlStr, Map<String, String> form)
            throws Exception {
        // v3: prefer the app's own Tigon/AsyncHttpService/SyncHttpService transport
        // (identical TLS/JA3, HTTP/2/3, header ordering, and Tigon auth).
        if (isNativeReady()) {
            try {
                HttpResult nr = nativeRequest(auth, method, urlStr, form);
                if (nr != null && nr.body != null && !nr.body.isEmpty()) return nr;
            } catch (Throwable ex) {
                Log.w(TAG, "native failed, falling back: " + ex.getMessage());
            }
        }
        return javaRequest(auth, method, urlStr, form);
    }

    private static Map<String, String> buildRequestHeaders(AuthInfo auth, boolean includeAuthHeaders) {
        Map<String, String> hdrs = new LinkedHashMap<>();
        if (includeAuthHeaders) {
            if (auth.bearer != null && !auth.bearer.startsWith("Cookie:")) {
                hdrs.put("Authorization", auth.bearer);
            }
            if (capturedMid != null && !capturedMid.isEmpty()) {
                hdrs.put("X-MID", capturedMid);
            }
        }
        hdrs.put("User-Agent", capturedHeaders.getOrDefault("User-Agent", userAgent()));
        hdrs.put("X-IG-App-ID", capturedHeaders.getOrDefault("X-IG-App-ID", IG_APP_ID));
        hdrs.put("X-IG-Connection-Type", capturedHeaders.getOrDefault("X-IG-Connection-Type", "WIFI"));
        hdrs.put("Accept-Language", capturedHeaders.getOrDefault("Accept-Language", "en-US"));
        hdrs.put("X-IG-Capabilities", capturedHeaders.getOrDefault("X-IG-Capabilities", DEFAULT_CAPABILITIES));
        hdrs.put("X-IG-App-Locale", capturedHeaders.getOrDefault("X-IG-App-Locale", "en_US"));
        hdrs.put("X-IG-Device-Locale", capturedHeaders.getOrDefault("X-IG-Device-Locale", "en_US"));
        hdrs.put("X-IG-Mapped-Locale", capturedHeaders.getOrDefault("X-IG-Mapped-Locale", "en_US"));
        hdrs.put("X-Bloks-Version-Id", capturedHeaders.getOrDefault("X-Bloks-Version-Id", BLOKS_VERSION_ID));
        hdrs.put("X-Bloks-Is-Layout-RTL", capturedHeaders.getOrDefault("X-Bloks-Is-Layout-RTL", "false"));
        hdrs.put("X-FB-HTTP-Engine", capturedHeaders.getOrDefault("X-FB-HTTP-Engine", "Tigon/Liger"));
        hdrs.put("X-IG-Timezone-Offset", capturedHeaders.getOrDefault("X-IG-Timezone-Offset", timezoneOffsetSec()));
        hdrs.put("X-IG-Device-Timezone",
                capturedHeaders.getOrDefault("X-IG-Device-Timezone", java.util.TimeZone.getDefault().getID()));
        String devUuid = getDeviceUuid(appContext);
        if (!devUuid.isEmpty()) hdrs.put("X-IG-Device-ID", devUuid);
        String aid = getAndroidId(appContext);
        if (!aid.isEmpty()) hdrs.put("X-IG-Android-ID", aid);
        hdrs.put("X-Pigeon-Session-Id", capturedHeaders.getOrDefault("X-Pigeon-Session-Id", SESSION_PIGEON_ID));
        hdrs.put("X-Pigeon-Rawclienttime", pigeonRawClientTime());
        if (!pendingNavChain.isEmpty()) {
            hdrs.put("X-IG-Nav-Chain", pendingNavChain);
        }
        for (Map.Entry<String, String> h : capturedHeaders.entrySet()) {
            String k = h.getKey();
            String kl = k.toLowerCase(java.util.Locale.US);
            if (kl.equals("authorization") || kl.equals("x-mid")
                    || kl.equals("x-ig-nav-chain") || kl.equals("x-pigeon-rawclienttime")) continue;
            if (!includeAuthHeaders && kl.startsWith("ig-u-")) continue;
            if (!hdrs.containsKey(k)) {
                hdrs.put(k, h.getValue());
            }
        }
        return hdrs;
    }

    /** Human-like warmup sequence: feed timeline, reels_tray, and randomized inbox/explore/reels checks. */
    private static JSONObject handleWarmup(Map<String, String> params) throws Exception {
        AuthInfo auth = findAuth();
        if (auth == null || auth.bearer == null || auth.bearer.isEmpty()) {
            return new JSONObject().put("ok", false).put("error", "no_auth");
        }
        java.util.Random rng = new java.util.Random();
        org.json.JSONArray steps = new org.json.JSONArray();
        String mode = params.getOrDefault("mode", "standard");

        // 1. Home feed timeline (force fresh call with authentic nav chain)
        pendingNavChain = navChainMainFeed();
        try {
            Map<String, String> feedForm = new LinkedHashMap<>();
            feedForm.put("reason", "pull_to_refresh");
            feedForm.put("is_pull_to_refresh", "1");
            feedForm.put("is_first_request_after_signup", "0");
            feedForm.put("bloks_versioning_id", BLOKS_VERSION_ID);
            feedForm.put("timezone_offset", timezoneOffsetSec());
            feedForm.put("feed_view_info", "[]");
            feedForm.put("client_recorded_request_time_ms", Long.toString(System.currentTimeMillis()));
            String devUuid = getDeviceUuid(appContext);
            if (!devUuid.isEmpty()) feedForm.put("_uuid", devUuid);
            if (!auth.myUid.isEmpty()) feedForm.put("_uid", auth.myUid);
            HttpResult r = request(auth, "POST", IG_API + "/feed/timeline/", feedForm);
            JSONObject j = parseJson(r.body);
            if (isLockedError(r.code, j, r.body)) {
                return lockedJson(r.code, j != null ? j.optString("message", "") : "", r.body);
            }
            steps.put("feed_timeline:" + r.code);
        } finally {
            pendingNavChain = "";
        }
        Thread.sleep(1100 + rng.nextInt(1400));

        // 2. Story tray (every real app open fetches reels_tray)
        pendingNavChain = navChainMainFeed();
        try {
            HttpResult r = request(auth, "GET",
                    IG_API + "/feed/reels_tray/?reason=pull_to_refresh&timezone_offset=" + timezoneOffsetSec(), null);
            JSONObject j = parseJson(r.body);
            if (isLockedError(r.code, j, r.body)) {
                return lockedJson(r.code, j != null ? j.optString("message", "") : "", r.body);
            }
            steps.put("reels_tray:" + r.code);
        } finally {
            pendingNavChain = "";
        }

        if (!"light".equalsIgnoreCase(mode)) {
            Thread.sleep(1400 + rng.nextInt(1800));
            int pick = rng.nextInt(3);
            if (pick == 0) {
                // Activity / Notifications inbox
                pendingNavChain = "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-3)
                        + ",NewsfeedYouFragment:newsfeed_you:1:tab_click:::" + navChainTs();
                try {
                    HttpResult r = request(auth, "GET", IG_API + "/news/inbox/?mark_as_seen=false&timezone_offset=" + timezoneOffsetSec(), null);
                    steps.put("news_inbox:" + r.code);
                } finally {
                    pendingNavChain = "";
                }
            } else if (pick == 1) {
                // Direct inbox check
                pendingNavChain = "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-3)
                        + ",DirectInboxFragment:direct_inbox:1:inbox_click:::" + navChainTs();
                try {
                    HttpResult r = request(auth, "GET",
                            IG_API + "/direct_v2/inbox/?visual_message_return_type=unseen&thread_message_limit=10&persistentBadging=true&limit=20", null);
                    steps.put("direct_inbox:" + r.code);
                } finally {
                    pendingNavChain = "";
                }
            } else {
                // Explore / Reels browse
                JSONObject b = handleBrowse(params);
                if (b != null && b.optBoolean("locked", false)) return b;
                steps.put("explore_reels:ok");
            }
        }
        return new JSONObject()
                .put("ok", true)
                .put("steps", steps)
                .put("device", DeviceSpoofer.activeLabel());
    }

    private static JSONObject buildDeviceMetaJson() throws Exception {
        DeviceSpoofer.DeviceProfile p = DeviceSpoofer.getActiveProfile();
        return new JSONObject()
                .put("manufacturer", p != null ? p.manufacturer : Build.MANUFACTURER)
                .put("model", p != null ? p.model : Build.MODEL)
                .put("android_version", Build.VERSION.SDK_INT)
                .put("android_release", Build.VERSION.RELEASE);
    }

    private static HttpResult ruploadBinary(
            AuthInfo auth,
            String endpointPath,
            String entityName,
            String contentType,
            String ruploadParamsJson,
            byte[] data) throws Exception {
        AppProxy.route(appContext);
        Proxy proxy = AppProxy.javaProxy(appContext);
        String urlStr = "https://i.instagram.com" + endpointPath;
        HttpURLConnection conn = (HttpURLConnection) (proxy != null
                ? new URL(urlStr).openConnection(proxy)
                : new URL(urlStr).openConnection());
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(25000);
        conn.setReadTimeout(60000);
        if (auth.bearer != null && auth.bearer.startsWith("Cookie:")) {
            String ck = auth.bearer.substring(7);
            conn.setRequestProperty("Cookie", ck);
            String csrf = extractCookieParam(ck, "csrftoken");
            if (!csrf.isEmpty()) conn.setRequestProperty("X-CSRFToken", csrf);
        }
        for (Map.Entry<String, String> h : buildRequestHeaders(auth, true).entrySet()) {
            conn.setRequestProperty(h.getKey(), h.getValue());
        }
        conn.setRequestProperty("X-Instagram-Rupload-Params", ruploadParamsJson);
        conn.setRequestProperty("X-Entity-Name", entityName);
        conn.setRequestProperty("X-Entity-Length", Integer.toString(data.length));
        conn.setRequestProperty("X-Entity-Type", contentType);
        conn.setRequestProperty("Offset", "0");
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        conn.setRequestProperty("X-FB-HTTP-Engine", "Tigon/Liger");
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(data.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(data);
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

    /** Uploads JPEG cover thumbnail for a video story or reel using the shared upload_id. */
    private static JSONObject handleUploadCover(Map<String, String> params, byte[] bytes) throws Exception {
        if (bytes == null || bytes.length == 0) {
            return new JSONObject().put("ok", false).put("error", "empty_cover_bytes");
        }
        AuthInfo auth = findAuth();
        if (auth == null || auth.bearer == null || auth.bearer.isEmpty()) {
            return new JSONObject().put("ok", false).put("error", "no_auth");
        }
        String uploadId = params.getOrDefault("upload_id", Long.toString(System.currentTimeMillis()));
        int width = parseInt(params.get("width"), 1080);
        int height = parseInt(params.get("height"), 1920);
        long randHash = 1000000000L + (Math.abs(new java.util.Random().nextLong()) % 8999999999L);
        String entityName = uploadId + "_0_" + randHash;
        JSONObject rp = new JSONObject()
                .put("media_type", 2)
                .put("upload_id", uploadId)
                .put("upload_media_height", height)
                .put("upload_media_width", width)
                .put("xsharing_user_ids", "[]")
                .put("image_compression", "{\"lib_name\":\"moz\",\"lib_version\":\"3.1.m\",\"quality\":\"80\"}")
                .put("retry_context", "{\"num_step_auto_retry\":0,\"num_reupload\":0,\"num_step_manual_retry\":0}");
        HttpResult r = ruploadBinary(auth, "/rupload_igphoto/" + entityName, entityName, "image/jpeg", rp.toString(), bytes);
        JSONObject j = parseJson(r.body);
        if (isLockedError(r.code, j, r.body)) {
            return lockedJson(r.code, j != null ? j.optString("message", "") : "", r.body);
        }
        return new JSONObject()
                .put("ok", r.code >= 200 && r.code < 300)
                .put("http_code", r.code)
                .put("upload_id", uploadId)
                .put("raw", truncate(r.body, 300));
    }

    /** Uploads mutated photo or video and configures it as Story, Feed Post, or Reel. */
    private static JSONObject handleUploadMedia(Map<String, String> params, byte[] bytes) throws Exception {
        if (bytes == null || bytes.length == 0) {
            return new JSONObject().put("ok", false).put("error", "empty_media_bytes");
        }
        AuthInfo auth = findAuth();
        if (auth == null || auth.bearer == null || auth.bearer.isEmpty()) {
            return new JSONObject().put("ok", false).put("error", "no_auth");
        }
        String kind = params.getOrDefault("kind", "story").trim().toLowerCase(java.util.Locale.US);
        String mediaType = params.getOrDefault("type", "photo").trim().toLowerCase(java.util.Locale.US);
        boolean isVideo = "video".equals(mediaType) || "reel".equals(kind);
        String uploadId = params.getOrDefault("upload_id", Long.toString(System.currentTimeMillis()));
        int width = parseInt(params.get("width"), 1080);
        int height = parseInt(params.get("height"), "post".equals(kind) ? 1080 : 1920);
        int durationMs = parseInt(params.get("duration_ms"), 5000);
        String caption = params.getOrDefault("caption", "");

        long randHash = 1000000000L + (Math.abs(new java.util.Random().nextLong()) % 8999999999L);
        String entityName = uploadId + "_0_" + randHash;
        String endpoint = isVideo ? ("/rupload_igvideo/" + entityName) : ("/rupload_igphoto/" + entityName);
        String mime = isVideo ? "video/mp4" : "image/jpeg";

        JSONObject rp = new JSONObject()
                .put("media_type", isVideo ? 2 : 1)
                .put("upload_id", uploadId)
                .put("upload_media_height", height)
                .put("upload_media_width", width)
                .put("xsharing_user_ids", "[]")
                .put("retry_context", "{\"num_step_auto_retry\":0,\"num_reupload\":0,\"num_step_manual_retry\":0}");
        if (isVideo) {
            rp.put("upload_media_duration_ms", durationMs);
            if ("reel".equals(kind)) {
                rp.put("is_clips_video", "1");
            } else {
                rp.put("for_album", "1");
            }
        } else {
            rp.put("image_compression", "{\"lib_name\":\"moz\",\"lib_version\":\"3.1.m\",\"quality\":\"80\"}");
        }

        HttpResult upRes = ruploadBinary(auth, endpoint, entityName, mime, rp.toString(), bytes);
        JSONObject upJson = parseJson(upRes.body);
        if (isLockedError(upRes.code, upJson, upRes.body)) {
            return lockedJson(upRes.code, upJson != null ? upJson.optString("message", "") : "", upRes.body);
        }
        if (upRes.code < 200 || upRes.code >= 300) {
            return new JSONObject()
                    .put("ok", false)
                    .put("stage", "rupload")
                    .put("http_code", upRes.code)
                    .put("error", truncate(upRes.body, 400));
        }

        // Brief realistic processing delay before configure
        Thread.sleep(isVideo ? 2200L : 900L);

        long nowSec = System.currentTimeMillis() / 1000L;
        String devUuid = getDeviceUuid(appContext);
        String camSession = newUuid();
        JSONObject payload = new JSONObject();
        payload.put("upload_id", uploadId);
        payload.put("source_type", "4");
        payload.put("timezone_offset", timezoneOffsetSec());
        payload.put("camera_session_id", camSession);
        payload.put("_uuid", devUuid);
        if (!auth.myUid.isEmpty()) payload.put("_uid", auth.myUid);
        payload.put("device", buildDeviceMetaJson());
        payload.put("extra", new JSONObject().put("source_width", width).put("source_height", height));
        payload.put("edits", new JSONObject()
                .put("crop_original_size", new org.json.JSONArray().put(width).put(height))
                .put("crop_center", new org.json.JSONArray().put(0.0).put(0.0))
                .put("crop_zoom", 1.0));

        String cfgUrl;
        if ("story".equals(kind)) {
            payload.put("configure_mode", "1");
            payload.put("camera_entry_point", "360");
            payload.put("client_shared_at", Long.toString(nowSec - 2));
            payload.put("client_timestamp", Long.toString(nowSec));
            if (isVideo) {
                double durSec = durationMs / 1000.0;
                payload.put("length", durSec);
                payload.put("video_result", "");
                payload.put("clips", new org.json.JSONArray().put(
                        new JSONObject().put("length", durSec).put("source_type", "4")));
                cfgUrl = IG_API + "/media/configure_to_story/?video=1";
            } else {
                cfgUrl = IG_API + "/media/configure_to_story/";
            }
            pendingNavChain = "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-5)
                    + ",QuickCaptureFragment:reel_composer_camera:1:camera_click:::" + navChainTs();
        } else if ("reel".equals(kind) || isVideo) {
            double durSec = durationMs / 1000.0;
            payload.put("caption", caption);
            payload.put("clips_share_preview_to_feed", "1");
            payload.put("length", durSec);
            payload.put("video_result", "");
            payload.put("clips", new org.json.JSONArray().put(
                    new JSONObject().put("length", durSec).put("source_type", "4")));
            cfgUrl = IG_API + "/media/configure_to_clips/?video=1";
            pendingNavChain = "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-6)
                    + ",ClipsShareSheetFragment:clips_share_sheet:1:share_click:::" + navChainTs();
        } else {
            payload.put("caption", caption);
            payload.put("scene_capture_type", "");
            cfgUrl = IG_API + "/media/configure/";
            pendingNavChain = "MainFeedFragment:feed_timeline:0:warm_start:::" + navChainTsOffset(-6)
                    + ",FollowersShareFragment:metadata_followers_share:1:share_click:::" + navChainTs();
        }

        Map<String, String> form = new LinkedHashMap<>();
        form.put("signed_body", "SIGNATURE." + payload.toString());
        HttpResult cfgRes;
        try {
            cfgRes = request(auth, "POST", cfgUrl, form);
        } finally {
            pendingNavChain = "";
        }
        JSONObject cfgJson = parseJson(cfgRes.body);
        if (isLockedError(cfgRes.code, cfgJson, cfgRes.body)) {
            return lockedJson(cfgRes.code, cfgJson != null ? cfgJson.optString("message", "") : "", cfgRes.body);
        }
        boolean ok = cfgRes.code >= 200 && cfgRes.code < 300
                && cfgJson != null && "ok".equalsIgnoreCase(cfgJson.optString("status", ""));
        String mediaId = cfgJson != null && cfgJson.optJSONObject("media") != null
                ? cfgJson.optJSONObject("media").optString("id", "") : "";
        return new JSONObject()
                .put("ok", ok)
                .put("kind", kind)
                .put("type", isVideo ? "video" : "photo")
                .put("http_code", cfgRes.code)
                .put("upload_id", uploadId)
                .put("media_id", mediaId)
                .put("error", ok ? "" : truncate(cfgRes.body, 400));
    }

    /** Egress IP as seen from THIS app process (proxy or VPN path), for per-account routing checks. */
    private static JSONObject handleIp() {
        try {
            AppProxy.route(appContext);
            Proxy proxy = AppProxy.javaProxy(appContext);
            URL url = new URL("https://cloudflare.com/cdn-cgi/trace");
            HttpURLConnection conn = (HttpURLConnection) (proxy != null
                    ? url.openConnection(proxy)
                    : url.openConnection());
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", "curl/8.0.1");
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                try (InputStream is = in) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) > 0) sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                }
            }
            String body = sb.toString();
            return new JSONObject()
                    .put("ok", code >= 200 && code < 300)
                    .put("http_code", code)
                    .put("ip", firstMatch(body, "ip"))
                    .put("colo", firstMatch(body, "colo"))
                    .put("warp", firstMatch(body, "warp"))
                    .put("proxy", AppProxy.currentServer(appContext));
        } catch (Throwable ex) {
            try {
                return new JSONObject().put("ok", false).put("error", String.valueOf(ex.getMessage()));
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static String firstMatch(String body, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^" + key + "=(.+)$", java.util.regex.Pattern.MULTILINE)
                .matcher(body);
        return m.find() ? m.group(1).trim() : "";
    }

    private static JSONObject handleProxy(Map<String, String> params) throws Exception {
        String off = params.get("off");
        String enabled = params.get("enabled");
        String server = params.get("server");
        if ("1".equals(off) || "true".equalsIgnoreCase(off) || "0".equals(enabled) || "false".equalsIgnoreCase(enabled)) {
            AppProxy.disable(appContext);
        } else if (server != null) {
            AppProxy.setServer(appContext, server);
        }
        String cur = AppProxy.currentServer(appContext);
        return new JSONObject()
                .put("ok", true)
                .put("enabled", !cur.isEmpty())
                .put("server", cur)
                .put("tigon_live", AppProxy.hasLiveTigon());
    }

    private static HttpResult javaRequest(AuthInfo auth, String method, String urlStr, Map<String, String> form)
            throws Exception {
        AppProxy.route(appContext);
        Proxy proxy = AppProxy.javaProxy(appContext);
        HttpURLConnection conn = (HttpURLConnection) (proxy != null
                ? new URL(urlStr).openConnection(proxy)
                : new URL(urlStr).openConnection());
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        if (auth.bearer != null && auth.bearer.startsWith("Cookie:")) {
            String ck = auth.bearer.substring(7);
            conn.setRequestProperty("Cookie", ck);
            String csrf = extractCookieParam(ck, "csrftoken");
            if (!csrf.isEmpty()) conn.setRequestProperty("X-CSRFToken", csrf);
        }
        for (Map.Entry<String, String> h : buildRequestHeaders(auth, true).entrySet()) {
            conn.setRequestProperty(h.getKey(), h.getValue());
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
        // LX/03tz: 1 = POST, 3 = GET
        Integer methodInt = isPost
                ? (capturedMethodPost != null ? capturedMethodPost : Integer.valueOf(1))
                : (capturedMethodGet != null ? capturedMethodGet : Integer.valueOf(3));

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
            final String ctMethodName = capturedContentTypeMethod;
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
                            String mn = m.getName();
                            if (ctMethodName != null) {
                                return ctMethodName.equals(mn) ? contentTypeHdr : null;
                            }
                            return ("Bum".equals(mn) || "Bup".equals(mn)) ? contentTypeHdr : null;
                        }
                        return null;
                    });
        }

        // TigonServiceLayer attaches Authorization, X-MID, and IG-U-* natively via IGTigonAuthHandler.
        java.util.List<Object> hdrs = new java.util.ArrayList<>();
        for (Map.Entry<String, String> h : buildRequestHeaders(auth, false).entrySet()) {
            hdrs.add(newHeader(h.getKey(), h.getValue()));
        }

        Object igReq = igCtor.newInstance(
                capturedAuthHandler, bodyProxy, methodInt, urlStr, hdrs, new LinkedHashMap<>(),
                Boolean.TRUE, Boolean.FALSE, Boolean.FALSE);

        // Preferred path: AsyncHttpService (LX/01xx.startRequest -> TigonServiceLayer) directly
        if (capturedAsyncService != null && asyncStartMethod != null && slCtor != null && nMgIface != null) {
            final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            final ByteArrayOutputStream baos = new ByteArrayOutputStream();
            final int[] statusHolder = new int[]{0};
            final java.io.IOException[] errHolder = new java.io.IOException[]{null};
            Object nMgProxy = java.lang.reflect.Proxy.newProxyInstance(
                    nMgIface.getClassLoader(),
                    new Class<?>[]{nMgIface},
                    (proxy, m, args) -> {
                        String mn = m.getName();
                        if ("onResponseStarted".equals(mn) && args != null && args.length > 0 && args[0] != null) {
                            Object info = args[0];
                            int code = 0;
                            for (java.lang.reflect.Field f : info.getClass().getDeclaredFields()) {
                                if (f.getType() == int.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                                    f.setAccessible(true);
                                    int v = f.getInt(info);
                                    if ("A01".equals(f.getName())) {
                                        code = v;
                                        break;
                                    } else if (code == 0 && v >= 100 && v <= 599) {
                                        code = v;
                                    }
                                }
                            }
                            statusHolder[0] = code;
                        } else if ("onNewData".equals(mn) && args != null && args.length > 0
                                && args[0] instanceof java.nio.ByteBuffer) {
                            java.nio.ByteBuffer bb = (java.nio.ByteBuffer) args[0];
                            int rem = bb.remaining();
                            if (rem > 0) {
                                byte[] tmp = new byte[rem];
                                bb.get(tmp);
                                synchronized (baos) {
                                    baos.write(tmp);
                                }
                            }
                        } else if ("onComplete".equals(mn)) {
                            latch.countDown();
                        } else if ("onFailed".equals(mn)) {
                            if (args != null && args.length > 0 && args[0] instanceof java.io.IOException) {
                                errHolder[0] = (java.io.IOException) args[0];
                            }
                            latch.countDown();
                        }
                        return null;
                    });
            Object sl = slCtor.newInstance(nMgProxy, capturedPolicy);
            asyncStartMethod.invoke(capturedAsyncService, igReq, capturedPolicy, sl);
            if (!latch.await(20, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new java.io.IOException("Tigon async timeout");
            }
            if (errHolder[0] != null && baos.size() == 0 && statusHolder[0] == 0) {
                throw errHolder[0];
            }
            byte[] rawBytes;
            synchronized (baos) {
                rawBytes = baos.toByteArray();
            }
            rawBytes = maybeGunzip(rawBytes);
            String bodyStr = new String(rawBytes, StandardCharsets.UTF_8);
            HttpResult out = new HttpResult();
            out.code = statusHolder[0] > 0 ? statusHolder[0] : 200;
            out.body = bodyStr;
            if (!bodyStr.isEmpty()) nativeVerified = true;
            Log.i(TAG, "tigon_async " + method + " " + urlStr + " -> " + out.code + " len=" + bodyStr.length());
            return out;
        }

        // Secondary path: SyncHttpService (LX/02sy.A00)
        if (syncSendMethod == null || syncReqClass == null) return null;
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
                        byte[] rawBytes = maybeGunzip(baos.toByteArray());
                        bodyStr = new String(rawBytes, StandardCharsets.UTF_8);
                    }
                }
            }
        }
        HttpResult out = new HttpResult();
        out.code = statusCode > 0 ? statusCode : 200;
        out.body = bodyStr;
        if (out.body != null && !out.body.isEmpty()) {
            nativeVerified = true;
        }
        Log.i(TAG, "native " + method + " " + urlStr + " -> " + out.code
                + " bodyObj=" + (respBody != null ? respBody.getClass().getName() : "null")
                + " len=" + bodyStr.length()
                + " head=" + truncate(bodyStr, 120).replace('\n', ' '));
        return out;
    }

    private static byte[] maybeGunzip(byte[] rawBytes) {
        if (rawBytes != null && rawBytes.length >= 2
                && rawBytes[0] == (byte) 0x1f && rawBytes[1] == (byte) 0x8b) {
            try (java.util.zip.GZIPInputStream gis =
                         new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(rawBytes))) {
                ByteArrayOutputStream ungzip = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = gis.read(buf)) > 0) ungzip.write(buf, 0, n);
                return ungzip.toByteArray();
            } catch (Throwable ignored) {}
        }
        return rawBytes != null ? rawBytes : new byte[0];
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
