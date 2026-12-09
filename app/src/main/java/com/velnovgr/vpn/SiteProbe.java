package com.velnovgr.vpn;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.NetworkCapabilities;
import android.os.SystemClock;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.*;

final class SiteProbe {
    record Result(String status, String path) {}

    static String observed(Context c, Socket connected) {
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(
                    new LocalSocketAddress(
                            new File(c.getFilesDir(), "probe-path.sock").toString(),
                            LocalSocketAddress.Namespace.FILESYSTEM));
            socket.setSoTimeout(550);
            InetAddress local = connected.getLocalAddress();
            String ip = local.getHostAddress();
            String endpoint =
                    (local instanceof Inet6Address ? "[" + ip + "]" : ip)
                            + ":"
                            + connected.getLocalPort()
                            + "\n";
            socket.getOutputStream().write(endpoint.getBytes(StandardCharsets.US_ASCII));
            return new BufferedReader(
                            new InputStreamReader(
                                    socket.getInputStream(), StandardCharsets.US_ASCII))
                    .readLine();
        } catch (Exception e) {
            return "";
        }
    }

    static Result run(Context c, String address) {
        String path = "Путь не определён";
        try {
            URI uri = URI.create(address);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getRawUserInfo() != null
                    || uri.getHost() == null) return new Result("Некорректный адрес", path);
            var cm = c.getSystemService(ConnectivityManager.class);
            var net = cm.getActiveNetwork();
            if (net == null) return new Result("Нет сети", path);
            var caps = cm.getNetworkCapabilities(net);
            if (caps == null) return new Result("Нет сети", path);
            boolean vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            var profile = Panel.get(c).state().optJSONObject("profile");
            String name =
                    profile != null
                                    && TunnelService.appliedConnection
                                            == profile.optLong("connection")
                            ? profile.optString("connectionName", profile.optString("device"))
                            : "";
            String tunnel = name.isEmpty() ? "С VPN" : "С VPN · " + name;
            boolean rules = vpn && TunnelService.splitEngine;
            path = rules ? "Путь не подтверждён" : vpn ? tunnel : "Без VPN";
            long start = SystemClock.elapsedRealtime();
            int port = uri.getPort() == -1 ? 443 : uri.getPort();
            boolean connected = false;
            for (var ip : net.getAllByName(uri.getHost())) {
                try (var raw = net.getSocketFactory().createSocket()) {
                    raw.connect(new InetSocketAddress(ip, port), 4500);
                    connected = true;
                    raw.setSoTimeout(5000);
                    var factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                    try (var tls =
                            (SSLSocket) factory.createSocket(raw, uri.getHost(), port, true)) {
                        var parameters = tls.getSSLParameters();
                        parameters.setEndpointIdentificationAlgorithm("HTTPS");
                        tls.setSSLParameters(parameters);
                        tls.startHandshake();
                        if (rules) {
                            String outbound = observed(c, raw);
                            if ("DIRECT".equals(outbound)) path = "Без VPN";
                            if ("VPN".equals(outbound)) path = tunnel;
                        }
                        String target = uri.getRawPath();
                        if (target == null || target.isEmpty()) target = "/";
                        if (uri.getRawQuery() != null) target += "?" + uri.getRawQuery();
                        String request =
                                "GET "
                                        + target
                                        + " HTTP/1.1\r\nHost: "
                                        + uri.getRawAuthority()
                                        + "\r\nUser-Agent: VakaVPN\r\nConnection: close\r\n\r\n";
                        tls.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                        var line = new StringBuilder();
                        int ch;
                        while (line.length() < 256
                                && (ch = tls.getInputStream().read()) >= 0
                                && ch != '\n') line.append((char) ch);
                        String[] status = line.toString().split(" ", 3);
                        if (status.length < 2 || !status[0].startsWith("HTTP/1."))
                            throw new IOException();
                        int code = Integer.parseInt(status[1].trim());
                        return new Result(
                                code >= 200 && code < 400
                                        ? "Доступен · "
                                                + (SystemClock.elapsedRealtime() - start)
                                                + " мс"
                                        : "Ответ HTTP " + code,
                                path);
                    }
                } catch (IOException e) {
                    if (connected || SystemClock.elapsedRealtime() - start > 4500) throw e;
                }
            }
        } catch (Exception ignored) {
        }
        return new Result("Недоступен", path);
    }
}
