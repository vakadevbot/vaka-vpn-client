package com.velnovgr.vpn.api;

import android.content.Context;

import java.util.List;

public interface VpnEngine {
    void connect(String config) throws Exception;

    void disconnect() throws Exception;

    boolean active();

    default long[] transferBytes() {
        return null;
    }

    interface Factory {
        VpnEngine create(Context context);

        String format();

        List<String> versions();

        List<String> candidates(String config, List<String> fallbackAddresses) throws Exception;
    }
}
