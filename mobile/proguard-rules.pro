# ============================================================================
# CarUp (mobile) R8 / ProGuard rules — release minify + shrink
#
# 原则：只 keep 反射/JNI/框架入口需要按名字访问的类与成员，不用
# -dontobfuscate / -dontshrink 全局关闭。每条规则后标注反射调用点（文件:行号）。
# 默认规则 proguard-android-optimize.txt 由 build.gradle.kts 提供，已包含 AGP 自动 keep
# （Manifest 组件、@Keep、native 方法名、View 构造器、枚举 values/valueOf、Parcelable 等）。
# ============================================================================

# ----------------------------------------------------------------------------
# 1. JSch（com.github.mwiede:jsch 0.2.21）—— 全部通过 Class.forName + 字符串访问
#    hs5/.../panel/SosFlashChannel.java:102          Class.forName("com.jcraft.jsch.JSch").newInstance()
#    hs5/.../panel/SosFlashChannel.java:111          cfg.put("ssh-dss", "com.jcraft.jsch.jce.SignatureDSA")
#    hs5/.../wireless/GuestSoftApLauncher.java:300   Class.forName("com.jcraft.jsch.Logger")
#    hs5/.../wireless/GuestSoftApLauncher.java:352   Class.forName("com.jcraft.jsch.UserInfo")
#    hs5/.../wireless/GuestSoftApLauncher.java:353   Class.forName("com.jcraft.jsch.UIKeyboardInteractive")
#    hs5/.../wireless/GuestSoftApLauncher.java:404   Class.forName("com.jcraft.jsch.JSch").newInstance()
#    hs5/.../wireless/GuestSoftApLauncher.java:423   cfg.put("ssh-dss", "com.jcraft.jsch.jce.SignatureDSA")
#    JSch 内部还按算法名用 Class.forName 查 com.jcraft.jsch.jce.* 实现——名字不在源码出现，整包 keep。
# ----------------------------------------------------------------------------
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**

# ----------------------------------------------------------------------------
# 2. BouncyCastle（bcprov/bctls-jdk18on 1.79）——
#    TLS-PSK / SRP6a 走 Provider.getService(算法名) + 内部 Class.forName 实例化引擎类。
# ----------------------------------------------------------------------------
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# ----------------------------------------------------------------------------
# 3. 本项目自身类的反射目标（hs5 模块用 java.lang.reflect 读 shared/common 的类）
# ----------------------------------------------------------------------------

# 3a. BydHudRouteState / BydHudGuidance / BydAppleManeuver —— 仪表视图按字段名读取：
#     hs5/.../ultra/CarPlayDataHub.java:126,135,138,141-144,151,154,158
#     hs5/.../ultra/OpUltraDashboardView.java:144,148,150,151,153,155,169,171
#     hs5/.../ultra/UltraClusterWindow.java:1445,1453,1458,1466,1476,1492,1495,1496,1509,1512,1516
#     getField("routeActive"|"currentRoad"|"navNextRoad"|"distanceMeters"|"remainingMeters"|
#            "remainingSeconds"|"arrivalEpochSeconds"|"rawAppleType"|"maneuver"|"road"|"type")
#     getMethod("current") / getMethod("currentApple")
-keep class com.shilapi.xcertplay.hud.BydHudRouteState { *; }
-keep class com.shilapi.xcertplay.hud.BydHudGuidance { *; }
-keep class com.shilapi.xcertplay.hud.BydAppleManeuver { *; }

# 3b. AirPlaySession —— 反射方法：
#     hs5/.../ultra/lane/VehicleLaneBridge.java:871   session.getClass().getMethod("peerInetAddress")
#     hs5/.../ultra/lane/VehicleLaneBridge.java:882   session.getClass().getMethod("getSharedSecret")
#     验证发现：Kotlin 属性 getter 必须写精确返回类型 byte[]，用 `public * getSharedSecret()` 通配不生效
#     （首轮 mapping: getSharedSecret -> m 被内联重命名；改为精确类型后 -> getSharedSecret）。
#     类名本身可混淆（调用方用 session.getClass()，不需要类名）。
#     注：UltraClusterWindow.java:1554 的 getField("pendingNightMode") 是 Kotlin private var，
#     getField 只返回 public 字段，且该路径第一步 Class.forName("com.shilapi.xcertplay.CarPlayBackgroundSession")
#     在本仓库不存在——debug/release 均在 catch 返回 null，不构成回归，无需 keep。
-keepclassmembers class com.shilapi.xcertplay.airplay.AirPlaySession {
    public java.net.InetAddress peerInetAddress();
    public byte[] getSharedSecret();
}

