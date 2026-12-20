package com.local.bydprobe;

import android.accessibilityservice.AccessibilityService;
import android.content.SharedPreferences;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 车机自启动 / 极速模式白名单的“辅助探测”服务。
 *
 * 设计原则（安全）：
 *  - 默认只做节点探测与日志，不自动点击；
 *  - 自动点击需用户在界面显式打开开关，且只在“设置/比亚迪”类窗口、
 *    且窗口文本包含自启动/启动管理/极速/后台等关键词时才动作；
 *  - 只点击文本匹配本应用名的那一行附近的开关，不做全局点击；
 *  - 所有识别到的节点写入文件，供车上实测后固化具体 resource-id。
 */
public class AutoBootService extends AccessibilityService {

    public static final String PREFS = "bydprobe_acc";
    public static final String KEY_AUTO = "auto_click";
    public static final String KEY_DUMP = "dump_window";

    public static volatile String lastDump = "(尚未采集)";
    public static volatile String lastAction = "(无)";

    private long lastDumpMs = 0;
    private int dumpCount = 0;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        String pkg = String.valueOf(event.getPackageName());
        CharSequence title = event.getText() != null && !event.getText().isEmpty()
                ? event.getText().toString() : "";

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean dump = sp.getBoolean(KEY_DUMP, true);
        boolean auto = sp.getBoolean(KEY_AUTO, false);

        long now = System.currentTimeMillis();
        if (dump && now - lastDumpMs > 1500) {
            lastDumpMs = now;
            String report = buildDump(pkg, title, root);
            lastDump = report;
            appendFile(report);
        }

        if (auto && isSettingsLike(pkg) && looksLikeBootPage(root)) {
            tryAutoClick(root, pkg);
        }
    }

    @Override
    public void onInterrupt() {
        lastAction = "无障碍服务被中断";
    }

    private boolean isSettingsLike(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(Locale.US);
        return p.contains("settings") || p.contains("byd") || p.contains("dilink")
                || p.contains("auto") || p.contains("vehicle");
    }

    private boolean looksLikeBootPage(AccessibilityNodeInfo root) {
        StringBuilder all = new StringBuilder();
        collectText(root, all, 0, 400);
        String s = all.toString();
        return s.contains("自启动") || s.contains("启动管理") || s.contains("开机启动")
                || s.contains("极速模式") || s.contains("后台") || s.contains("省电")
                || s.contains("应用管理") || s.contains("权限管理");
    }

    private void tryAutoClick(AccessibilityNodeInfo root, String pkg) {
        List<AccessibilityNodeInfo> hits = new ArrayList<>();
        collectNameMatches(root, hits, 0);
        for (AccessibilityNodeInfo textNode : hits) {
            AccessibilityNodeInfo p = textNode;
            for (int up = 0; up < 4 && p != null; up++) {
                AccessibilityNodeInfo target = findSwitchNear(p);
                if (target != null) {
                    boolean ok = false;
                    try {
                        ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    } catch (Throwable ignored) {
                    }
                    lastAction = "[" + pkg + "] 已点击开关: id=" + target.getViewIdResourceName()
                            + " text=" + safeText(textNode) + " result=" + ok;
                    return;
                }
                p = p.getParent();
            }
        }
        lastAction = "[" + pkg + "] 命中应用名但未找到附近开关（已记录节点）";
    }

    private AccessibilityNodeInfo findSwitchNear(AccessibilityNodeInfo node) {
        if (node == null) return null;
        CharSequence cls = node.getClassName();
        boolean isSwitch = cls != null && (cls.toString().contains("Switch")
                || cls.toString().contains("CheckBox")
                || cls.toString().contains("ToggleButton"));
        if (isSwitch && node.isClickable()) return node;
        // 可点击的容器（很多车机把整行做成可点击）
        if (node.isClickable() && node.isEnabled()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            AccessibilityNodeInfo r = findSwitchNear(c);
            if (r != null) return r;
        }
        return null;
    }

    private void collectNameMatches(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 14 || out.size() > 20) return;
        CharSequence t = n.getText();
        if (t != null) {
            String s = t.toString();
            if (s.contains("BYD律动") || s.contains("律动测试") || s.contains("bydprobe")) {
                out.add(n);
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            collectNameMatches(n.getChild(i), out, depth + 1);
        }
    }

    private void collectText(AccessibilityNodeInfo n, StringBuilder sb, int depth, int budget) {
        if (n == null || depth > 12 || budget <= 0) return;
        CharSequence t = n.getText();
        if (t != null && t.length() > 0) {
            sb.append(t).append(' ');
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            collectText(n.getChild(i), sb, depth + 1, budget - 1);
        }
    }

    private String buildDump(String pkg, String title, AccessibilityNodeInfo root) {
        StringBuilder sb = new StringBuilder();
        sb.append("===== 窗口 ").append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()))
                .append(" pkg=").append(pkg)
                .append(" title=").append(title).append(" =====\n");
        dumpTree(root, sb, 0, new int[]{0});
        return sb.toString();
    }

    private void dumpTree(AccessibilityNodeInfo n, StringBuilder sb, int depth, int[] count) {
        if (n == null || depth > 14 || count[0] > 220) return;
        CharSequence id = n.getViewIdResourceName();
        CharSequence text = n.getText();
        CharSequence cls = n.getClassName();
        if ((text != null && text.length() > 0) || id != null) {
            for (int i = 0; i < depth; i++) sb.append("  ");
            sb.append("cls=").append(cls)
                    .append(" id=").append(id)
                    .append(" text=").append(text)
                    .append(" click=").append(n.isClickable())
                    .append(" checked=").append(n.isChecked())
                    .append(" enabled=").append(n.isEnabled())
                    .append('\n');
            count[0]++;
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            dumpTree(n.getChild(i), sb, depth + 1, count);
        }
    }

    private String safeText(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        return t == null ? "" : t.toString();
    }

    private void appendFile(String report) {
        try {
            File dir = getExternalFilesDir(null);
            if (dir == null) return;
            File f = new File(dir, "accessibility_dump.txt");
            FileOutputStream fo = new FileOutputStream(f, true);
            fo.write(report.getBytes("UTF-8"));
            fo.close();
            dumpCount++;
        } catch (Throwable ignored) {
        }
    }
}
