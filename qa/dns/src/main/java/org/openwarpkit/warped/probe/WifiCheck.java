package org.openwarpkit.warped.probe;

import android.app.Instrumentation;
import android.content.pm.ApplicationInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;

public final class WifiCheck extends Instrumentation {
    private boolean probe;
    private boolean ipv6First;
    private boolean awaitAccess;
    private long readyAt;

    @Override public void onCreate(Bundle args) {
        if (args == null || !"wifi-test".equals(args.getString("opt"))) {
            finish(1, new Bundle());
            return;
        }
        probe = "true".equals(args.getString("probe"));
        awaitAccess = "true".equals(args.getString("awaitAccess"));
        ipv6First = "aaaa".equals(args.getString("first"));
        readyAt = Long.parseLong(args.getString("ready", "0"));
        start();
    }

    private void resolve(Network network, boolean ipv6, Bundle result) throws Exception {
        String key = ipv6 ? "aaaa" : "a";
        long time = SystemClock.elapsedRealtime();
        result.putLong(key + "StartMs", time - readyAt);
        String answer = DnsCheck.typed(network, ipv6);
        result.putLong(key + "Ms", SystemClock.elapsedRealtime() - time);
        boolean ok = answer.matches("r0_n[1-9][0-9]*");
        result.putInt(key, ok ? 1 : 0);
        if (!ok) result.putInt(key + "First_" + answer, 1);
    }

    private void resolveBoth(ConnectivityManager cm, Network network, Bundle result) throws Exception {
        AtomicInteger blocked = new AtomicInteger(-1);
        CountDownLatch ready = new CountDownLatch(1);
        ConnectivityManager.NetworkCallback monitor = new ConnectivityManager.NetworkCallback() {
            @Override public void onBlockedStatusChanged(Network observed, boolean denied) {
                if (!network.equals(observed)) return;
                blocked.set(denied ? 1 : 0);
                if (!denied) ready.countDown();
            }

            @Override public void onLost(Network observed) {
                if (network.equals(observed)) blocked.set(2);
            }
        };
        cm.registerDefaultNetworkCallback(monitor);
        try {
            long start = SystemClock.elapsedRealtime();
            if (awaitAccess) ready.await(1500, TimeUnit.MILLISECONDS);
            result.putLong("callbackMs", SystemClock.elapsedRealtime() - start);
            result.putInt("blockedBefore", blocked.get());
            resolve(network, ipv6First, result);
            result.putInt("blockedNext", blocked.get());
            resolve(network, !ipv6First, result);
            result.putInt("blockedAfter", blocked.get());
            if (result.getInt("a") == 0)
                result.putInt("aSecond_" + DnsCheck.typed(network, false), 1);
            if (result.getInt("aaaa") == 0)
                result.putInt("aaaaSecond_" + DnsCheck.typed(network, true), 1);
        } finally {
            cm.unregisterNetworkCallback(monitor);
        }
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            if ((getTargetContext().getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) == 0) return;
            ConnectivityManager cm = getTargetContext().getSystemService(ConnectivityManager.class);
            result.putInt("vpn", 0);
            long start = SystemClock.elapsedRealtime();
            Network network;
            NetworkCapabilities caps;
            do {
                network = cm.getActiveNetwork();
                caps = network == null ? null : cm.getNetworkCapabilities(network);
                if (caps != null) break;
                SystemClock.sleep(25);
            } while (SystemClock.elapsedRealtime() - start < 1200);
            result.putLong("networkMs", SystemClock.elapsedRealtime() - start);
            if (caps == null) return;
            result.putInt("network", 1);
            result.putInt("wifi", caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? 1 : 0);
            boolean vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            result.putInt("vpn", vpn ? 1 : 0);
            if (!vpn) return;
            LinkProperties link = cm.getLinkProperties(network);
            if (link == null) return;
            result.putInt("dns", link.getDnsServers().size());
            result.putInt("vpnNetwork", network.hashCode());
            result.putInt("tun", link.getInterfaceName() == null ? -1 : link.getInterfaceName().hashCode());
            if (link.getDnsServers().size() == 1) {
                byte[] address = link.getDnsServers().get(0).getAddress();
                if (address.length == 4 && address[0] == (byte) 192 && address[1] == 0
                        && address[2] == 2 && address[3] == 53) {
                    result.putInt("virtualDns", 1);
                }
                if (address.length == 4 && address[0] == (byte) 192 && address[1] == 0
                        && address[2] == 2 && address[3] >= 1 && address[3] <= 6) {
                    result.putInt("pending", 1);
                    return;
                }
            }
            if (!probe) return;
            result.putInt("private", link.isPrivateDnsActive() ? 1 : 0);
            result.putInt("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? 1 : 0);
            resolveBoth(cm, network, result);
            LinkProperties updated = cm.getLinkProperties(network);
            boolean stable = updated != null && network.equals(cm.getActiveNetwork())
                    && updated.getDnsServers().equals(link.getDnsServers())
                    && updated.isPrivateDnsActive() == link.isPrivateDnsActive();
            result.putInt("stable", stable ? 1 : 0);
            URL url = new URL("https://www.cloudflare.com/cdn-cgi/trace");
            long lookupStart = SystemClock.elapsedRealtime();
            if (network.getAllByName(url.getHost()).length == 0) return;
            result.putLong("lookupMs", SystemClock.elapsedRealtime() - lookupStart);
            result.putInt("resolved", 1);
            HttpsURLConnection request = (HttpsURLConnection) network.openConnection(url);
            try {
                request.setUseCaches(false);
                request.setInstanceFollowRedirects(false);
                request.setConnectTimeout(9000);
                request.setReadTimeout(9000);
                if (request.getResponseCode() != 200) return;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        request.getInputStream(), StandardCharsets.UTF_8))) {
                    for (int n = 0; n < 48; n++) {
                        String line = reader.readLine();
                        if (line == null) break;
                        if ("warp=on".equals(line) || "warp=plus".equals(line)) {
                            if (network.equals(cm.getActiveNetwork())) result.putInt("warp", 1);
                            return;
                        }
                    }
                }
            } finally {
                request.disconnect();
            }
        } catch (Exception ignored) {
            result.putInt("failed", 1);
        } finally {
            finish(0, result);
        }
    }
}
