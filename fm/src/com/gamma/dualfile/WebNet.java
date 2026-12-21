package com.gamma.dualfile;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;

/** 本机地址：Wi-Fi 的排前面，方便直接念给别人。 */
final class WebNet {

    static final class Ep {
        final String iface;
        final String ip;

        Ep(String iface, String ip) {
            this.iface = iface;
            this.ip = ip;
        }
    }

    private WebNet() {
    }

    static List<Ep> eps() {
        List<Ep> out = new ArrayList<Ep>();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        out.add(new Ep(ni.getName(), a.getHostAddress()));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Collections.sort(out, new Comparator<Ep>() {
            @Override
            public int compare(Ep a, Ep b) {
                int wa = a.iface.startsWith("wlan") ? 0 : 1;
                int wb = b.iface.startsWith("wlan") ? 0 : 1;
                if (wa != wb) {
                    return wa - wb;
                }
                return a.ip.compareTo(b.ip);
            }
        });
        return out;
    }

    static List<String> ipv4() {
        List<String> out = new ArrayList<String>();
        for (Ep e : eps()) {
            out.add(e.ip);
        }
        return out;
    }
}
