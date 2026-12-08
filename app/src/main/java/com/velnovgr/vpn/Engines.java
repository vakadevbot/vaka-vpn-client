package com.velnovgr.vpn;

import com.velnovgr.vpn.amnezia.AmneziaEngine;
import com.velnovgr.vpn.api.VpnEngine;

final class Engines {
    static final VpnEngine.Factory vpn = new AmneziaEngine.Factory();

    private Engines() {}
}
