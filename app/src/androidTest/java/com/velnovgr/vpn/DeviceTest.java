package com.velnovgr.vpn;

import android.content.Context;
import android.content.Intent;
import android.net.Network;
import android.net.VpnService;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class DeviceTest {
    private static View find(View view, Class<?> type, String prefix) {
        if (type.isInstance(view) && (prefix == null || ((Button)view).getText().toString().startsWith(prefix))) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i=0; i<group.getChildCount(); i++) {
                View result = find(group.getChildAt(i),type,prefix);
                if (result != null) return result;
            }
        }
        return null;
    }

    @Test public void showsSystemNameBeforeSharing() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Panel panel = Panel.get(ctx);
        panel.vault.clear();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(a -> {
                View root = a.getWindow().getDecorView();
                EditText name = (EditText)find(root,EditText.class,null);
                assertEquals("",name.getText().toString());
                Button suggestion = (Button)find(root,Button.class,"Использовать «");
                assertNotNull(suggestion);
                String shown = suggestion.getText().toString();
                suggestion.performClick();
                assertEquals("Использовать «"+name.getText()+"»",shown);
            });
            assertFalse(panel.state().has("secret"));
        }
    }

    @Test public void cachedBackupCarriesTrafficAfterPrimaryFails() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context fixture = InstrumentationRegistry.getInstrumentation().getContext();
        String config = new String(Panel.read(fixture.getAssets().open("tunnel.conf"),8192), StandardCharsets.UTF_8);
        Panel panel = Panel.get(ctx);
        panel.vault.setOrigin("https://127.0.0.1:1");
        panel.pair("Emulator");
        JSONObject profile = new JSONObject().put("config",config).put("device","Emulator")
                .put("account","Test").put("relays",new JSONArray().put("10.0.2.2:51820"));
        panel.vault.save(panel.state().put("profile",profile));
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            assertNull(VpnService.prepare(ctx));
            screen.onActivity(a -> ((Button)find(a.getWindow().getDecorView(),Button.class,"Подключить VPN")).performClick());
            long until = android.os.SystemClock.elapsedRealtime()+180000;
            boolean received = false;
            while (!received && android.os.SystemClock.elapsedRealtime()<until) {
                Thread.sleep(2000);
                Network vpn = panel.network(true);
                if (vpn == null) continue;
                try (Socket tcp = vpn.getSocketFactory().createSocket()) {
                    tcp.connect(new InetSocketAddress("10.77.0.1",8081),1000);
                    tcp.setSoTimeout(2000);
                    received = tcp.getInputStream().read() == 86;
                } catch (java.io.IOException ignored) {}
            }
            assertTrue("No response from the private peer through standby", received);
        } finally {
            ctx.stopService(new Intent(ctx,TunnelService.class));
            panel.vault.clear(); panel.vault.setOrigin(BuildConfig.PANEL_ORIGIN);
        }
    }
}
