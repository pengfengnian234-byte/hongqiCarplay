package com.carup.car.wireless;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * read-only client for the dashboard (cluster) managed hotspot.
 *
 * Contract copied from the reference APK:
 *   authority : com.hs5.clustercontrol.hotspot
 *   method    : getManagedHotspot
 *   bundle    : version=1, managed=Boolean, ready=Boolean,
 *               ssid=String (<=32 UTF-8 bytes, no NUL),
 *               password=String (8..63 printable ASCII),
 *               channel=Integer (must be 149)
 *
 * This class never writes settings, never opens/closes the AP and never logs
 * the password. Provider identity is verified against the audited signature.
 */
public final class ClusterManagedHotspotProvider {

    private static final String TAG = "P66-HOTSPOT";
    private static final String AUTHORITY = "com.hs5.clustercontrol.hotspot";
    private static final String PACKAGE = "com.hs5.clustercontrol";
    private static final String SIGNATURE_SHA256 =
            "cfcd83c318a83899e36f2aa705fb219b0d6851f330c23c9a4550964d70a5d7e4";
    private static final Uri URI = Uri.parse("content://" + AUTHORITY);

    private static final long TOTAL_BUDGET_MS = 240000L;

    private static final long RETRY_DELAY_MS = 3000L;
    private static final int EXPECTED_CHANNEL = 149;

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "p66-hotspot-provider");
        t.setDaemon(true);
        return t;
    });

    public static final class Result {
        public final boolean ok;
        public final boolean providerPresent;
        public final String ssid;
        public final String password;
        public final int channel;
        public final String iface;
        public final String reason;

        Result(boolean ok, boolean providerPresent, String ssid, String password, int channel, String reason) {
            this(ok, providerPresent, ssid, password, channel, null, reason);
        }

        Result(boolean ok, boolean providerPresent, String ssid, String password, int channel, String iface, String reason) {
            this.ok = ok;
            this.providerPresent = providerPresent;
            this.ssid = ssid;
            this.password = password;
            this.channel = channel;
            this.iface = iface;
            this.reason = reason;
        }

        public String describe() {
            return "ok=" + ok + " present=" + providerPresent
                    + " ssidLen=" + (ssid == null ? -1 : ssid.length())
                    + " passLen=" + (password == null ? -1 : password.length())
                    + " channel=" + channel
                    + " iface=" + (iface == null ? "" : iface)
                    + " reason=" + reason;
        }
    }

    private ClusterManagedHotspotProvider() {
    }

    public static boolean isExternalAvailable(Context context) {
        return providerPresent(context);
    }

    public static boolean isSelfAvailable(Context context) {
        if (context == null) {
            return false;
        }
        try {
            PackageManager pm = context.getPackageManager();
            String pkg = context.getPackageName();
            ProviderInfo info = pm.resolveContentProvider(CarUpManagedHotspotProvider.authorityFor(context), 0);
            return info != null && pkg.equals(info.packageName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isAvailable(Context context) {
        if (context == null) {
            return false;
        }
        boolean autoAp = false;
        try {
            autoAp = com.carup.car.hs5.Hs5DevicePolicy.isAutoApEnabled(context);
        } catch (Throwable ignored) {
        }
        return (autoAp && isSelfAvailable(context)) || isExternalAvailable(context);
    }

    /** Reads once (single provider call, hard 20 s timeout). */
    public static Result readOnce(Context context) {
        return readOnce(context, Long.MAX_VALUE);
    }

    private static Result readOnce(Context context, long deadline) {
        if (context == null) {
            return fail(false, "null_context");
        }
        boolean useSelf = false;
        try {
            useSelf = com.carup.car.hs5.Hs5DevicePolicy.isAutoApEnabled(context) && isSelfAvailable(context);
        } catch (Throwable ignored) {
        }
        if (useSelf) {
            try {
                final Context app = context.getApplicationContext();
                final Context caller = app != null ? app : context;
                final Uri selfUri = CarUpManagedHotspotProvider.uriFor(caller);
                Future<Bundle> future = EXEC.submit(() ->
                        caller.getContentResolver().call(
                                selfUri, CarUpManagedHotspotProvider.METHOD_GET_MANAGED_HOTSPOT, null, null));
                Bundle bundle;
                try {
                    bundle = HotspotReadWindow.await(future, deadline, SystemClock::elapsedRealtime);
                } catch (TimeoutException timeout) {
                    future.cancel(true);
                    return fail(true, "call_timeout");
                }
                Result result = parseManagedBundle(bundle, false);
                if (result.ok) {
                    Log.i(TAG, "self provider read " + result.describe());
                }
                return result;
            } catch (InterruptedException interrupted) {
                return fail(true, "interrupted");
            } catch (RejectedExecutionException busy) {
                return fail(true, "executor_busy");
            } catch (Throwable t) {
                return fail(true, "self_call_failed:" + t.getClass().getSimpleName());
            }
        }
        if (!providerPresent(context)) {
            return fail(false, "provider_missing_or_untrusted");
        }
        try {
            final Context app = context.getApplicationContext();
            final Context caller = app != null ? app : context;
            Future<Bundle> future = EXEC.submit(() ->
                    caller.getContentResolver().call(URI, "getManagedHotspot", null, null));
            Bundle bundle;
            try {
                bundle = HotspotReadWindow.await(future, deadline, SystemClock::elapsedRealtime);
            } catch (TimeoutException timeout) {
                future.cancel(true);
                return fail(true, "call_timeout");
            }
            Result result = parseManagedBundle(bundle, true);
            if (result.ok) {
                Log.i(TAG, "provider read " + result.describe());
            }
            return result;
        } catch (InterruptedException interrupted) {
            return fail(true, "interrupted");
        } catch (RejectedExecutionException busy) {
            return fail(true, "executor_busy");
        } catch (Throwable t) {
            return fail(true, "call_failed:" + t.getClass().getSimpleName());
        }
    }

    public static Result parseManagedBundle(Bundle bundle, boolean strictChannel149) {
        if (bundle == null) {
            return fail(true, "null_bundle");
        }
        Object version = bundle.get("version");
        if (!(version instanceof Integer) || ((Integer) version).intValue() != 1) {
            return fail(true, "bad_version");
        }
        Object managed = bundle.get("managed");
        if (!(managed instanceof Boolean) || !((Boolean) managed).booleanValue()) {
            return fail(true, "not_managed");
        }
        Object ready = bundle.get("ready");
        if (!(ready instanceof Boolean)) {
            return fail(true, "bad_ready");
        }
        if (!((Boolean) ready).booleanValue()) {
            return fail(true, "not_ready");
        }
        String ssid = bundle.getString("ssid");
        String password = bundle.getString("password");
        Object rawChannel = bundle.get("channel");
        if (!(rawChannel instanceof Integer)) {
            return fail(true, "bad_channel");
        }
        int channel = ((Integer) rawChannel).intValue();
        String invalid = validate(ssid, password, channel, strictChannel149);
        if (invalid != null) {
            return fail(true, invalid);
        }
        String iface = bundle.getString("iface");
        return new Result(true, true, ssid, password, channel, iface, "ok");
    }

    /**
     * Reads with reference-compatible retry: 20 s per call, 3 s backoff,
     * 240 s total budget. Must be called from a background thread.
     */
    public static Result readWithRetry(Context context) {
        long deadline = SystemClock.elapsedRealtime() + TOTAL_BUDGET_MS;
        String last = "not_started";
        int attempts = 0;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (Thread.currentThread().isInterrupted()) {
                return fail(false, "interrupted");
            }
            attempts++;
            Result result = readOnce(context, deadline);
            if (Thread.currentThread().isInterrupted()) return fail(false, "interrupted");
            if (SystemClock.elapsedRealtime() >= deadline) return fail(result.providerPresent, "timeout:call_timeout");
            if (result.ok) {
                Log.i(TAG, "provider ready attempts=" + attempts);
                return result;
            }
            last = result.reason;
            if (!result.providerPresent || !HotspotReadWindow.retryable(last)) {
                return result;
            }
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) {
                break;
            }
            try {
                Thread.sleep(Math.min(RETRY_DELAY_MS, remaining));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return fail(false, "interrupted");
            }
        }
        Log.i(TAG, "provider unavailable attempts=" + attempts + " reason=" + last);
        return fail(providerPresent(context), "timeout:" + last);
    }

    static String validate(String ssid, String password, int channel, boolean strictChannel149) {
        // 全空白（不只空串，含全角空格等）一律视同没拿到 SSID。
        if (ssid == null || isAllWhitespace(ssid)) {
            return "empty_ssid";
        }
        try {
            byte[] bytes = ssid.getBytes("UTF-8");
            if (bytes.length > 32) {
                return "ssid_too_long";
            }
        } catch (Exception impossible) {
            return "ssid_encoding";
        }
        if (ssid.indexOf('\0') >= 0) {
            return "ssid_nul";
        }
        if (password == null || password.length() < 8 || password.length() >= 64) {
            return "bad_password_length";
        }
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c < 0x20 || c >= 0x7f) {
                return "non_printable_password";
            }
        }
        if (strictChannel149) {
            if (channel != EXPECTED_CHANNEL) {
                return "bad_channel_" + channel;
            }
        } else if (channel < 0 || channel > 196) {
            return "bad_channel_" + channel;
        }
        return null;
    }

    /** 逐字符判断：String.trim() 不认全角空格等 Unicode 空白，低于 API 33 又没有 String.isBlank()。 */
    static boolean isAllWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                return false;
            }
        }
        return true;
    }

    private static Result fail(boolean present, String reason) {
        return new Result(false, present, null, null, 0, reason);
    }

    /** 每次读取都重新核对包名与签名，不做缓存：仪表 App 在两次读取之间被替换或卸载时不能沿用旧结论。 */
    private static boolean providerPresent(Context context) {
        boolean ok = false;
        try {
            PackageManager pm = context.getPackageManager();
            ProviderInfo info = pm.resolveContentProvider(AUTHORITY, 0);
            if (info != null && PACKAGE.equals(info.packageName)) {
                PackageInfo pkg = pm.getPackageInfo(PACKAGE, PackageManager.GET_SIGNATURES);
                Signature[] signatures = pkg.signatures;
                if (signatures != null && signatures.length == 1) {
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    byte[] hash = digest.digest(signatures[0].toByteArray());
                    ok = SIGNATURE_SHA256.equals(toHex(hash));
                }
            }
        } catch (Throwable t) {
            Log.i(TAG, "provider identity check failed: " + t.getClass().getSimpleName());
            ok = false;
        }
        Log.i(TAG, "provider identity present=" + ok);
        return ok;
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        final char[] hex = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0f];
        }
        return new String(out);
    }
}
