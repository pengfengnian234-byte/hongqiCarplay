package com.carup.car.wireless;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import com.carup.car.hs5.Hs5SessionState;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Unicast directed mDNS responder + active multicast responder + reference implementation ct3/mt3
 * _carplay-ctrl._tcp.local. unicast discovery for Android 9 self-start AP stations.
 */
public final class DirectedBonjour {

    public interface ControlEndpointListener {
        void onControlEndpointFound(
                String serviceName,
                Inet4Address address,
                int port,
                String bluetoothId);
    }

    public static final class ControlEndpoint {
        public final String serviceName;
        public final Inet4Address address;
        public final int port;
        public final String bluetoothId;

        ControlEndpoint(String serviceName, Inet4Address address, int port, String bluetoothId) {
            this.serviceName = serviceName;
            this.address = address;
            this.port = port;
            this.bluetoothId = bluetoothId;
        }
    }

    private static final String TAG = "CARUP-DIRECT-MDNS";
    private static final int MDNS_PORT = 5353;
    private static final String MDNS_GROUP_V4 = "224.0.0.251";
    private static final String DNSMASQ_LEASES_PATH = "/data/local/tmp/dnsmasq.leases";
    private static final long LOOP_INTERVAL_MS = 3_000L;
    private static final long SWEEP_INTERVAL_MS = 15_000L;
    private static final int MDNS_RECV_BUF_BYTES = 9_000;
    private static final long CONTROL_QUERY_DEADLINE_MS = 400L;
    private static final int CONTROL_QUERY_MAX_PACKETS = 8;
    private static final long ENDPOINT_CACHE_TTL_MS = 60_000L;
    private static final int ENDPOINT_CACHE_MAX = 64;
    private static final Pattern IPV4_PATTERN =
            Pattern.compile("^(?:\\d{1,3}\\.){3}\\d{1,3}$");

    private static final class CachedEndpoint {
        final String host;
        final int port;
        final long cachedAtMs;

        CachedEndpoint(String host, int port, long cachedAtMs) {
            this.host = host;
            this.port = port;
            this.cachedAtMs = cachedAtMs;
        }
    }

