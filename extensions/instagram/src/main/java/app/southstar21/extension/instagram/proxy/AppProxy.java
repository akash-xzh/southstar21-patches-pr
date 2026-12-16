package app.southstar21.extension.instagram.proxy;

import android.content.Context;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Locale;
import java.util.regex.Pattern;

import app.southstar21.extension.instagram.settings.BooleanSetting;
import app.southstar21.extension.instagram.settings.Icons;
import app.southstar21.extension.instagram.settings.PatchSettings;
import app.southstar21.extension.instagram.settings.Setting;
import app.southstar21.extension.instagram.settings.Settings;
import app.southstar21.extension.instagram.settings.StringSetting;

/**
 * App-only HTTP proxy (ported from HushGram).
 *
 * <p>Sets Java's http.proxyHost/https.proxyHost and port properties inside this app's process
 * only. Instagram Main's TigonServiceLayer.getProxyHostAndPort() and Java HttpURLConnection
 * both read these properties; InstagramBridge also passes an explicit java.net.Proxy when
 * enabled so Lite and Main bridge calls always honor it.
 */
@SuppressWarnings("unused")
public final class AppProxy {
    private static final String[] HOST_PROPERTIES = {"https.proxyHost", "http.proxyHost"};
    private static final String[] PORT_PROPERTIES = {"https.proxyPort", "http.proxyPort"};

    private static final String LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final Pattern HOST = Pattern.compile(LABEL + "(?:\\." + LABEL + ")*");
    private static final Pattern NUMBERS = Pattern.compile("[0-9.]+");
    private static final Pattern PORT = Pattern.compile("[0-9]{1,5}");

    public static final BooleanSetting ENABLED = new BooleanSetting(
            "app_proxy",
            "Use app-only proxy",
            "Send Instagram traffic through the HTTP proxy server below without changing other apps.",
            false,
            false);

    public static final StringSetting SERVER = new StringSetting(
            "app_proxy_server",
            "Proxy server",
            "HTTP proxy as host:port (e.g. 127.0.0.1:10801).",
            "127.0.0.1:10801",
            128)
            .shownWhen(ENABLED);

    public static final PatchSettings SETTINGS = new PatchSettings(
            "app_proxy",
            "App-only proxy",
            "Routes Instagram through an HTTP proxy without changing system proxy settings.",
            AppProxy::isIncluded,
            new Setting[]{ENABLED, SERVER})
            .icon(Icons.Glyph.SHIELD, 0xFF0A84FF)
            .about("Routes this Instagram instance through an HTTP proxy (host:port) while leaving other "
                    + "apps and the phone's Wi-Fi/VPN settings untouched.",
                    "Can also be changed live via the bridge /proxy?server=host:port endpoint.");

    private static volatile boolean appliedByUs = false;
    private static volatile Object tigonHolder = null;
    private static volatile java.lang.reflect.Method setSystemProxyMethod = null;

    private AppProxy() {
    }

    public static void captureTigonHolder(Object holder) {
        if (holder == null) return;
        tigonHolder = holder;
        if (setSystemProxyMethod == null) {
            try {
                java.lang.reflect.Method m = holder.getClass().getDeclaredMethod(
                        "setSystemProxyHostAndPort", String.class, int.class);
                m.setAccessible(true);
                setSystemProxyMethod = m;
            } catch (Throwable ignored) {
            }
        }
        String set = activeServer();
        if (set != null) {
            int colon = set.lastIndexOf(':');
            pushToTigon(set.substring(0, colon), Integer.parseInt(set.substring(colon + 1)));
        }
    }

    public static boolean hasLiveTigon() {
        return tigonHolder != null && setSystemProxyMethod != null;
    }

    private static boolean pushToTigon(String host, int port) {
        Object h = tigonHolder;
        java.lang.reflect.Method m = setSystemProxyMethod;
        if (h == null || m == null) return false;
        try {
            m.invoke(h, host == null ? "" : host, port);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isIncluded() {
        return false;
    }

    /** Called at the start of TigonServiceLayer.getProxyHostAndPort() and on bridge init. */
    public static void route() {
        try {
            String set = activeServer();
            if (set == null) {
                if (appliedByUs) {
                    for (String p : HOST_PROPERTIES) System.clearProperty(p);
                    for (String p : PORT_PROPERTIES) System.clearProperty(p);
                    appliedByUs = false;
                }
                return;
            }
            int colon = set.lastIndexOf(':');
            String host = set.substring(0, colon);
            String port = set.substring(colon + 1);
            for (String p : HOST_PROPERTIES) System.setProperty(p, host);
            for (String p : PORT_PROPERTIES) System.setProperty(p, port);
            appliedByUs = true;
        } catch (Throwable ignored) {
        }
    }

    public static void route(Context context) {
        if (context != null) {
            try {
                Settings.init(context);
            } catch (Throwable ignored) {
            }
        }
        route();
    }

    public static Proxy javaProxy(Context context) {
        if (context != null) {
            try {
                Settings.init(context);
            } catch (Throwable ignored) {
            }
        }
        String set = activeServer();
        if (set == null) return null;
        int colon = set.lastIndexOf(':');
        String host = set.substring(0, colon);
        int port = Integer.parseInt(set.substring(colon + 1));
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, port));
    }

    public static String currentServer(Context context) {
        if (context != null) {
            try {
                Settings.init(context);
            } catch (Throwable ignored) {
            }
        }
        String s = activeServer();
        return s == null ? "" : s;
    }

    public static String setServer(Context context, String raw) {
        if (context != null) Settings.init(context);
        String norm = normalize(raw);
        if (norm == null) {
            throw new IllegalArgumentException("invalid proxy server (expected host:port): " + raw);
        }
        if (norm.isEmpty()) {
            ENABLED.set(false);
            SERVER.set("");
            route();
            return "";
        }
        SERVER.set(norm);
        ENABLED.set(true);
        route();
        int colon = norm.lastIndexOf(':');
        pushToTigon(norm.substring(0, colon), Integer.parseInt(norm.substring(colon + 1)));
        return norm;
    }

    public static void disable(Context context) {
        if (context != null) Settings.init(context);
        ENABLED.set(false);
        route();
        pushToTigon("", 0);
    }

    private static String activeServer() {
        try {
            if (!ENABLED.get()) return null;
            String server = normalize(SERVER.get());
            return server == null || server.isEmpty() ? null : server;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String normalize(String text) {
        if (text == null) return null;
        String server = text.trim();
        if (server.isEmpty()) return "";
        if (server.regionMatches(true, 0, "http://", 0, 7)) server = server.substring(7);
        if (server.endsWith("/")) server = server.substring(0, server.length() - 1);
        int colon = server.indexOf(':');
        if (colon <= 0 || colon != server.lastIndexOf(':')) return null;
        String host = server.substring(0, colon).toLowerCase(Locale.ROOT);
        String port = server.substring(colon + 1);
        if (host.length() > 253 || !HOST.matcher(host).matches() || !PORT.matcher(port).matches()) return null;
        if (NUMBERS.matcher(host).matches() && !ipv4(host)) return null;
        int number = Integer.parseInt(port);
        if (number < 1 || number > 65535) return null;
        return host + ":" + number;
    }

    private static boolean ipv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3 || Integer.parseInt(part) > 255) return false;
        }
        return true;
    }
}
