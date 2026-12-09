package com.velnovgr.vpn.amnezia;

import android.content.Context;

import com.velnovgr.vpn.api.VpnEngine;

import org.amnezia.awg.backend.GoBackend;
import org.amnezia.awg.backend.Statistics;
import org.amnezia.awg.backend.Tunnel;
import org.amnezia.awg.config.Config;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;

public final class AmneziaEngine implements VpnEngine, Tunnel {
    private final GoBackend backend;

    private AmneziaEngine(Context context) {
        backend = new GoBackend(context.getApplicationContext());
    }

    @Override
    public String getName() {
        return "VakaVPN";
    }

    @Override
    public void onStateChange(State state) {}

    @Override
    public boolean active() {
        return backend.getState(this) == State.UP;
    }

    @Override
    public void connect(String config) throws Exception {
        backend.setState(this, State.UP, parse(config));
    }

    @Override
    public void disconnect() throws Exception {
        backend.setState(this, State.DOWN, null);
    }

    @Override
    public long[] transferBytes() {
        Statistics stats = backend.getStatistics(this);
        return new long[] {stats.totalRx(), stats.totalTx()};
    }

    private static Config parse(String text) throws Exception {
        return Config.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    public static final class Factory implements VpnEngine.Factory {
        @Override
        public VpnEngine create(Context context) {
            return new AmneziaEngine(context);
        }

        @Override
        public String format() {
            return BuildConfig.FORMAT;
        }

        @Override
        public List<String> versions() {
            return Arrays.asList(BuildConfig.VERSIONS.split(","));
        }

        @Override
        public List<String> candidates(String config, List<String> addresses) throws Exception {
            parse(config);
            List<String> result = new ArrayList<>();
            result.add(config);
            for (String address : addresses) {
                String backup =
                        config.replaceFirst(
                                "(?m)^Endpoint = [^\\r\\n]+",
                                Matcher.quoteReplacement("Endpoint = " + address));
                if (!result.contains(backup)) {
                    parse(backup);
                    result.add(backup);
                }
            }
            return result;
        }
    }
}
