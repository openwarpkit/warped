package org.openwarpkit.warped.engine;

interface ITorCore {
    long start(in byte[] payload);
    long[] poll();
    void stop();
    void release();
}
