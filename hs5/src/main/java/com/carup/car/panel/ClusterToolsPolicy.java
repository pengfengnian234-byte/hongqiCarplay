package com.carup.car.panel;

/**
 * 仪表工具页的纯逻辑，不依赖 Android 类，便于单测。
 * 文案与规则逐条对应参照实现的仪表 App。
 */
final class ClusterToolsPolicy {

    /** 参照实现 RunnableC0005c0 case 1：F0.d(str, 80, 6000)。 */
    static final int LOG_MAX_LINES = 80;
    static final int LOG_MAX_CHARS = 6000;

    private ClusterToolsPolicy() {
    }

    /**
     * 面板日志截尾，逐行复刻参照实现 F0.d(str, i, i2)（F0.java:43-61）：
     * 先按字符上限丢掉开头，再从末尾往前数，超过 i 行就丢到只剩 i 行；
     * 截断点落在行中间时，若后面还有换行就把这一整行也丢掉（从下一个换行之后开始保留）。
     */
    static String clampLog(String text, int maxLines, int maxChars) {
        if (text.isEmpty()) {
            return text;
        }
        int start = Math.max(0, text.length() - maxChars);
        int length = text.endsWith("\n") ? text.length() - 1 : text.length();
        int lines = 1;
        for (int i = length - 1; i >= start; i--) {
            if (text.charAt(i) == '\n' && (lines = lines + 1) > maxLines) {
                start = i + 1;
                break;
            }
        }
        if (start > 0 && text.charAt(start - 1) != '\n') {
            int nl = text.indexOf('\n', start);
            if (nl >= 0 && nl < length) {
                start = nl + 1;
            }
        }
        return text.substring(start);
    }

    /**
     * SSH 任务回调是否还要写日志（参照实现 m0.1，字节码 45-63、171-192：先比对任务序号，再查
     * isFinishing() / isDestroyed()）。gen 为负表示这个任务不参与代际（只有检测任务参与）。
     */
    static boolean acceptSshCallback(int gen, int latestGen, boolean finishing, boolean destroyed) {
        if (gen >= 0 && gen != latestGen) {
            return false;
        }
        return !finishing && !destroyed;
    }

    /** 清理旧版备份结束后的补充行：成功才有「已执行」，失败的原因已由通道写进日志（参照实现只记未完成原因并弹提示）。 */
    static String cleanBackupsDoneLine(boolean ok) {
        return ok ? "✓ 已执行旧版冗余备份清理" : null;
    }
}
