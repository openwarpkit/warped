package org.openwarpkit.warped.subscription;

interface IServerProbe {
    int[] measure(in byte[] servers, int upstreamPort, String testUrl);
}
