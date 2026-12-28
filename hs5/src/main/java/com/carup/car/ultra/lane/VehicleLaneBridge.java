package com.carup.car.ultra.lane;

import android.util.Log;

import com.carup.car.ultra.UltraInfoInjector;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * VS-PROBE 阶段2（路线 A）：LIVI 风格独立 vehicle state lane 监听。
 *
 * 依据 ultra-lite（SafariForest/carplay-ultra-lite）native/hooks.c cpc_stream_hook：
 * 手机在 SETUP 协商 vehicleStateProtocol 后，对 clientTypeUUID
 *   3E2F3C61…（vehicle state normal, lane 0 → 7130）
 *   FF4A6720…（vehicle state high,   lane 1 → 7131）
 * 期待一条独立 TCP dataPort，说 LIVI 方言：RFC8439 ChaCha20-Poly1305
 * 帧（2B LE 长度 + 密文 + 16B tag）解密后是 32B APTransport 头 + OPACK body。
 *
 * 密钥与 CarUp 现有 IapTunnel 同源（AirPlaySession 130 SETUP 处理实证）：
 *   salt = ("DataStream-Salt" + seed).getBytes(US_ASCII)
 *   readKey  = HKDF-SHA512(sharedSecret, salt, "DataStream-Output-Encryption-Key")
 *   writeKey = HKDF-SHA512(sharedSecret, salt, "DataStream-Input-Encryption-Key")
 * （方向依 ultra-lite hooks.c:937 注释：读手机来的数据用 Output key）
 *
 * 当前只收不回：解出 APTransport 包后记录 kind/type/body，验证手机是否
 * 主动发 vehicle state 请求（configRequest/registerRequest/writeRequest…）。
 */
public final class VehicleLaneBridge {
    private static final String TAG = "CARUP-VS-LANE";
    private static final int HEADER = 32;
    private static final int MAX_PACKAGE = 4 * 1024 * 1024;

    /** 参照实现 e7（字节码 8482-8522）：clientTypeUUID 整串全等才归入某条 lane（不是前 8 位前缀）。 */
    private static final String UUID_NORMAL = "3E2F3C61-AAD0-42CB-A8AA-BF22186DA62E";
    private static final String UUID_HIGH = "FF4A6720-F2BE-4F56-A3E1-DB3B4E37D634";
    /** 参照实现 e7.java:2137-2250 的 UUID→lane 编号：FF4A6720…=lane0、3E2F3C61…=lane1、07D9F906…=lane2(uiSync)。 */
    private static final String UUID_SYNC = "07D9F906-8D64-4B54-A808-A20BCA2C51C2";
    /**
     * 参照实现 e50.a=b82{X=displayUUID}（zb.java:82 b82Var.X = h40.d.a，即 Ultra 配置 clusterDisplay），
     * r7.j(String str, byte[])（r7.java:635-643）要求 lane2 信封 displayUUID 必须是 String 且 == str。
     * v2 对应配置值：UltraEapBridge.buildUltraConfig clusterDisplay/panel = "Cluster_Display"。
     */
    static final String CLUSTER_DISPLAY_ID = "Cluster_Display";
    private static final String SALT_PREFIX = "DataStream-Salt";
    private static final String INFO_OUTPUT = "DataStream-Output-Encryption-Key";
    private static final String INFO_INPUT = "DataStream-Input-Encryption-Key";

    // APTransport kind/type（VsChannel 实证）
    private static final int KIND_SYNC = 0x73796e63;
    private static final int KIND_ASYNC = 0x6173796e;
    /**
     * 参照实现 lane0/1（e54，字节码 192）与 lane2（z40，字节码 773、:886）是同一个值 0x72706c79（rply，十进制 1919970425）：
     * 入站 rply 整包丢弃；手机发 sync 时回的应答帧类型也是 rply。
     * （0x7273796e 是把 1919970425 误标成 rsyn 之后写错的值，不是参照实现的行为。）
     */
    private static final int KIND_RPLY = 0x72706c79;
    private static final int TYPE_COMMAND = 0x636d6e64;
    private static final int TYPE_COMM = 0x636f6d6d;

    private static final Map<Integer, Lane> LANES = new ConcurrentHashMap<>();
    private static final Set<Socket> ACTIVE_SOCKETS =
            Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private static final Object PUSH_LOCK = new Object();
    /** 同一次 SETUP 调用内 intercept→redirect 配对，避免并发流互相污染。 */
    private static final ThreadLocal<int[]> REDIRECT = new ThreadLocal<>();

