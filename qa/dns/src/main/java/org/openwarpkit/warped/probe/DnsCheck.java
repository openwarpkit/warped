package org.openwarpkit.warped.probe;

import android.annotation.SuppressLint;
import android.app.Instrumentation;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.InputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.StringJoiner;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;

public final class DnsCheck extends Instrumentation {
    private static final String HOST = "www.cloudflare.com";
    private static final String[] ERRORS = {
        "EACCES", "EPERM", "ECONNREFUSED", "EBUSY", "ETIMEDOUT", "ENETUNREACH", "EAI_NODATA",
        "EAI_FAIL", "EAI_AGAIN", "EAI_NONAME", "EAI_SYSTEM", "EAI_MEMORY", "ESRCH", "ECONNRESET"
    };
    private final AtomicInteger transitions = new AtomicInteger();
    private boolean stable;
    private volatile int blocked = -1;
    private volatile Network observed;
    private volatile long vpnSince = -1;
    private Bundle args;
    private ConnectivityManager cm;
    private final ConnectivityManager.NetworkCallback monitor = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            if (!network.equals(observed)) {
                observed = network;
                transitions.incrementAndGet();
                blocked = -1;
            }
        }
        @Override public void onLost(Network network) {
            if (network.equals(observed)) {
                transitions.incrementAndGet();
                blocked = -1;
                vpnSince = -1;
            }
        }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            if (network.equals(observed) && vpnSince < 0 && link(network) != null)
                vpnSince = SystemClock.elapsedRealtime();
        }
        @Override public void onBlockedStatusChanged(Network network, boolean value) {
            if (network.equals(observed)) blocked = value ? 1 : 0;
        }
    };

    @Override public void onCreate(Bundle data) {
        args = data == null ? new Bundle() : data;
        start();
    }

    private static String reason(Throwable error) {
        String code = "other";
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof ErrnoException) {
                String name = OsConstants.errnoName(((ErrnoException) e).errno);
                if (name != null) return name;
            }
            String msg = String.valueOf(e.getMessage());
            for (String known : ERRORS) if (msg.contains(known)) code = known;
        }
        return code;
    }

    @SuppressLint("WrongConstant")
    private String typed(Network network, boolean ipv6) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        String[] result = {"timeout"};
        CancellationSignal cancel = new CancellationSignal();
        int flags = DnsResolver.FLAG_NO_CACHE_LOOKUP | DnsResolver.FLAG_NO_CACHE_STORE;
        DnsResolver.getInstance().query(network, HOST,
            ipv6 ? DnsResolver.TYPE_AAAA : DnsResolver.TYPE_A, flags, Runnable::run, cancel,
            new DnsResolver.Callback<List<InetAddress>>() {
                public void onAnswer(List<InetAddress> records, int rcode) {
                    result[0] = "r" + rcode + "_n" + records.size();
                    done.countDown();
                }
                public void onError(DnsResolver.DnsException e) {
                    result[0] = "d" + e.code + "_" + reason(e);
                    done.countDown();
                }
            });
        if (!done.await(10, TimeUnit.SECONDS)) {
            cancel.cancel();
            return "timeout";
        }
        return result[0];
    }

    private String trace() throws Exception {
        HttpsURLConnection conn = (HttpsURLConnection) new URL("https://" + HOST + "/cdn-cgi/trace").openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("Connection", "close");
        conn.setUseCaches(false);
        conn.setConnectTimeout(9000);
        conn.setReadTimeout(9000);
        try {
            int status = conn.getResponseCode();
            if (status != 200) return "http_" + status;
            try (InputStream in = conn.getInputStream()) {
                byte[] bytes = new byte[4096];
                int count, size = 0;
                while (size < bytes.length && (count = in.read(bytes, size, bytes.length - size)) > 0) size += count;
                for (String line : new String(bytes, 0, size, StandardCharsets.UTF_8).split("\\n")) {
                    if (line.equals("warp=on") || line.equals("warp=plus")) return "https_warp";
                }
            }
            return "https_unconfirmed";
        } finally {
            conn.disconnect();
        }
    }

    private LinkProperties link(Network network) {
        if (network == null) return null;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null;
        return cm.getLinkProperties(network);
    }

    private String visibility(Network network) {
        if (network == null) return "absent";
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        if (caps == null) return "no_capabilities";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "vpn";
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ? "physical_validated" : "physical_unvalidated";
    }

    private String route(Network network, LinkProperties props) {
        if (props.getDnsServers().isEmpty()) return "no_dns";
        try (DatagramSocket socket = new DatagramSocket(null)) {
            network.bindSocket(socket);
            socket.connect(new java.net.InetSocketAddress(props.getDnsServers().get(0), 53));
            return socket.getLocalAddress().isAnyLocalAddress() ? "no_address" : "bound";
        } catch (Exception e) {
            return reason(e);
        }
    }

    private String sample(String api, Network initial, long target, long ready) {
        Network network = cm.getActiveNetwork();
        LinkProperties before = link(network);
        if (before == null || !network.equals(initial)) return "invalid_vpn";
        int generation = transitions.get();
        int first = blocked;
        long start = SystemClock.elapsedRealtime();
        String result;
        try {
            switch (api) {
                case "default": result = "n" + InetAddress.getAllByName(HOST).length; break;
                case "bound": result = "n" + network.getAllByName(HOST).length; break;
                case "a": result = typed(network, false); break;
                case "aaaa": result = typed(network, true); break;
                case "https": result = trace(); break;
                case "status": result = "none"; break;
                default: return "invalid_api";
            }
        } catch (Exception e) {
            result = reason(e);
        }
        long finish = SystemClock.elapsedRealtime();
        Network end = cm.getActiveNetwork();
        LinkProperties after = link(end);
        stable = after != null && network.equals(end) && transitions.get() == generation
            && before.getDnsServers().equals(after.getDnsServers())
            && before.isPrivateDnsActive() == after.isPrivateDnsActive();
        return api + "," + result + "," + (finish-start) + "," + (start-Process.getStartElapsedRealtime()) +
            "," + (start-target) + "," + before.getDnsServers().size() + "," + before.isPrivateDnsActive() +
            "," + first + "," + blocked + "," + stable + "," +
            (stable && result.startsWith("EAI_") ? route(network, after) : "none") + "," +
            (ready == 0 ? 0 : start-ready) + "," + (after == null ? "none" : after.isPrivateDnsActive());
    }

    private String tag(String scope, long value) {
        try {
            String key = args.getString("run", "") + ":" + scope + ":" + value;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return android.util.Base64.encodeToString(digest, 0, 12, android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException();
        }
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        if (!("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE))
            || !args.getString("opt", "").equals("warp-emulator")
            || !args.getString("run", "").matches("[a-f0-9]{32}")) {
            report.putString("status", "not_armed");
            finish(1, report);
            return;
        }
        String[] tests = args.getString("api", "default").split("-");
        int count = Math.min(12, Math.max(1, Integer.parseInt(args.getString("count","1"))));
        int spacing = Math.min(10000, Math.max(300, Integer.parseInt(args.getString("spacing","5000"))));
        int warm = Math.min(5000, Math.max(0, Integer.parseInt(args.getString("warm","0"))));
        long ready = Long.parseLong(args.getString("ready", "0"));
        int offset = Math.min(65000, Math.max(0, Integer.parseInt(args.getString("offset","0"))));
        cm = (ConnectivityManager) getTargetContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        String mode = Settings.Global.getString(getTargetContext().getContentResolver(), "private_dns_mode");
        if (!("off".equals(mode) || "opportunistic".equals(mode) || "hostname".equals(mode))) mode = "unknown";
        report.putString("mode", mode);
        long observedAt = SystemClock.elapsedRealtime();
        Network initial = cm.getActiveNetwork();
        if (tests[0].equals("visibility") || tests[0].equals("presence")) {
            String path = visibility(initial);
            report.putString("path", path);
            if (tests[0].equals("presence")) {
                StringJoiner series = new StringJoiner(",");
                series.add(Long.toString(observedAt - Process.getStartElapsedRealtime()));
                series.add(path);
                for (int checkpoint : new int[] {15, 40, 100, 250, 600}) {
                    long wait = observedAt + checkpoint - SystemClock.elapsedRealtime();
                    if (wait > 0) SystemClock.sleep(wait);
                    series.add(Long.toString(SystemClock.elapsedRealtime() - observedAt));
                    series.add(visibility(cm.getActiveNetwork()));
                }
                report.putString("presence", series.toString());
            }
            finish(0, report);
            return;
        }
        observed = initial;
        HandlerThread worker = new HandlerThread("link-monitor");
        worker.start();
        cm.registerDefaultNetworkCallback(monitor, new Handler(worker.getLooper()));
        try {
            if (tests[0].equals("wait")) {
                long until = SystemClock.elapsedRealtime() + 15000;
                while (vpnSince < 0 && SystemClock.elapsedRealtime() < until) SystemClock.sleep(10);
                Network current = cm.getActiveNetwork();
                LinkProperties active = link(current);
                if (active != null && vpnSince >= 0) {
                    report.putLong("vpnSeen", vpnSince);
                    report.putString("network", tag("net", current.getNetworkHandle()));
                    report.putBoolean("privateInitial", active.isPrivateDnsActive());
                }
                finish(0, report);
                return;
            }
            if (initial == null || !tag("net", initial.getNetworkHandle()).equals(args.getString("expected"))) {
                report.putString("status", "invalid_vpn");
                finish(1, report);
                return;
            }
            report.putString("network", tag("net", initial.getNetworkHandle()));
            report.putString("process", tag("proc", Process.getStartElapsedRealtime()));
            long target = ready != 0 && offset > 0 ? ready + offset : SystemClock.elapsedRealtime() + warm;
            for (int i=0; i<count; i++) {
                long remaining = target - SystemClock.elapsedRealtime();
                if (remaining > 0) SystemClock.sleep(remaining);
                String record = remaining < -150 ? "missed_slot" : sample(tests[i%tests.length], initial, target, ready);
                report.putString("sample" + String.format(java.util.Locale.ROOT,"%02d",i),record);
                if (record.startsWith("invalid_") || record.equals("missed_slot") || !stable) break;
                target += spacing;
            }
        } finally {
            cm.unregisterNetworkCallback(monitor);
            worker.quitSafely();
        }
        finish(0, report);
    }
}
