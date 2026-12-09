package chat.net;

import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class NetworkInfo {
    public record LocalAddress(String interfaceName, String displayName, String mac, String ip, int prefixLength) {
    }

    private NetworkInfo() {
    }

    public static List<LocalAddress> localAddresses() {
        List<LocalAddress> out = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (!(ia.getAddress() instanceof Inet4Address)) continue;
                    out.add(new LocalAddress(nif.getName(), nif.getDisplayName(), mac(nif),
                            ia.getAddress().getHostAddress(), ia.getNetworkPrefixLength()));
                }
            }
        } catch (SocketException e) {
        }

        out.sort((a, b) -> Boolean.compare(!isPrivate(a.ip()), !isPrivate(b.ip())));
        return out;
    }

    private static boolean isPrivate(String ip) {
        return ip.startsWith("192.168.") || ip.startsWith("10.") || ip.matches("172\\.(1[6-9]|2\\d|3[01])\\..*");
    }

    private static String mac(NetworkInterface nif) throws SocketException {
        byte[] hw = nif.getHardwareAddress();
        if (hw == null) return "-";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hw.length; i++) {
            if (i > 0) sb.append(':');
            sb.append(String.format("%02x", hw[i]));
        }
        return sb.toString();
    }

    public static void printBanner(int httpPort, int wsPort) {
        System.out.println();
        System.out.println("==================================================================");
        System.out.println("  Real-time chat server is running");
        System.out.println("  HTTP (web client + JSON/SSE protocol) : port " + httpPort);
        System.out.println("  WebSocket (CMP protocol)              : port " + wsPort);
        System.out.println("------------------------------------------------------------------");
        List<LocalAddress> addrs = localAddresses();
        if (addrs.isEmpty()) {
            System.out.println("  No network interface found - connect the laptop to Wi-Fi.");
        }
        for (LocalAddress a : addrs) {
            System.out.printf("  %-8s MAC %-17s IP %s/%d%n", a.interfaceName(), a.mac(), a.ip(), a.prefixLength());
            System.out.println("           phones open:  http://" + a.ip() + ":" + httpPort);
        }
        System.out.println("  metrics dashboard:  http://<ip>:" + httpPort + "/metrics.html");
        System.out.println("  (If phones cannot connect: same Wi-Fi? firewall allows ports "
                + httpPort + " and " + wsPort + "?)");
        System.out.println("==================================================================");
        System.out.println();
    }
}