    private static final java.util.concurrent.ExecutorService ASYNC_WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "vs-lane-writer");
                t.setDaemon(true);
                return t;
            });

    private static boolean isMainThread() {
        try {
            android.os.Looper main = android.os.Looper.getMainLooper();
            return main != null && android.os.Looper.myLooper() == main;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private VehicleLaneBridge() {
    }

    /** 参照实现 t50.a()：lane2(uiSync) 客户端鉴权连上/断开时回调（用于 sessionMode 就绪事件）。 */
    public interface LaneStateListener {
        void onLaneStateChanged(int lane, boolean connected);
    }

    private static volatile LaneStateListener laneStateListener;

    public static void setLaneStateListener(LaneStateListener listener) {
        laneStateListener = listener;
    }

    private static void notifyLaneState(int lane, boolean connected) {
        LaneStateListener l = laneStateListener;
        if (l != null) {
            try {
                l.onLaneStateChanged(lane, connected);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 一条 lane 的监听 socket + 当前最新密钥（每流 seed 不同，连接前刷新）。 */
    private static final class Lane {
        final int lane;
        final int port;
        final ServerSocket server;
        /** 监听绑定的本地地址；null = 通配地址。 */
        final java.net.InetAddress bound;
        volatile byte[] readKey;
        volatile byte[] writeKey;
        volatile String uuid;
        /** 参照实现 e54.Z：只接受来自这个地址（iPhone 的 AirPlay 控制连接对端）的连接。 */
        volatile java.net.InetAddress expectedPeer;
        volatile Socket activeClient;
        /** 参照实现 v50.d：native messages 按 lane 投递时使用的当前连接出口/加密器。 */
        volatile OutputStream activeOut;
        volatile VsChaChaPoly activeCipher;
        /** 首帧鉴权通过后建立的出站写队列；连接结束置空。 */
        volatile LaneWriter activeWriter;

        Lane(int lane, int port, ServerSocket server, java.net.InetAddress bound) {
            this.lane = lane;
            this.port = port;
            this.server = server;
            this.bound = bound;
        }
    }

    /** 出站写看门狗与 lane2 50ms 巡检共用的定时器（写线程阻塞不影响它）。 */
    private static final ScheduledThreadPoolExecutor LANE_TIMER = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "vs-lane-timer");
        t.setDaemon(true);
        return t;
    });

    static {
        LANE_TIMER.setRemoveOnCancelPolicy(true);
    }

    /**
     * 参照实现 d54 + e54.b()（e54.java:90-108）：每条 lane 连接一个容量 32 的出站队列（d54.c）与单写者线程。
     * 队满或已关闭 → d54.a()：关 socket、中断写线程、清队列，即断开这条 lane。
     * 每次写出挂 2000ms 看门狗（参照实现 z40.m()，v40 case 0 的 write_timeout），到点同样断开。
     */
    static final class LaneWriter {
        static final int CAPACITY = 32;
        static final long WRITE_TIMEOUT_MS = 2000L;

        /** 写出一帧（封帧 + 写 + flush）；对端不读时会阻塞到 socket 被看门狗关闭。 */
        interface Sink {
            void write(byte[] frame) throws Exception;
        }

        interface DisconnectHandler {
            void onDisconnect(String reason);
        }

        private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(CAPACITY);
        private final Sink sink;
        private final DisconnectHandler onDisconnect;
        private final AtomicBoolean dead = new AtomicBoolean(false);
        private volatile ScheduledFuture<?> watchdog;
        private final Thread writer;

        LaneWriter(String threadName, Sink sink, DisconnectHandler onDisconnect) {
            this.sink = sink;
            this.onDisconnect = onDisconnect;
            this.writer = new Thread(this::run, threadName);
            this.writer.setDaemon(true);
            this.writer.start();
        }

        /** 入队一帧；false = 队满或已断开（连接已被关闭），调用方应结束这条连接。 */
        boolean offer(byte[] frame) {
            if (dead.get() || !queue.offer(frame)) {
                disconnect("queue_full");
                return false;
            }
            return true;
        }

        boolean isDead() {
            return dead.get();
        }

        /** 连接正常结束时的收尾（不回调 onDisconnect）。 */
        void close() {
            dead.set(true);
            queue.clear();
            writer.interrupt();
        }

        /** 参照实现 d54.a()：关 socket、中断写线程、清队列；只执行一次。 */
        void disconnect(String reason) {
            if (!dead.compareAndSet(false, true)) {
                return;
            }
            queue.clear();
            ScheduledFuture<?> pending = watchdog;
            if (pending != null) {
                pending.cancel(false);
            }
            onDisconnect.onDisconnect(reason);
            writer.interrupt();
        }

        private void run() {
            while (!dead.get()) {
                final byte[] frame;
                try {
                    frame = queue.take();
                } catch (InterruptedException interrupted) {
                    return;
                }
                if (dead.get()) {
                    return;
                }
                watchdog = LANE_TIMER.schedule(
                        () -> disconnect("write_timeout"), WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                try {
                    sink.write(frame);
                } catch (Throwable t) {
                    // 写了一半的密文帧会让对端后续解密全部失败，按断开处理
                    disconnect("write_failed");
                    return;
                } finally {
                    ScheduledFuture<?> pending = watchdog;
                    if (pending != null) {
                        pending.cancel(false);
                    }
                }
            }
        }
    }

    /**
     * 参照实现 e7（字节码 8467-8522）：clientTypeUUID（已转大写）整串全等才归入某条 lane——
     * FF4A6720…=0、3E2F3C61…=1、07D9F906…=2（uiSync）；不在表内返回 -1。
     */
    /** 供 UltraEapBridge 解码 lane2 UI Sync 日志使用。 */
    public static Object decodeOpack(byte[] raw) {
        return raw == null ? null : OpackCodec.decode(raw);
    }

    static int laneForUuid(String upperCasedUuid) {
        if (UUID_HIGH.equals(upperCasedUuid)) return 0;
        if (UUID_NORMAL.equals(upperCasedUuid)) return 1;
        if (UUID_SYNC.equals(upperCasedUuid)) return 2;
        return -1;
    }

    /**
     * 字节码钩子 A：AirPlaySession 130 SETUP 解析早期（setup map、session 可靠时）。
     * 仅在 VS-PROBE 协商成功且 clientTypeUUID 是 vehicle lane 时接管，否则零操作。
     *
     * @param session AirPlaySession 实例（反射取 sharedSecret）
     * @param setup   SETUP plist 反序列化的 Map（含 clientTypeUUID、seed）
     */
    public static void interceptSetup(Object session, Map setup) {
        REDIRECT.remove();
        try {
            if (session == null || setup == null || !UltraInfoInjector.isNegotiated()) {
                return;
            }
            Object rawUuid = setup.get("clientTypeUUID");
            if (!(rawUuid instanceof String)) {
                return;
            }
            String uuid = ((String) rawUuid).toUpperCase(java.util.Locale.ROOT);
            // 参照实现 e7：lane 编号 0=FF4A6720、1=3E2F3C61、2=07D9F906(uiSync)；
            // 并按 feature 分 lane 门控：lane2 仅 uiSync，lane0/1 仅 vehicleStateProtocol。
            int lane = laneForUuid(uuid);
            String requiredFeature;
            if (lane == 0 || lane == 1) {
                requiredFeature = "vehicleStateProtocol";
            } else if (lane == 2) {
                requiredFeature = "uiSync";
            } else {
                // 诊断：未知 clientTypeUUID 不再静默——手机若尝试开集群/
                // 其它通道，这里会留下它实际使用的 UUID（此前 else return 零日志，
                // 无法区分"手机没发流"与"发了但 UUID 不在三前缀白名单"）。
                Log.i(TAG, "SETUP clientTypeUUID=" + uuid + " not in lane whitelist, no redirect");
                return;
            }
            if (!UltraInfoInjector.isFeatureNegotiated(requiredFeature)) {
                Log.i(TAG, "SETUP clientTypeUUID=" + uuid + " lane=" + lane
                        + " rejected: feature " + requiredFeature + " not negotiated");
                return;
            }
            String seedStr = seedDecimal(setup.get("seed"));
            if (seedStr == null) {
                Log.w(TAG, "lane" + lane + " seed missing, skip");
                return;
            }
            byte[] secret = sharedSecret(session);
            if (secret == null || secret.length == 0) {
                Log.w(TAG, "lane" + lane + " sharedSecret unavailable, skip");
                return;
            }
            // 参照实现 e7（字节码 8602-8614）：对端地址取不到就不建 lane，回落到通用 130 处理（随后被拒），不接管
            java.net.InetAddress peer = peerAddress(session);
            if (peer == null) {
                Log.w(TAG, "lane" + lane + " peer address unavailable, skip");
                return;
            }
            byte[] salt = (SALT_PREFIX + seedStr).getBytes(StandardCharsets.US_ASCII);
            byte[] readKey = hkdfSha512(secret, salt, INFO_OUTPUT.getBytes(StandardCharsets.US_ASCII));
            byte[] writeKey = hkdfSha512(secret, salt, INFO_INPUT.getBytes(StandardCharsets.US_ASCII));

            // 参照实现 e7.java:170（Z0 = 主会话 socket.getLocalAddress()）与 e54.java:38
            // （serverSocket.bind(new InetSocketAddress(Z0, 0))）——lane 监听只绑主会话的本地地址，不绑通配。
            // 改前这里绑 0（所有接口），同一网段任何地址都能连到这个端口。来源校验仍是先验首帧、
            // 鉴权通过才接管（v2 自有，BRIEF 要求保留），2s 写看门狗不变。
            Lane l = ensureLane(lane, sessionLocalAddress(peer));
            synchronized (l) {
                l.readKey = readKey;
                l.writeKey = writeKey;
                l.uuid = uuid;
                l.expectedPeer = peer;
            }
            // lane3（uiSync）每流重开新会话（UiSync.reopen 语义由新实例承担）
            REDIRECT.set(new int[] { l.port });
            Log.i(TAG, "intercept lane=" + lane + " uuid=" + uuid + " seed=" + seedStr
                    + " redirectPort=" + l.port + " bound=" + (l.bound == null ? "wildcard" : l.bound.getHostAddress()));
        } catch (Throwable t) {
            Log.w(TAG, "interceptSetup failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /**
     * 字节码钩子 B（v500）：在创建 IapTunnel 之前消费重定向端口。
     * 命中 vehicle/uiSync lane 时直接返回目标端口（>0）并清除 ThreadLocal，
     * 调用方跳过 IapTunnel.listen()，彻底避免白建无人连接的 airplay-iap-tunnel 线程
     * 及覆盖 CarPlayMediaEngine.streams 中真实 iAP2 流。非 vehicle 流返回 0。
     */
    public static int consumeRedirectPort() {
        int[] r = REDIRECT.get();
        if (r == null) {
            return 0;
        }
        REDIRECT.remove();
        Log.i(TAG, "skip IapTunnel; direct redirect dataPort -> " + r[0]);
        return r[0];
    }

    /** 字节码钩子 C：SETUP 响应 dataPort 确定后调用；vehicle 流替换成 lane 端口，其余原样。 */
    public static int redirectDataPort(int original) {
        int[] r = REDIRECT.get();
        if (r == null) {
            return original;
        }
        REDIRECT.remove();
        Log.i(TAG, "redirect dataPort " + original + " -> " + r[0]);
        return r[0];
    }

    /** 重连/重建会话时断开所有残留 lane 客户端连接（保留 ServerSocket 监听以实现秒连）。 */
    public static void closeActiveClients() {
        int closed = 0;
        for (Lane l : LANES.values()) {
            Socket prev;
            synchronized (l) {
                prev = l.activeClient;
                l.activeClient = null;
                l.activeOut = null;
                l.activeCipher = null;
                l.activeWriter = null;
            }
            if (prev != null) {
                closeQuietly(prev);
                closed++;
                if (l.lane == 2) notifyLaneState(2, false);
            }
        }
        for (Socket s : new ArrayList<>(ACTIVE_SOCKETS)) {
            closeQuietly(s);
            closed++;
        }
        ACTIVE_SOCKETS.clear();
        synchronized (PUSH_LOCK) {
            pushOut = null;
            pushCipher = null;
            pushWriter = null;
        }
        REDIRECT.remove();
        if (closed > 0) {
            Log.i(TAG, "closed " + closed + " active vehicle lane client socket(s)");
        }
    }

    /** 参照实现 e7.I()：RTSP TEARDOWN 130 带 clientTypeUUID → 只关闭对应 lane 的当前连接。 */
    public static void closeLaneByUuid(String uuid) {
        if (uuid == null) {
            return;
        }
        int lane = laneForUuid(uuid.toUpperCase(java.util.Locale.ROOT));
        if (lane < 0) {
            return;
        }
        Lane l = LANES.get(Integer.valueOf(lane));
        if (l == null) {
            return;
        }
        Socket prev;
        synchronized (l) {
            prev = l.activeClient;
            l.activeClient = null;
            l.activeOut = null;
            l.activeCipher = null;
            l.activeWriter = null;
        }
        if (prev != null) {
            closeQuietly(prev);
            if (lane == 0) {
                synchronized (PUSH_LOCK) {
                    pushOut = null;
                    pushCipher = null;
                    pushWriter = null;
                }
            }
            Log.i(TAG, "lane" + lane + " closed by TEARDOWN uuid=" + uuid);
            if (lane == 2) notifyLaneState(2, false);
        }
    }

    /** 会话结束回收（UltraEapBridge.onConnectionStop 调用）。 */
    public static void stopAll() {
        for (Lane l : LANES.values()) {
            Socket prev;
            synchronized (l) {
                prev = l.activeClient;
                l.activeClient = null;
            }
            if (prev != null) {
                closeQuietly(prev);
                if (l.lane == 2) notifyLaneState(2, false);
            }
            try {
                l.server.close();
            } catch (Throwable ignored) {
            }
        }
        LANES.clear();
        for (Socket s : new ArrayList<>(ACTIVE_SOCKETS)) {
            closeQuietly(s);
        }
        ACTIVE_SOCKETS.clear();
        synchronized (PUSH_LOCK) {
            pushOut = null;
            pushCipher = null;
            pushWriter = null;
        }
        REDIRECT.remove();
        msgSeq = 0;
        Log.i(TAG, "all lanes stopped");
    }

    private static Lane ensureLane(int lane) throws Exception {
        return ensureLane(lane, null);
    }

    /**
     * 建或复用一条 lane 的监听。
     *
     * @param local 要绑定的本地地址（参照实现绑主会话的本地地址）；null = 通配，只给 v2 自有的
     *              预监听 {@link #prelistenSync()} 用（那时没有会话上下文）。已有监听的绑定地址不同（预监听先绑了
     *              通配、或会话换了本地地址）时关掉旧监听重建，端口随之变化，由 SETUP 响应里的新 dataPort 告知手机。
     */
    private static Lane ensureLane(final int lane, java.net.InetAddress local) throws Exception {
        Lane existing = LANES.get(lane);
        if (existing != null && !existing.server.isClosed() && sameAddress(existing.bound, local)) {
            return existing;
        }
        synchronized (VehicleLaneBridge.class) {
            Lane again = LANES.get(lane);
            if (again != null && !again.server.isClosed()) {
                if (sameAddress(again.bound, local)) {
                    return again;
                }
                closeLane(again, "rebind " + (local == null ? "wildcard" : local.getHostAddress()));
            }
            // 参照实现 e54：绑定随机端口，dataPort 由 SETUP 响应告知手机
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            java.net.InetAddress bound = local;
            try {
                ss.bind(local == null ? new InetSocketAddress(0) : new InetSocketAddress(local, 0));
            } catch (java.io.IOException bindFailed) {
                if (local == null) {
                    throw bindFailed;
                }
                // v2 自有的退路：会话本地地址绑不上（接口已下线、系统不认这个地址族）时回退通配，
                // 不让 lane 整个起不来；日志里能看出没有绑到会话地址
                Log.w(TAG, "lane" + lane + " bind " + local.getHostAddress() + " failed ("
                        + bindFailed.getMessage() + "); falling back to wildcard");
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(0));
                bound = null;
            }
            int port = ss.getLocalPort();
            final Lane l = new Lane(lane, port, ss, bound);
            LANES.put(lane, l);
            Thread acceptor = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop(l);
                }
            }, "vs-lane-" + lane + "-accept");
            acceptor.setDaemon(true);
            acceptor.start();
            Log.i(TAG, "lane" + lane + " listening on " + port
                    + (bound == null ? " (wildcard)" : " @ " + bound.getHostAddress()));
            return l;
        }
    }

    private static boolean sameAddress(java.net.InetAddress a, java.net.InetAddress b) {
        if (a == b) {
            return true;
        }
        return a != null && b != null && a.equals(b);
    }

    /** 关掉一条 lane 的当前连接与监听（保留 LANES 里的条目，由调用方覆盖）。 */
    private static void closeLane(Lane l, String reason) {
        Socket prev;
        synchronized (l) {
            prev = l.activeClient;
            l.activeClient = null;
            l.activeOut = null;
            l.activeCipher = null;
            l.activeWriter = null;
        }
        if (prev != null) {
            closeQuietly(prev);
            if (l.lane == 2) {
                notifyLaneState(2, false);
            }
        }
        try {
            l.server.close();
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "lane" + l.lane + " closed: " + reason);
    }

    /**
     * 参照实现 e7.java:170 的 {@code Z0 = 主会话 socket.getLocalAddress()}。
     * v2 的 AirPlaySession 没有公开本地地址的取法，这里不读它的私有字段：拿一个 UDP socket connect 到对端
     * （不发包），问内核去往这个对端用哪个本地地址——与主会话 socket 同一对端、同一路由，正常就是同一个地址。
     * 问不到按参照实现 e7.java:2169-2172 用 "::"。
     */
    static java.net.InetAddress sessionLocalAddress(java.net.InetAddress peer) {
        if (peer != null) {
            try {
                DatagramSocket probe = new DatagramSocket(null);
                try {
                    probe.connect(peer, 9);
                    java.net.InetAddress local = probe.getLocalAddress();
                    if (local != null && !local.isAnyLocalAddress()) {
                        return local;
                    }
                } finally {
                    probe.close();
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            return InetAddress.getByName("::");
        } catch (java.net.UnknownHostException e) {
            return null;
        }
    }

    /**
     * 诊断：协商成功后主动 bind lane3(7135)，不再等 07D9F906 SETUP 懒启动。
     * 目的：把"没起监听"与"起了监听手机不连"两种零日志形态分开——
     * 预 bind 后若始终无 accept，门控/授权假设才成立；若手机连入即证明通道可达。
     * 端口虽已 bind，但 dataPort 重定向仍靠 interceptSetup 的 SETUP 钩子，行为不变。
     */
    public static void prelistenSync() {
        try {
            Lane l = ensureLane(2);
            Log.i(TAG, "lane2 prelisten OK localPort=" + l.port + " (waiting for 07D9F906 peer)");
        } catch (Throwable t) {
            Log.w(TAG, "lane3 prelisten failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    private static void acceptLoop(Lane lane) {
        while (!lane.server.isClosed()) {
            final Socket sock;
            try {
                sock = lane.server.accept();
            } catch (Throwable t) {
                Log.i(TAG, "lane" + lane.lane + " accept loop end: " + t.getClass().getSimpleName());
                return;
            }
            java.net.InetAddress expected = lane.expectedPeer;
            if (expected != null && !expected.equals(sock.getInetAddress())) {
                Log.w(TAG, "lane" + lane.lane + " reject connection from " + sock.getRemoteSocketAddress()
                        + " (expected " + expected + ")");
                closeQuietly(sock);
                continue;
            }
            com.carup.car.hs5.Hs5DevicePolicy.tuneLowLatency(sock);
            // 延迟到首帧 ChaCha20-Poly1305 鉴权通过后再替换 lane.activeClient，
            // 防止未鉴权的本机/局域网 TCP 探测直接踢断正在运行的 iPhone 通道。
            Thread worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    serve(lane, sock);
                }
            }, "vs-lane-" + lane.lane + "-conn");
            worker.setDaemon(true);
            worker.start();
        }
    }

    /** lane1 主动推送能力（updateNotify showInZone）。 */
    private static volatile OutputStream pushOut;
    private static volatile VsChaChaPoly pushCipher;
    private static volatile LaneWriter pushWriter;

    /**
     * 主动向手机推一条 ASYNC/COMMAND body（pack+seal 后写 lane1）。
     * 仅 lane1（HIGH vehicle state）连接存活期间有效；主线程调用自动异步卸载。
     */
    public static boolean sendAsync(byte[] body) {
        if (body == null || com.carup.car.ultra.UltraEapBridge.isNativeSessionAlive()) {
            return false;
        }
        final LaneWriter w;
        final OutputStream o;
        final VsChaChaPoly c;
        synchronized (PUSH_LOCK) {
            w = pushWriter;
            o = pushOut;
            c = pushCipher;
        }
        if (w != null) {
            // 参照实现 v50.d → e54.b()：主动推送同样进出站队列（d54.c.offer），队满即断开
            return w.offer(pack(body));
        }
        if (o == null || c == null) {
            Log.w(TAG, "push skipped: lane1 not connected");
            return false;
        }
        if (isMainThread()) {
            final byte[] copy = body.clone();
            try {
                ASYNC_WRITER.execute(() -> writeSealed(o, c, copy, "lane1 push"));
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "lane1 push offload failed: " + t.getClass().getSimpleName());
                return false;
            }
        }
        return writeSealed(o, c, body, "lane1 push");
    }

    /**
     * 参照实现 v50.d 同款：native session 回包里的 messages[] → 对应 lane 数据面。
     * 与应答器共用同一 cipher 锁，保证写帧不交错；主线程调用自动异步卸载。
     */
    public static boolean sendLane(int lane, byte[] body) {
        if (body == null) {
            return false;
        }
        Lane l = LANES.get(Integer.valueOf(lane));
        // 参照实现 v50.d：精确 lane 不在时，非 uiSync(lane2) 回退 lane0、再退 lane1；lane2 不回退
        if (l == null || l.activeOut == null) {
            Lane f = null;
            if (lane != 2) {
                f = LANES.get(Integer.valueOf(0));
                if (f == null || f.activeOut == null) {
                    f = LANES.get(Integer.valueOf(1));
                }
            }
            l = (f != null && f.activeOut != null) ? f : null;
        }
        if (l == null) {
            Log.w(TAG, "lane" + lane + " push skipped: lane absent");
            return false;
        }
        final LaneWriter w;
        final OutputStream o;
        final VsChaChaPoly c;
        synchronized (l) {
            w = l.activeWriter;
            o = l.activeOut;
            c = l.activeCipher;
        }
        if (w != null) {
            // 参照实现 v50.d → e54.b()：native 回包同样进出站队列（d54.c.offer），队满即断开
            return w.offer(pack(body));
        }
        if (o == null || c == null) {
            Log.w(TAG, "lane" + lane + " push skipped: not connected");
            return false;
        }
        final String label = "lane" + lane + " native push";
        if (isMainThread()) {
            final byte[] copy = body.clone();
            try {
                ASYNC_WRITER.execute(() -> writeSealed(o, c, copy, label));
                return true;
            } catch (Throwable t) {
                Log.w(TAG, label + " offload failed: " + t.getClass().getSimpleName());
                return false;
            }
        }
        return writeSealed(o, c, body, label);
    }

    private static boolean writeSealed(OutputStream o, VsChaChaPoly c, byte[] body, String label) {
        try {
            synchronized (c) {
                writeSealedFrame(o, c, pack(body));
            }
            Log.i(TAG, label + " sent: body=" + body.length + "B");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, label + " failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
            return false;
        }
    }

    /** 同一 cipher 锁内封帧 + 写出 + flush（封帧带计数状态，必须与写出在同一个锁内、按发送顺序进行）。 */
    private static void writeSealedFrame(OutputStream out, VsChaChaPoly cipher, byte[] frame) throws Exception {
        synchronized (cipher) {
            out.write(cipher.seal(frame));
            out.flush();
        }
    }

    /**
     * 参照实现 v40 → u40 case 0（u40.java:25-73）：lane 未关闭且这条连接仍是 lane 的当前连接时，
     * 按单调时钟做三项超时检查，命中就 z40.g(reason) 关闭 lane（读线程随后退出并通知状态）。
     */
    private static void laneTick(Lane lane, Socket sock, LaneWriter writer, UiSyncResponder responder) {
        try {
            if (writer.isDead() || lane.activeWriter != writer) {
                return;
            }
            String reason = responder.tick(android.os.SystemClock.elapsedRealtime());
            if (reason != null) {
                Log.w(TAG, "lane" + lane.lane + " closing: " + reason);
                closeQuietly(sock);
            }
        } catch (Throwable t) {
            Log.w(TAG, "lane" + lane.lane + " tick failed: " + t.getClass().getSimpleName());
        }
    }

    /** 一条连接：ChaChaPoly 解密 → APTransport 切帧 → 记录 OPACK body。 */
    private static void serve(Lane lane, Socket sock) {
        ACTIVE_SOCKETS.add(sock);
        OutputStream lane1Out = null;
        // 写者与巡检在首帧鉴权通过后才建；声明在 try 外，finally 里才收得到
        LaneWriter writer = null;
        ScheduledFuture<?> ticker = null;
        try {
            byte[] rd;
            byte[] wr;
            synchronized (lane) {
                rd = lane.readKey;
                wr = lane.writeKey;
            }
            Log.i(TAG, "lane" + lane.lane + " connection from " + sock.getRemoteSocketAddress()
                    + " keys=" + (rd != null && wr != null ? "ready" : "MISSING"));
            if (rd == null || wr == null) {
                return;
            }
            VsChaChaPoly cipher = new VsChaChaPoly(rd, wr);
            // 参照实现 v50 / u50：native 会话存活时，lane0 / lane1 / lane2 全部直通 libhqplay_ultra.so；
            // 仅在无 native 会话（如纯 JVM 单测或降级环境）时回落本地 Java 应答器。
            final boolean useNative = com.carup.car.ultra.UltraEapBridge.isNativeSessionAlive();
            Handler responder;
            if (useNative) {
                final int laneId = lane.lane;
                responder = body -> {
                    com.carup.car.ultra.UltraEapBridge.handleNativeLaneMessage(laneId, body);
                    return null;
                };
                Log.i(TAG, "lane" + lane.lane + " native v50 responder ready");
            } else if (lane.lane == 2) {
                responder = new UiSyncResponder(null, CLUSTER_DISPLAY_ID);
                Log.i(TAG, "lane2 uiSync responder ready (no layout wanted, phone keeps theme, displayUUID=" + CLUSTER_DISPLAY_ID + ")");
            } else {
                responder = new VehicleStateResponder();
            }
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            boolean authenticated = false;
            byte[] sealed = new byte[64 * 1024];
            int have = 0;
            ByteArrayOutputStream plain = new ByteArrayOutputStream();
            int packages = 0;
            while (true) {
                if (have >= sealed.length) {
                    Log.w(TAG, "lane" + lane.lane + " sealed buffer full (" + have + "B); closing");
                    return;
                }
                int n = in.read(sealed, have, sealed.length - have);
                if (n < 0) {
                    break;
                }
                have += n;
                int used = cipher.open(sealed, have, plain);
                if (used < 0) {
                    Log.w(TAG, "lane" + lane.lane + " frame auth failed; closing");
                    return;
                }
                if (used > 0) {
                    if (!authenticated) {
                        authenticated = true;
                        Socket prev;
                        synchronized (lane) {
                            prev = lane.activeClient;
                            lane.activeClient = sock;
                        }
                        if (prev != null && prev != sock) {
                            Log.i(TAG, "lane" + lane.lane + " closing displaced previous client socket");
                            closeQuietly(prev);
                        }
                        // 参照实现 d54：出站写队列 + 单写者线程；队满 / 写超时 / 写失败 → d54.a() 断开这条连接
                        writer = new LaneWriter(
                                "vs-lane-" + lane.lane + "-writer",
                                frame -> writeSealedFrame(out, cipher, frame),
                                reason -> {
                                    Log.w(TAG, "lane" + lane.lane + " outbound disconnected reason=" + reason);
                                    closeQuietly(sock);
                                });
                        synchronized (lane) {
                            lane.activeOut = out;
                            lane.activeCipher = cipher;
                            lane.activeWriter = writer;
                        }
                        if (lane.lane == 2) {
                            notifyLaneState(2, true);
                            if (responder instanceof UiSyncResponder) {
                                final UiSyncResponder syncResponder = (UiSyncResponder) responder;
                                final LaneWriter laneWriter = writer;
                                ticker = LANE_TIMER.scheduleAtFixedRate(
                                        () -> laneTick(lane, sock, laneWriter, syncResponder),
                                        50L, 50L, TimeUnit.MILLISECONDS);
                            }
                        }
                        if (lane.lane == 0) {   // FF4A6720（参照实现 lane0）作为主动推送通道
                            lane1Out = out;
                            synchronized (PUSH_LOCK) {
                                pushOut = out;
                                pushCipher = cipher;
                                pushWriter = writer;
                            }
                            Log.i(TAG, "lane0 push channel armed");
                        }
                    }
                    System.arraycopy(sealed, used, sealed, 0, have - used);
                    have -= used;
                }
                byte[] p = plain.toByteArray();
                plain.reset();
                int consumed = dispatchPackages(lane, p, responder, writer, useNative);
                if (consumed < 0) {
                    Log.w(TAG, "lane" + lane.lane + " corrupt APTransport framing; closing");
                    return;
                }
                if (consumed < p.length) {
                    plain.write(p, consumed, p.length - consumed);
                }
                packages++;
                if (packages <= 3 || packages % 50 == 0) {
                    Log.i(TAG, "lane" + lane.lane + " sealed chunks processed=" + packages + " buffered=" + have);
                }
            }
            Log.i(TAG, "lane" + lane.lane + " phone closed connection");
        } catch (Throwable t) {
            Log.w(TAG, "lane" + lane.lane + " serve ended: " + t.getClass().getSimpleName() + " " + t.getMessage());
        } finally {
            ACTIVE_SOCKETS.remove(sock);
            boolean cleared = false;
            synchronized (lane) {
                if (lane.activeClient == sock) {
                    lane.activeClient = null;
                    lane.activeOut = null;
                    lane.activeCipher = null;
                    lane.activeWriter = null;
                    cleared = true;
                }
            }
            if (cleared && lane.lane == 2) {
                notifyLaneState(2, false);
            }
            if (lane.lane == 0 && lane1Out != null) {
                synchronized (PUSH_LOCK) {
                    if (pushOut == lane1Out) {
                        pushOut = null;
                        pushCipher = null;
                        pushWriter = null;
                    }
                }
            }
            if (ticker != null) {
                ticker.cancel(false);
            }
            if (writer != null) {
                writer.close();
            }
            closeQuietly(sock);
        }
    }

    /** lane 应答机统一接口（vehicle state / uiSync 共用收发管线）。 */
    interface Handler {
        List<byte[]> handle(byte[] body);
    }

    /**
     * 切分 APTransport 包，记录并交给应答器，把应答用 writeKey 封帧发回。
     * 返回消耗字节数。
     */
    private static int dispatchPackages(Lane lane, byte[] p, Handler responder, LaneWriter writer, boolean useNative) {
        int at = 0;
        while (p.length - at >= HEADER) {
            int size = be32(p, at);
            if (size < HEADER || size > MAX_PACKAGE) {
                Log.w(TAG, "lane" + lane.lane + " implausible package size " + size + " at " + at);
                return -1;
            }
            if (p.length - at < size) {
                break;
            }
            int kind = be32(p, at + 4);
            int type = be32(p, at + 16);
            long token = ((long) be32(p, at + 20) << 32) | (be32(p, at + 24) & 0xffffffffL);
            byte[] body = new byte[size - HEADER];
            System.arraycopy(p, at + HEADER, body, 0, body.length);
            msgSeq++;
            Log.i(TAG, "lane" + lane.lane + " APTransport kind=" + tag(kind) + " type=" + tag(type)
                    + " token=" + token + " body=" + body.length + "B seq=" + msgSeq);
            if (dropsInboundPackage(kind)) {
                at += size;
                continue;
            }
            if (kind == KIND_SYNC) {
                // 参照实现 e54.java:66-71：sync 先回 rply；写不进队列（队满 / 已断开）就结束这条连接
                if (!writer.offer(buildSyncReplyFrame(token))) {
                    return -1;
                }
            }
            // 参照实现 z40.java:279-288（z40，字节码 1000-1092）：形态 A 的 lane2 执行器只把
            // kind∈{sync,asyn}+type=cmnd 或 kind∈{0,sync,asyn}+type=comm 的包交给应答器，其余 invalid_ui_wire 并关闭连接。
            // lane0/1（vehicle state）在参照实现那边走 e54 / native，不经 z40，保持「只丢 rply」（e54.java:65）。
            if (!useNative && lane.lane == 2 && !acceptsUiSyncPackage(kind, type)) {
                Log.w(TAG, "lane2 invalid_ui_wire: APTransport kind=" + tag(kind) + " type=" + tag(type)
                        + "; closing");
                return -1;
            }
            // 移除每包同步落盘 vs-lane/*.opack 及冗余二次 OPACK 解码，消除外置存储泄漏、IO 阻塞与 2× CPU 消耗
            if (!reply(lane, body, responder, writer)) {
                Log.w(TAG, "lane2 invalid_ui_wire: responder threw; closing");
                return -1;
            }
            at += size;
        }
        return at;
    }

    /**
     * 一条请求 → 应答器 → 0..N 条 ASYNC/COMMAND 帧，writeKey 加密后发回。
     *
     * @return false = 应答器抛出了协议异常与 IllegalArgumentException 之外的异常，连接须按 invalid_ui_wire 关闭
     */
    private static boolean reply(Lane lane, byte[] body, Handler responder, LaneWriter writer) {
        final List<byte[]> answers;
        try {
            answers = responder.handle(body);
        } catch (Throwable t) {
            // 参照实现 z40.java:286-288、:293-296（z40，字节码 1124-1132）：应答器只把 d50 与 IllegalArgumentException 转成协议失败态；
            // 其余异常落到执行器的 catch (Exception)，记 invalid_ui_wire 并关闭连接。
            return handlesResponderThrow(lane.lane, t);
        }
        if (answers == null) {
            return true;
        }
        // 参照实现 e54.b()：应答经容量 32 的出站队列交给单写者线程，读线程不再同步写 socket；
        // 写不进队列说明连接已被 d54.a() 断开。
        for (byte[] answer : answers) {
            byte[] frame = pack(answer);
            Log.i(TAG, "lane" + lane.lane + " reply queued: answer=" + answer.length
                    + "B frame=" + frame.length + "B");
            if (!writer.offer(frame)) {
                break;
            }
        }
        return true;
    }

    /**
     * 应答器抛出异常后的处置：lane2 返回 false，连接按 invalid_ui_wire 关闭；
     * lane0/1 沿用旧行为，只记日志、连接保持。
     *
     * @return true = 连接保持
     */
    static boolean handlesResponderThrow(int lane, Throwable t) {
        Log.w(TAG, "lane" + lane + " reply failed: " + t.getClass().getSimpleName() + " " + t.getMessage());
        return lane != 2;
    }

    /**
     * 参照实现 e54.java:65-74：入站类型为 rply 时整包丢弃（不投递应答器）；sync 回 rply 应答后包体照常投递；
     * 其余类型都当负载投递。
     */
    static boolean dropsInboundPackage(int kind) {
        return kind == KIND_RPLY;
    }

    /**
     * 参照实现 z40.java:279-288（z40，字节码 1000-1092）：lane2 只把 kind∈{sync,asyn} 且 type=cmnd、
     * 或 kind∈{0,sync,asyn} 且 type=comm 的包交给应答器，其余按 invalid_ui_wire 关闭连接。
     */
    static boolean acceptsUiSyncPackage(int kind, int type) {
        boolean syncOrAsync = kind == KIND_SYNC || kind == KIND_ASYNC;
        if (syncOrAsync && type == TYPE_COMMAND) {
            return true;
        }
        return (kind == 0 || syncOrAsync) && type == TYPE_COMM;
    }

    /** 32B APTransport rply 应答帧：len=32，偏移 4 = rply，8..19 与 28..31 为 0，偏移 20 回显入站 8 字节令牌。 */
    static byte[] buildSyncReplyFrame(long token) {
        byte[] p = new byte[HEADER];
        put32(p, 0, HEADER);
        put32(p, 4, KIND_RPLY);
        put32(p, 20, (int) (token >>> 32));
        put32(p, 24, (int) token);
        return p;
    }

    /** LIVI APTransport 帧：32B 大端头（ASYNC/COMMAND，token=0）+ body。 */
    private static byte[] pack(byte[] body) {
        byte[] p = new byte[HEADER + body.length];
        put32(p, 0, p.length);
        put32(p, 4, KIND_ASYNC);
        // 8..15 保留零
        put32(p, 16, TYPE_COMMAND);
        // 20..27 token 零（异步命令）；28..31 保留零
        System.arraycopy(body, 0, p, HEADER, body.length);
        return p;
    }

    private static void put32(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    private static volatile int msgSeq;

    /** 解 OPACK 外层（pluginID/pluginData）与内层（command/transactionID/values），并落盘原始字节。 */
    private static void decodeAndDump(Lane lane, byte[] body, int seq) {
        dumpRaw(lane, body, seq);
        try {
            Object outerObj = OpackCodec.decode(body);
            if (!(outerObj instanceof Map)) {
                Log.i(TAG, "lane" + lane.lane + " seq=" + seq + " outer not a map: " + outerObj);
                return;
            }
            Map<?, ?> outer = (Map<?, ?>) outerObj;
            Object pluginId = outer.get("pluginID");
            Object pluginData = outer.get("pluginData");
            if (!(pluginData instanceof byte[])) {
                Log.i(TAG, "lane" + lane.lane + " seq=" + seq + " no pluginData; outer=" + outer);
                return;
            }
            Object innerObj = OpackCodec.decode((byte[]) pluginData);
            if (!(innerObj instanceof Map)) {
                Log.i(TAG, "lane" + lane.lane + " seq=" + seq + " inner not a map: " + innerObj);
                return;
            }
            Map<?, ?> inner = (Map<?, ?>) innerObj;
            Object command = inner.get("command");
            Object txn = inner.get("transactionID");
            Object values = inner.get("values");
            Log.i(TAG, "lane" + lane.lane + " seq=" + seq + " pluginID=" + pluginId
                    + " command=" + command + " txn=" + txn
                    + " values=" + summarize(values));
        } catch (Throwable t) {
            Log.w(TAG, "lane" + lane.lane + " seq=" + seq + " OPACK decode failed: "
                    + t.getClass().getSimpleName() + " " + t.getMessage() + preview(body));
        }
    }

    /** 控制请求的 values 内容精简展示（writeRequest 时直接给出 iid→值）。 */
    private static String summarize(Object values) {
        if (values == null) {
            return "null";
        }
        String s = String.valueOf(values);
        return s.length() <= 600 ? s : s.substring(0, 600) + "…";
    }

    /** 每条消息原始 body 落盘，供离线开发应答（externalFilesDir/vs-lane/）。 */
    private static void dumpRaw(Lane lane, byte[] body, int seq) {
        try {
            android.content.Context ctx = com.carup.car.ultra.UltraEapBridge.appContext();
            if (ctx == null) {
                return;
            }
            java.io.File dir = new java.io.File(ctx.getExternalFilesDir(null), "vs-lane");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            java.io.File f = new java.io.File(dir, "lane" + lane.lane + "-" + seq + ".opack");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            try {
                fos.write(body);
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {
            // 落盘失败不影响抓包主流程
        }
    }

    private static String preview(byte[] body) {
        int n = Math.min(body.length, 64);
        StringBuilder sb = new StringBuilder(" hex=");
        for (int i = 0; i < n; i++) {
            sb.append(Character.forDigit((body[i] >> 4) & 0xf, 16));
            sb.append(Character.forDigit(body[i] & 0xf, 16));
        }
        if (body.length > n) {
            sb.append("…");
        }
        return sb.toString();
    }

    private static String tag(int v) {
        char[] c = {
                (char) (v >>> 24 & 0xff), (char) (v >>> 16 & 0xff),
                (char) (v >>> 8 & 0xff), (char) (v & 0xff)
        };
        for (char x : c) {
            if (x < 0x20 || x > 0x7e) {
                return "0x" + Integer.toHexString(v);
            }
        }
        return new String(c);
    }

    private static int be32(byte[] b, int at) {
        return ((b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16)
                | ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
    }

    /** SETUP seed 可能是 Long/Integer/String；统一成无符号十进制字符串（对齐 unsignedPlistDecimal）。 */
    private static String seedDecimal(Object raw) {
        try {
            if (raw == null) {
                return null;
            }
            if (raw instanceof String) {
                return ((String) raw).trim();
            }
            if (raw instanceof Long) {
                return Long.toUnsignedString((Long) raw);
            }
            if (raw instanceof Number) {
                return Long.toUnsignedString(((Number) raw).longValue());
            }
            return raw.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 反射 AirPlaySession.peerInetAddress()：AirPlay 控制连接的对端（iPhone）地址。 */
    private static java.net.InetAddress peerAddress(Object session) {
        try {
            java.lang.reflect.Method m = session.getClass().getMethod("peerInetAddress");
            Object r = m.invoke(session);
            return r instanceof java.net.InetAddress ? (java.net.InetAddress) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 反射 AirPlaySession.getSharedSecret()（public 实例方法，返回 byte[]）。 */
    private static byte[] sharedSecret(Object session) {
        try {
            java.lang.reflect.Method m = session.getClass().getMethod("getSharedSecret");
            Object r = m.invoke(session);
            return r instanceof byte[] ? (byte[]) r : null;
        } catch (Throwable t) {
            Log.w(TAG, "getSharedSecret reflect failed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    /** RFC 5869 HKDF-SHA512，输出 32 字节（与 AirPlayCrypto.hkdfSha512 同算法）。 */
    private static byte[] hkdfSha512(byte[] ikm, byte[] salt, byte[] info) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(salt, "HmacSHA512"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA512"));
        mac.update(info);
        byte[] t = mac.doFinal(new byte[] { 0x01 });
        byte[] out = new byte[32];
        System.arraycopy(t, 0, out, 0, 32);
        return out;
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (Throwable ignored) {
        }
    }
}