# 3c. CarPlayHostActivity.activeAirPlaySession（Kotlin private var）：
#     hs5/.../ultra/UltraClusterWindow.java:1550     owner.getClass().getField("activeAirPlaySession")
-keepclassmembers class com.shilapi.xcertplay.CarPlayHostActivity {
    public * activeAirPlaySession;
    private * activeAirPlaySession;
}

# 3d. Iap2Frame 构造器 —— QisiMediaBridge 反射（注意：调用点目前在 /* */ 注释块内，
#     属预留路径；Iap2CsmChannel.send 的 Kotlin 签名带默认参数，getMethod("send", frameClass, long.class)
#     在 debug 里也匹配不到——不是 R8 回归）。
#     hs5/.../media/QisiMediaBridge.java:79-83（注释块）
#         Class.forName("com.shilapi.xcertplay.iap2.wire.Iap2Frame").getConstructor(int.class, byte[].class)
-keep class com.shilapi.xcertplay.iap2.wire.Iap2Frame {
    public <init>(int, byte[]);
    public *;
}
# Iap2CsmChannel 实际在 transport 包（非 iap2）。send 带 Kotlin 默认参数，JVM 签名为
# send(Iap2Frame,long,int,Object)；保留所有 send 重载的原名以备预留路径启用。
-keepclassmembers class com.shilapi.xcertplay.transport.Iap2CsmChannel {
    public * send*(...);
}

# 3e. CarPlayMediaSessionBridge —— androidTest 反射（release 不含测试；与 AGP 自动规则一致）
-keep class com.shilapi.xcertplay.media.CarPlayMediaSessionBridge { *; }

# ----------------------------------------------------------------------------
# 4. JNI / native 方法（native 侧按 JNI 名字规则 Java_<pkg>_<Class>_<method> 查找）
#    hs5/.../airplay/ultra/LiviUltraNative.java:14,32-38    System.loadLibrary("hqplay_ultra")
#    shared/.../media/SpeexEchoCanceller.java:33,46-51      System.loadLibrary("speex_echo")
#    shared/.../transport/LinuxI2cTransport.kt:121,137-144  System.loadLibrary("xcertplay_i2c")
#    UltraEapBridge（hs5/.../ultra/UltraEapBridge.java）本身无 JNI，通过 UltraNativeSession→LiviUltraNative
#    调用；keep LiviUltraNative 整类即可覆盖 native 回调查找路径。
# ----------------------------------------------------------------------------
-keep class com.shilapi.xcertplay.airplay.ultra.LiviUltraNative { *; }
-keep class com.shilapi.xcertplay.media.SpeexEchoCanceller { *; }
-keep class com.shilapi.xcertplay.transport.LinuxI2cTransport { *; }

# ----------------------------------------------------------------------------
# 5. Android Auto / androidx.car.app（MyCarAppService）
#    shared/.../shared/MyCarAppService.kt:7  class MyCarAppService : CarAppService()
#    库自带 consumer rules；显式 keep 项目内 CarAppService/Session/Screen 子类。
# ----------------------------------------------------------------------------
-keep public class * extends androidx.car.app.CarAppService { *; }
-keep public class * extends androidx.car.app.Session { *; }
-keep public class * extends androidx.car.app.Screen { *; }
-keep class com.shilapi.xcertplay.shared.MyCarAppService { *; }
-keep class com.shilapi.xcertplay.shared.MyCarAppSession { *; }

# ----------------------------------------------------------------------------
# 6. 序列化/协议类
#    全仓无 kotlinx.serialization / Gson / Moshi / Jackson；协议走 BplistCodec/OpackCodec
#    （手写 Map）与 org.json.JSONObject（键名字符串，不受混淆影响）。无需额外 keep。
# ----------------------------------------------------------------------------

# ----------------------------------------------------------------------------
# 7. 保留行号与源文件名（崩溃栈可读；不影响体积）
# ----------------------------------------------------------------------------
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ----------------------------------------------------------------------------
# 8. -dontwarn：两轮构建均未出现 missing-class 警告，无需添加。
# ----------------------------------------------------------------------------