    private static final Map<String, CachedEndpoint> ENDPOINT_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, CachedEndpoint>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedEndpoint> eldest) {
                    return size() > ENDPOINT_CACHE_MAX;
                }
            });

    private static final Object WAKE_LOCK = new Object();
    private static final AtomicInteger QUERY_TX_ID =
            new AtomicInteger((int) (System.nanoTime() & 0x7FFF) + 1);

    private static volatile boolean started;
    private static volatile boolean arpDenied;
    private static volatile ControlEndpointListener controlListener;
    private static volatile long burstUntilMs = 0L;
    private static Thread worker;
    private static Thread responderWorker;

    private DirectedBonjour() {
    }

    public static void setControlEndpointListener(ControlEndpointListener listener) {
        controlListener = listener;
        // 换新监听器（重连/新会话）时清空 60s 缓存，避免同 IP/端口的 iPhone 被旧缓存抑制不再投递
        ENDPOINT_CACHE.clear();
    }

    public static void triggerImmediateBurst() {
        ENDPOINT_CACHE.clear();
        burstUntilMs = System.currentTimeMillis() + 12_000L;
        synchronized (WAKE_LOCK) {
            WAKE_LOCK.notifyAll();
        }
    }

    public static void start(Context context) {
        if (started) {
            triggerImmediateBurst();
            return;
        }
        synchronized (DirectedBonjour.class) {
            if (started) {
                triggerImmediateBurst();
                return;
            }
            started = true;
            burstUntilMs = System.currentTimeMillis() + 12_000L;
            worker = new Thread(DirectedBonjour::loop, "CarUp-DirectedMdns");
            worker.setDaemon(true);
            worker.start();
            responderWorker = new Thread(DirectedBonjour::responderLoop, "CarUp-MdnsResponder");
            responderWorker.setDaemon(true);
            responderWorker.start();
            Log.i(TAG, "directed mDNS announcer + responder started");
        }
    }

    public static void stop() {
        synchronized (DirectedBonjour.class) {
            started = false;
            controlListener = null;
            ENDPOINT_CACHE.clear();
            synchronized (WAKE_LOCK) {
                WAKE_LOCK.notifyAll();
            }
            Thread t = worker;
            worker = null;
            if (t != null) {
                t.interrupt();
            }
            Thread r = responderWorker;
            responderWorker = null;
            MulticastSocket sock = activeResponderSocket;
            activeResponderSocket = null;
            if (sock != null) {
                try {
                    sock.close();
                } catch (Throwable ignored) {
                }
            }
            if (r != null) {
                r.interrupt();
            }
        }
    }

    private static volatile MulticastSocket activeResponderSocket;

    private static void loop() {
        long nextSweepAt = 0L;
        // 每个站点一张实例表（参照实现 mt3），带 TTL 与上限；站点离开候选名单就丢弃
        // （参照实现 t61.java:404）。v2 改前只有「站点 → 没解析出的实例名」名单，没有 TTL、没有上限。
        final Map<String, DirectedControlTable> controlTables = new HashMap<>();
        while (started) {
            try {
                if (Hs5SessionState.isSessionActive()) {
                    sleepInterruptibly(LOOP_INTERVAL_MS);
                    continue;
                }
                Hs5SessionState.BonjourAnnouncement info = Hs5SessionState.getBonjourAnnouncement();
                if (info == null) {
                    sleepInterruptibly(1_000L);
                    continue;
                }

                Set<String> selfIps = collectSelfIpv4();
                Set<String> stations = discoverStations(selfIps);
                controlTables.keySet().retainAll(stations);

                // Always push RFC 6762 AirPlay announcement to AP multicast group (best effort).
                pushMulticastAnnouncement(info);

                if (!stations.isEmpty()) {
                    // 先对全部站点非阻塞推一遍 _airplay._tcp，避免前一个失效租约的同步查询拖慢在线 iPhone
                    for (String ip : stations) {
                        if (!started || Hs5SessionState.isSessionActive()) {
                            break;
                        }
                        try {
                            pushToStation(ip, info);
                        } catch (Throwable ex) {
                            Log.w(TAG, "directed mDNS push to " + ip + " failed: " + ex);
                        }
                    }
                    for (String ip : stations) {
                        if (!started || Hs5SessionState.isSessionActive()) {
                            break;
                        }
                        try {
                            queryStationControl(ip, controlTables);
                        } catch (Throwable ex) {
                            Log.w(TAG, "ct3 control query to " + ip + " failed: " + ex);
                        }
                    }
                } else {
                    long now = System.currentTimeMillis();
                    if (now >= nextSweepAt && isApEnvironment(selfIps)) {
                        sweepSubnet(info, selfIps);
                        nextSweepAt = now + SWEEP_INTERVAL_MS;
                    }
                }

                long nowMs = System.currentTimeMillis();
                long waitMs;
                if (nowMs < burstUntilMs) {
                    // 前 5 秒快速 350ms 突发探测，尽快捕捉 DHCP 刚分完 IP 后的 _carplay-ctrl._tcp
                    waitMs = (burstUntilMs - nowMs) > 7_000L ? 350L : 1_200L;
                } else {
                    waitMs = LOOP_INTERVAL_MS;
                }
                sleepInterruptibly(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                Log.w(TAG, "loop: " + t);
                try {
                    sleepInterruptibly(LOOP_INTERVAL_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static void sleepInterruptibly(long millis) throws InterruptedException {
        synchronized (WAKE_LOCK) {
            WAKE_LOCK.wait(Math.max(50L, millis));
        }
    }

    private static void responderLoop() {
        MulticastSocket socket = null;
        while (started) {
            try {
                NetworkInterface initialIf = findApNetworkInterface();
                String boundIfName = initialIf != null ? initialIf.getName() : null;
                int boundIfIndex = initialIf != null ? initialIf.getIndex() : -1;
                socket = openMulticastResponderSocket(initialIf);
                if (socket == null) {
                    Thread.sleep(2_000L);
                    continue;
                }
                activeResponderSocket = socket;
                long lastIfCheckMs = android.os.SystemClock.elapsedRealtime();
                byte[] buf = new byte[MDNS_RECV_BUF_BYTES];
                while (started) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    boolean timedOut = false;
                    try {
                        socket.receive(pkt);
                    } catch (SocketTimeoutException timeout) {
                        timedOut = true;
                    }
                    if (!started) {
                        return;
                    }
                    // 休眠唤醒或 AP 重建后 wlan1 的内核 ifindex 会变化；按时间间隔定期检查，
                    // 不只依赖 SocketTimeoutException（12s 突发期本机回环组播包会持续打断 2s 超时）。
                    long nowCheck = android.os.SystemClock.elapsedRealtime();
                    if (timedOut || (nowCheck - lastIfCheckMs) >= 2_000L) {
                        lastIfCheckMs = nowCheck;
                        NetworkInterface currentIf = findApNetworkInterface();
                        String curName = currentIf != null ? currentIf.getName() : null;
                        int curIndex = currentIf != null ? currentIf.getIndex() : -1;
                        if (curIndex != boundIfIndex
                                || (curName == null ? boundIfName != null : !curName.equals(boundIfName))) {
                            Log.i(TAG, "AP interface changed (" + boundIfName + "#" + boundIfIndex
                                    + " -> " + curName + "#" + curIndex + "); rebinding mDNS responder");
                            break;
                        }
                    }
                    if (timedOut) {
                        continue;
                    }
                    if (Hs5SessionState.isSessionActive()) {
                        continue;
                    }
                    Hs5SessionState.BonjourAnnouncement info =
                            Hs5SessionState.getBonjourAnnouncement();
                    if (info == null) {
                        continue;
                    }
                    handleIncomingMdnsPacket(socket, pkt.getData(), pkt.getLength(), pkt, info);
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                if (started) {
                    Log.w(TAG, "mDNS responder error: " + t);
                }
                try {
                    Thread.sleep(1_500L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            } finally {
                if (socket != null) {
                    if (activeResponderSocket == socket) {
                        activeResponderSocket = null;
                    }
                    try {
                        socket.close();
                    } catch (Throwable ignored) {
                    }
                    socket = null;
                }
            }
        }
    }

    private static MulticastSocket openMulticastResponderSocket(NetworkInterface apIf) {
        try {
            MulticastSocket sock = new MulticastSocket(null);
            sock.setReuseAddress(true);
            sock.setSoTimeout(2_000);
            sock.bind(new InetSocketAddress(MDNS_PORT));
            InetAddress group = InetAddress.getByName(MDNS_GROUP_V4);
            if (apIf != null) {
                try {
                    sock.joinGroup(new InetSocketAddress(group, MDNS_PORT), apIf);
                    sock.setNetworkInterface(apIf);
                    Log.i(TAG, "mDNS responder joined 224.0.0.251 on " + apIf.getName());
                    return sock;
                } catch (Throwable ex) {
                    Log.w(TAG, "joinGroup on " + apIf.getName() + " failed, falling back: " + ex);
                }
            }
            sock.joinGroup(group);
            Log.i(TAG, "mDNS responder joined 224.0.0.251 on default iface");
            return sock;
        } catch (Throwable t) {
            Log.w(TAG, "openMulticastResponderSocket failed: " + t);
            return null;
        }
    }

    private static void handleIncomingMdnsPacket(
            MulticastSocket sock,
            byte[] data,
            int len,
            DatagramPacket pkt,
            Hs5SessionState.BonjourAnnouncement info) {
        if (len < 12) {
            return;
        }
        int id = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
        int flags = ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
        if ((flags & 0x8000) != 0) {
            // Response packet, ignore in responder.
            return;
        }
        int qdCount = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        if (qdCount <= 0 || qdCount > 32) {
            return;
        }
        String targetService = normalizeDnsDomain(info.serviceType);
        String targetHost = normalizeDnsDomain(info.hostName);
        String targetInstancePrefix = (info.instanceName == null ? "" : info.instanceName.trim().toLowerCase(Locale.ROOT));

        int offset = 12;
        boolean matchesAirPlay = false;
        boolean unicastRequested = pkt.getPort() != MDNS_PORT;
        for (int i = 0; i < qdCount; i++) {
            DnsName decoded = readDnsName(data, len, offset);
            if (decoded == null || decoded.nextOffset + 4 > len) {
                break;
            }
            int qtype = ((data[decoded.nextOffset] & 0xFF) << 8)
                    | (data[decoded.nextOffset + 1] & 0xFF);
            int qclass = ((data[decoded.nextOffset + 2] & 0xFF) << 8)
                    | (data[decoded.nextOffset + 3] & 0xFF);
            offset = decoded.nextOffset + 4;
            if ((qclass & 0x8000) != 0) {
                unicastRequested = true;
            }
            String qname = decoded.fqdn.toLowerCase(Locale.ROOT);
            if (qname.equals("_airplay._tcp.local")
                    || qname.equals(targetService)
                    || qname.equals("_services._dns-sd._udp.local")
                    || (!targetHost.isEmpty() && qname.equals(targetHost))
                    || (!targetInstancePrefix.isEmpty()
                    && qname.startsWith(targetInstancePrefix + "." + targetService))) {
                matchesAirPlay = true;
            }
        }
        if (!matchesAirPlay) {
            return;
        }
        byte[] resp;
        try {
            resp = buildResponsePacket(info);
        } catch (Throwable ignored) {
            return;
        }
        if (resp == null || resp.length < 12) {
            return;
        }
        if (pkt.getPort() != MDNS_PORT && id != 0) {
            // RFC 6762 §6.7: legacy unicast queries on ephemeral port expect matching ID.
            resp[0] = (byte) ((id >>> 8) & 0xFF);
            resp[1] = (byte) (id & 0xFF);
        }
        if (unicastRequested && pkt.getSocketAddress() != null) {
            try {
                sock.send(new DatagramPacket(resp, resp.length, pkt.getSocketAddress()));
            } catch (Throwable ignored) {
            }
        }
        try {
            InetAddress group = InetAddress.getByName(MDNS_GROUP_V4);
            byte[] mcast = resp.clone();
            mcast[0] = 0;
            mcast[1] = 0;
            sock.send(new DatagramPacket(mcast, mcast.length, group, MDNS_PORT));
        } catch (Throwable ignored) {
        }
    }

    private static void pushMulticastAnnouncement(Hs5SessionState.BonjourAnnouncement info) {
        byte[] packet;
        try {
            packet = buildResponsePacket(info);
        } catch (Throwable ignored) {
            return;
        }
        if (packet == null) {
            return;
        }
        MulticastSocket sock = null;
        try {
            sock = new MulticastSocket();
            sock.setTimeToLive(255);
            NetworkInterface apIf = findApNetworkInterface();
            if (apIf != null) {
                try {
                    sock.setNetworkInterface(apIf);
                } catch (Throwable ignored) {
                }
            }
            InetAddress group = InetAddress.getByName(MDNS_GROUP_V4);
            sock.send(new DatagramPacket(packet, packet.length, group, MDNS_PORT));
        } catch (Throwable ignored) {
        } finally {
            if (sock != null) {
                try {
                    sock.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 最近成功连过 AirPlay 的对端 IP（Android 14 SELinux 禁读 /proc/net/arp 时的关键回填）。 */
    private static final java.util.LinkedHashSet<String> RECENT_PEER_IPS = new java.util.LinkedHashSet<>();

    /** AirPlay 会话建立时回填对端 IP（优先定向推送）。 */
    public static void notePeerIp(String ip) {
        if (ip == null) {
            return;
        }
        synchronized (RECENT_PEER_IPS) {
            RECENT_PEER_IPS.remove(ip);
            RECENT_PEER_IPS.add(ip);
            while (RECENT_PEER_IPS.size() > 8) {
                java.util.Iterator<String> it = RECENT_PEER_IPS.iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
        }
    }

    private static Set<String> discoverStations(Set<String> selfIps) {
        Set<String> out = new LinkedHashSet<>();
        // 已知 peer 优先（ARP 被 SELinux 拒、dnsmasq leases 不可读时的兜底主力）
        synchronized (RECENT_PEER_IPS) {
            for (String ip : RECENT_PEER_IPS) {
                if (!selfIps.contains(ip) && isValidStationIpv4(ip)) {
                    out.add(ip);
                }
            }
        }
        for (String ip : readArpStations()) {
            if (!selfIps.contains(ip)) {
                out.add(ip);
            }
        }
        for (String ip : readDnsmasqLeases()) {
            if (!selfIps.contains(ip)) {
                out.add(ip);
            }
        }
        return out;
    }

    private static boolean isApEnvironment(Set<String> selfIps) {
        return selfIps.contains("192.168.77.1") || ApInfoBridge.isLocalApUp();
    }

    private static NetworkInterface findApNetworkInterface() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            NetworkInterface fallbackAp = null;
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && "192.168.77.1".equals(addr.getHostAddress())) {
                        return ni;
                    }
                }
                String n = ni.getName();
                if (n != null && (n.startsWith("ap") || n.startsWith("softap") || "wlan1".equals(n))) {
                    fallbackAp = ni;
                }
            }
            return fallbackAp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveApSubnetPrefix(Hs5SessionState.BonjourAnnouncement info, Set<String> selfIps) {
        if (info != null && info.ipv4 != null) {
            String host = info.ipv4.getHostAddress();
            int lastDot = host != null ? host.lastIndexOf('.') : -1;
            if (lastDot > 0) {
                return host.substring(0, lastDot + 1);
            }
        }
        NetworkInterface apIf = findApNetworkInterface();
        if (apIf != null) {
            Enumeration<InetAddress> addrs = apIf.getInetAddresses();
            while (addrs != null && addrs.hasMoreElements()) {
                InetAddress addr = addrs.nextElement();
                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                    String host = addr.getHostAddress();
                    int lastDot = host != null ? host.lastIndexOf('.') : -1;
                    if (lastDot > 0) {
                        return host.substring(0, lastDot + 1);
                    }
                }
            }
        }
        if (selfIps.contains("192.168.77.1")) {
            return "192.168.77.";
        }
        return "192.168.77.";
    }

    private static void sweepSubnet(
            final Hs5SessionState.BonjourAnnouncement info,
            final Set<String> selfIps) {
        final byte[] packet;
        try {
            packet = buildResponsePacket(info);
        } catch (Throwable ignored) {
            return;
        }
        if (packet == null) {
            return;
        }
        final String prefix = resolveApSubnetPrefix(info, selfIps);
        Thread t = new Thread(() -> {
            // 优先级：已知 peer → .100..200（GuestSoftAp DHCP 池）→ .201..254（系统热点 DHCP 常用段，
            // Android 14 SELinux 禁 ARP 后 .242 这类地址必须有覆盖）→ .2..99。
            java.util.List<Integer> order = new java.util.ArrayList<>(253);
            synchronized (RECENT_PEER_IPS) {
                for (String ip : RECENT_PEER_IPS) {
                    if (ip.startsWith(prefix)) {
                        try {
                            int h = Integer.parseInt(ip.substring(prefix.length()));
                            if (h >= 2 && h <= 254) {
                                order.add(h);
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            for (int host = 100; host <= 200; host++) {
                order.add(host);
            }
            for (int host = 201; host <= 254; host++) {
                order.add(host);
            }
            for (int host = 2; host <= 99; host++) {
                order.add(host);
            }
            java.util.Set<Integer> seen = new java.util.HashSet<>();
            for (Integer hostBox : order) {
                int host = hostBox.intValue();
                if (!seen.add(host)) {
                    continue;
                }
                if (!started || Hs5SessionState.isSessionActive()) {
                    return;
                }
                String target = prefix + host;
                if (selfIps.contains(target)) {
                    continue;
                }
                sendSweepPacket(target, packet);
            }
        }, "CarUp-MdnsSweep");
        t.setDaemon(true);
        t.start();
    }

    private static void sendSweepPacket(String target, byte[] pkt) {
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setSoTimeout(80);
            sock.connect(new InetSocketAddress(InetAddress.getByName(target), MDNS_PORT));
            sock.send(new DatagramPacket(pkt, pkt.length));
        } catch (Throwable ignored) {
        } finally {
            if (sock != null) {
                try {
                    sock.close();
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            Thread.sleep(10L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean pushToStation(
            String stationIp,
            Hs5SessionState.BonjourAnnouncement info) throws Exception {
        if (info == null) {
            return false;
        }
        byte[] packet = buildResponsePacket(info);
        if (packet == null) {
            return false;
        }
        InetAddress addr = InetAddress.getByName(stationIp);
        DatagramSocket sock = new DatagramSocket();
        try {
            sock.setSoTimeout(500);
            sock.connect(new InetSocketAddress(addr, MDNS_PORT));
            sock.send(new DatagramPacket(packet, packet.length));
            return true;
        } finally {
            try {
                sock.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void queryStationControl(
            String stationIp,
            Map<String, DirectedControlTable> controlTables) throws Exception {
        ControlEndpointListener listener = controlListener;
        if (listener == null) {
            return;
        }
        InetAddress rawAddr = InetAddress.getByName(stationIp);
        if (!(rawAddr instanceof Inet4Address)) {
            return;
        }
        Inet4Address stationAddr = (Inet4Address) rawAddr;
        DirectedControlTable table = controlTables.get(stationIp);
        if (table == null) {
            table = new DirectedControlTable(SystemClock::elapsedRealtime);
            controlTables.put(stationIp, table);
        }

        int txId = (QUERY_TX_ID.incrementAndGet() & 0xFFFF);
        if (txId <= 0) {
            txId = 1;
        }
        // 参照实现 mt3.c：PTR 问题 + 对已知实例「缺 SRV 才问 SRV、缺 TXT 才问 TXT」。
        // v2 改前每个没解析出的实例固定同时问 SRV + TXT。
        byte[] query = buildControlQueryFromQuestions(txId, table.buildQuestions());
        if (query == null || query.length == 0) {
            return;
        }

        DatagramSocket sock = new DatagramSocket();
        try {
            sock.setSoTimeout(850);
            sock.connect(new InetSocketAddress(stationAddr, MDNS_PORT));
            sock.send(new DatagramPacket(query, query.length));
            byte[] buf = new byte[MDNS_RECV_BUF_BYTES];
            long deadline = System.currentTimeMillis() + CONTROL_QUERY_DEADLINE_MS;
            for (int r = 0; r < CONTROL_QUERY_MAX_PACKETS; r++) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0L || !started || Hs5SessionState.isSessionActive()) {
                    break;
                }
                sock.setSoTimeout((int) Math.max(50L, rem));
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(pkt);
                } catch (SocketTimeoutException timeout) {
                    break;
                }
                if (pkt.getAddress() != null && !stationAddr.equals(pkt.getAddress())) {
                    continue;
                }
                // 应答解析按参照实现 xx.h 严格校验，畸形应答整包丢弃（见 DirectedControlDns）。
                // 返回的是建表后的全部端点，重复上报由下面的缓存拦住。
                List<ControlEndpoint> found = table.apply(pkt.getData(), pkt.getLength(), txId, stationAddr);
                long nowMs = System.currentTimeMillis();
                for (ControlEndpoint ep : found) {
                    String cacheKey = stationIp + "|" + ep.serviceName;
                    CachedEndpoint cached = ENDPOINT_CACHE.get(cacheKey);
                    if (cached != null
                            && (nowMs - cached.cachedAtMs) < ENDPOINT_CACHE_TTL_MS
                            && cached.port == ep.port) {
                        continue;
                    }
                    ENDPOINT_CACHE.put(cacheKey, new CachedEndpoint(stationIp, ep.port, nowMs));
                    Log.i(TAG, "ct3 control resolved station=" + stationIp
                            + " service=" + ep.serviceName
                            + " port=" + ep.port
                            + " btId=" + ep.bluetoothId);
                    listener.onControlEndpointFound(
                            ep.serviceName,
                            ep.address,
                            ep.port,
                            ep.bluetoothId);
                }
                if (!found.isEmpty()) {
                    return;
                }
            }
        } finally {
            try {
                sock.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public static byte[] buildControlQueryPacket(int txId, List<String> unresolvedInstances) {
        if (txId <= 0 || txId >= 65536) {
            return null;
        }
        List<String> extra = unresolvedInstances != null ? unresolvedInstances : Collections.emptyList();
        int qCount = 1 + (extra.size() * 2);
        Packet p = new Packet();
        p.u16(txId);
        p.u16(0); // standard query
        p.u16(qCount);
        p.u16(0);
        p.u16(0);
        p.u16(0);

        // PTR question for _carplay-ctrl._tcp.local.
        writeDomainLabels(p, "_carplay-ctrl._tcp.local.");
        p.u16(12); // PTR
        p.u16(1);  // IN

        for (String inst : extra) {
            writeInstanceAndServiceLabels(p, inst, "_carplay-ctrl._tcp.local.");
            p.u16(33); // SRV
            p.u16(1);
            writeInstanceAndServiceLabels(p, inst, "_carplay-ctrl._tcp.local.");
            p.u16(16); // TXT
            p.u16(1);
        }
        return p.bytes();
    }

    /**
     * 按实例表给出的问题清单建查询（参照实现 mt3.c）。名字各段原样写回，
     * 每段都来自线上，长度不会超过 63 字节。
     */
    static byte[] buildControlQueryFromQuestions(int txId, List<DirectedControlDns.Question> questions) {
        if (txId <= 0 || txId >= 65536) {
            return null;
        }
        Packet p = new Packet();
        p.u16(txId);
        p.u16(0); // standard query
        p.u16(questions.size());
        p.u16(0);
        p.u16(0);
        p.u16(0);
        for (DirectedControlDns.Question q : questions) {
            for (String label : q.labels) {
                byte[] b = label.getBytes(StandardCharsets.UTF_8);
                p.u8(b.length);
                p.raw(b);
            }
            p.u8(0);
            p.u16(q.type);
            p.u16(1); // IN
        }
        return p.bytes();
    }

    /**
     * 解析一包应答并列出其中的端点：PTR 与 SRV 同在才算一个端点，TXT 可缺。
     * 校验按参照实现 xx.h（见 {@link DirectedControlDns}），畸形应答返回空表。
     */
    public static List<ControlEndpoint> parseControlResponse(
            byte[] data,
            int len,
            int expectedTxId,
            Inet4Address stationAddr) {
        if (stationAddr == null) {
            return Collections.emptyList();
        }
        return new DirectedControlTable(SystemClock::elapsedRealtime).apply(data, len, expectedTxId, stationAddr);
    }

    static byte[] buildResponsePacket(Hs5SessionState.BonjourAnnouncement info) {
        if (info == null) {
            return null;
        }
        String rawType = info.serviceType;
        String rawInstance = info.instanceName;
        String rawServer = info.hostName;
        int port = info.port;
        if (rawType == null || rawInstance == null || rawServer == null || port <= 0) {
            return null;
        }
        String serviceType = normalizeDnsDomain(rawType);
        String server = normalizeDnsDomain(rawServer);
        String instanceLabel = rawInstance.trim();
        if (serviceType.isEmpty() || server.isEmpty() || instanceLabel.isEmpty()) {
            return null;
        }

        ByteArrayOutputStream txtOut = new ByteArrayOutputStream();
        if (info.txtRecords != null) {
            for (Map.Entry<String, String> entry : info.txtRecords.entrySet()) {
                byte[] kv = (entry.getKey() + "=" + entry.getValue()).getBytes(StandardCharsets.UTF_8);
                if (kv.length > 0 && kv.length <= 255) {
                    txtOut.write(kv.length);
                    txtOut.write(kv, 0, kv.length);
                }
            }
        }
        byte[] txt = txtOut.size() > 0 ? txtOut.toByteArray() : new byte[]{0};
        byte[] a4 = info.ipv4 != null ? info.ipv4.getAddress() : null;

        Packet p = new Packet();
        p.u16(0);
        p.u16(0x8400);
        p.u16(0);
        p.u16(a4 != null ? 4 : 3);
        p.u16(0);
        p.u16(0);

        // PTR: _airplay._tcp.local. -> <instanceLabel>._airplay._tcp.local.
        writeDomainLabels(p, serviceType);
        p.u16(12);
        p.u16(0x0001);
        p.u32(4500L);
        Packet ptrRdata = new Packet();
        writeInstanceAndServiceLabels(ptrRdata, instanceLabel, serviceType);
        byte[] ptrBytes = ptrRdata.bytes();
        p.u16(ptrBytes.length);
        p.raw(ptrBytes);

        // SRV: <instanceLabel>._airplay._tcp.local. -> 0 0 port <server>
        writeInstanceAndServiceLabels(p, instanceLabel, serviceType);
        p.u16(33);
        p.u16(0x8001);
        p.u32(120L);
        Packet srvRdata = new Packet();
        srvRdata.u16(0);
        srvRdata.u16(0);
        srvRdata.u16(port);
        writeDomainLabels(srvRdata, server);
        byte[] srvBytes = srvRdata.bytes();
        p.u16(srvBytes.length);
        p.raw(srvBytes);

        // TXT: <instanceLabel>._airplay._tcp.local.
        writeInstanceAndServiceLabels(p, instanceLabel, serviceType);
        p.u16(16);
        p.u16(0x8001);
        p.u32(4500L);
        p.u16(txt.length);
        p.raw(txt);

        // A: <server> -> ipv4
        if (a4 != null) {
            writeDomainLabels(p, server);
            p.u16(1);
            p.u16(0x8001);
            p.u32(120L);
            p.u16(4);
            p.raw(a4);
        }
        return p.bytes();
    }

    private static String normalizeDnsDomain(String raw) {
        if (raw == null) {
            return "";
        }
        String d = raw.trim();
        while (d.endsWith(".")) {
            d = d.substring(0, d.length() - 1);
        }
        if (d.isEmpty()) {
            return "";
        }
        if (!d.toLowerCase(Locale.ROOT).endsWith("local")) {
            d = d + ".local";
        }
        return d;
    }

    private static void writeInstanceAndServiceLabels(Packet p, String instanceLabel, String serviceDomain) {
        byte[] instBytes = instanceLabel.getBytes(StandardCharsets.UTF_8);
        if (instBytes.length > 63) {
            byte[] trimmed = new byte[63];
            System.arraycopy(instBytes, 0, trimmed, 0, 63);
            instBytes = trimmed;
        }
        if (instBytes.length > 0) {
            p.u8(instBytes.length);
            p.raw(instBytes);
        }
        writeDomainLabels(p, serviceDomain);
    }

    private static void writeDomainLabels(Packet p, String domain) {
        String d = domain;
        while (d.endsWith(".")) {
            d = d.substring(0, d.length() - 1);
        }
        if (!d.isEmpty()) {
            for (String label : d.split("\\.")) {
                if (label.isEmpty()) {
                    continue;
                }
                byte[] b = label.getBytes(StandardCharsets.UTF_8);
                if (b.length > 63) {
                    continue;
                }
                p.u8(b.length);
                p.raw(b);
            }
        }
        p.u8(0);
    }

    private static final class DnsName {
        final List<String> labels;
        final String fqdn;
        final int nextOffset;

        DnsName(List<String> labels, int nextOffset) {
            this.labels = labels;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < labels.size(); i++) {
                if (i > 0) sb.append('.');
                sb.append(labels.get(i));
            }
            this.fqdn = sb.toString();
            this.nextOffset = nextOffset;
        }
    }

    private static DnsName readDnsName(byte[] data, int len, int startOffset) {
        List<String> labels = new ArrayList<>();
        Set<Integer> visited = new HashSet<>();
        int pos = startOffset;
        int endAfterName = -1;
        int steps = 0;
        while (pos < len && steps++ < 128) {
            int b = data[pos] & 0xFF;
            if ((b & 0xC0) == 0xC0) {
                if (pos + 1 >= len) {
                    return null;
                }
                int ptr = ((b & 0x3F) << 8) | (data[pos + 1] & 0xFF);
                if (ptr >= len || !visited.add(ptr)) {
                    return null;
                }
                if (endAfterName < 0) {
                    endAfterName = pos + 2;
                }
                pos = ptr;
            } else if ((b & 0xC0) != 0) {
                return null;
            } else if (b == 0) {
                if (endAfterName < 0) {
                    endAfterName = pos + 1;
                }
                return new DnsName(labels, endAfterName);
            } else {
                pos++;
                if (pos + b > len) {
                    return null;
                }
                labels.add(new String(data, pos, b, StandardCharsets.UTF_8));
                pos += b;
            }
        }
        return null;
    }

    private static final class Packet {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        void u8(int v) { out.write(v & 0xFF); }
        void u16(int v) { out.write((v >>> 8) & 0xFF); out.write(v & 0xFF); }
        void u32(long v) { u16((int) ((v >>> 16) & 0xFFFF)); u16((int) (v & 0xFFFF)); }
        void raw(byte[] b) { out.write(b, 0, b.length); }
        byte[] bytes() { return out.toByteArray(); }
    }

    private static Set<String> readArpStations() {
        if (arpDenied) {
            return Collections.emptySet();
        }
        File f = new File("/proc/net/arp");
        if (!f.exists() || !f.canRead()) {
            arpDenied = true;
            return Collections.emptySet();
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (SecurityException denied) {
            arpDenied = true;
            return Collections.emptySet();
        } catch (IOException io) {
            String msg = io.getMessage();
            if (msg != null && (msg.contains("Permission denied") || msg.contains("EACCES"))) {
                arpDenied = true;
            }
            return Collections.emptySet();
        } catch (Throwable ignored) {
            return Collections.emptySet();
        }
        return parseArpContent(sb.toString());
    }

    static Set<String> parseArpContent(String content) {
        if (content == null || content.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<>();
        String[] lines = content.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("IP")) {
                continue;
            }
            String[] cols = trimmed.split("\\s+");
            // /proc/net/arp: [0]=IP [1]=HW type [2]=Flags [3]=HW address [4]=Mask [5]=Device
            if (cols.length >= 6
                    && "0x2".equalsIgnoreCase(cols[2])
                    && !"00:00:00:00:00:00".equals(cols[3])
                    && isValidStationIpv4(cols[0])) {
                out.add(cols[0]);
            }
        }
        return out;
    }

    private static Set<String> readDnsmasqLeases() {
        File f = new File(DNSMASQ_LEASES_PATH);
        if (!f.exists() || !f.canRead()) {
            return Collections.emptySet();
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Throwable ignored) {
            return Collections.emptySet();
        }
        return parseDnsmasqLeases(sb.toString(), System.currentTimeMillis() / 1000L);
    }

    static Set<String> parseDnsmasqLeases(String content) {
        return parseDnsmasqLeases(content, 0L);
    }

    static Set<String> parseDnsmasqLeases(String content, long nowEpochSec) {
        if (content == null || content.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<>();
        String[] lines = content.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] cols = trimmed.split("\\s+");
            // dnsmasq.leases: [0]=expiry [1]=mac [2]=ip [3]=hostname [4]=clientid
            if (cols.length >= 3 && isValidStationIpv4(cols[2])) {
                if (nowEpochSec > 0L) {
                    try {
                        long expiry = Long.parseLong(cols[0]);
                        if (expiry > 0L && expiry < nowEpochSec) {
                            continue;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                out.add(cols[2]);
            }
        }
        return out;
    }

    private static boolean isValidStationIpv4(String ip) {
        return ip != null
                && !"0.0.0.0".equals(ip)
                && IPV4_PATTERN.matcher(ip).matches();
    }

    private static Set<String> collectSelfIpv4() {
        Set<String> out = new HashSet<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        out.add(a.getHostAddress());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
