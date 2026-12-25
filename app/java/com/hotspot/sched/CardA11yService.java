package com.hotspot.sched;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * UniSIM 式读取：监听运营商 App 的余量查询 / 余额查询页，收集无障碍文本并解析出话费与剩余流量。
 * 由 root 在 App 启动时自动写入 enabled_accessibility_services 开启。
 */
public final class CardA11yService extends AccessibilityService {
    private static final long READ_DELAY_MS = 180;
    private static final long[] RETRY_DELAY_MS = {350, 850, 1800, 2400};
    private static final int MAX_NODES = 900;
    private static final int MAX_TEXT_ITEMS = 550;
    private static final int MAX_DEPTH = 45;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable read = new Runnable() {
        @Override
        public void run() {
            readPage();
        }
    };
    private String requestedPkg;
    private boolean retryPending;
    private int nextRetry;
    private long navAt;
    private String navPkg = "";
    private int navCount;
    private static final String[] NAV_TEXTS = {
            "余量查询", "套餐余量", "流量查询", "余额查询", "账户余额",
            "剩余流量", "剩余话费", "话费余额", "我的余量", "余量"
    };
    private static final String[] NAV_BLOCK = {
            "办理", "订购", "充值", "商城", "客服", "活动", "推荐", "视频", "会员", "权益", "签到", "领取", "抽奖", "广告"
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        SharedPreferences.Editor ed = CardFetcher.prefs(this).edit();
        ed.putBoolean("a11y_connected", true);
        ed.putString("a11y_msg", "读取服务已连接，打开运营商 App 的余量查询/余额查询页即可自动读取");
        ed.apply();
        schedule(null);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) {
            return;
        }
        String pkg = event.getPackageName().toString();
        if (CarrierPageParser.carrierForPackage(pkg).isEmpty()) {
            return;
        }
        schedule(pkg);
    }

    private void schedule(String pkg) {
        if (pkg != null) {
            requestedPkg = pkg;
        }
        if (!retryPending && handler.hasCallbacks(read)) {
            return;
        }
        handler.removeCallbacks(read);
        retryPending = false;
        nextRetry = 0;
        handler.postDelayed(read, READ_DELAY_MS);
    }

    private void readPage() {
        retryPending = false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            root = foregroundRoot();
        }
        if (root == null) {
            retry("未获取到页面节点");
            return;
        }
        try {
            String pkg = root.getPackageName() == null ? "" : root.getPackageName().toString();
            String carrier = CarrierPageParser.carrierForPackage(pkg);
            if (carrier.isEmpty()) {
                // 服务刚连接、还没收到运营商页面事件时静默退出，不覆盖连接提示
                if (requestedPkg == null) {
                    return;
                }
                retry("前台不是运营商 App");
                return;
            }
            requestedPkg = pkg;
            List<String> texts = new ArrayList<>();
            int[] counter = new int[]{0};
            collect(root, texts, 0, counter);
            CarrierPageParser.Reading reading = CarrierPageParser.parse(carrier, texts);
            if (reading == null) {
                // 自动读取场景：尝试点击「余量查询 / 余额查询」等入口后重读
                if (tryNav(root, carrier)) {
                    return;
                }
                retry("未识别到查询页汇总（请停留在余量查询/余额查询页）");
                return;
            }
            save(carrier, reading);
        } finally {
            recycle(root);
        }
    }

    private void save(String carrier, CarrierPageParser.Reading r) {
        boolean any = false;
        StringBuilder parts = new StringBuilder();
        long now = System.currentTimeMillis();
        SharedPreferences.Editor ed = CardFetcher.prefs(this).edit();
        if (!r.balance.isEmpty()) {
            ed.putString("card_balance", r.balance);
            ed.putString("card_balance_raw", "");
            parts.append("话费 ").append(r.balance).append(" 元");
            any = true;
        }
        if (!r.data.isEmpty()) {
            ed.putString("card_data", r.data);
            ed.putString("card_data_raw", "");
            if (parts.length() > 0) {
                parts.append("，");
            }
            parts.append("剩余流量 ").append(r.data);
            any = true;
        }
        if (r.usedBytes >= 0) {
            ed.putLong("a11y_used", r.usedBytes);
        }
        if (r.totalBytes >= 0) {
            ed.putLong("a11y_total", r.totalBytes);
        }
        if (any) {
            ed.putString("card_carrier", carrier);
            ed.putLong("card_ts", now);
            ed.putString("card_source", "运营商App");
            ed.putString("a11y_msg", "已读取（" + carrier + "）：" + parts + " · " + CardFetcher.fmtTime(now));
        }
        ed.apply();
    }

    private boolean tryNav(AccessibilityNodeInfo root, String carrier) {
        long now = System.currentTimeMillis();
        long autoTs = CardFetcher.prefs(this).getLong("auto_run_ts", 0);
        if (autoTs <= 0 || now - autoTs > 22000) {
            return false;
        }
        long up = android.os.SystemClock.uptimeMillis();
        if (!carrier.equals(navPkg) || up - navAt > 9000) {
            navPkg = carrier;
            navCount = 0;
        }
        if (navCount >= 2) {
            return false;
        }
        AccessibilityNodeInfo found = findNav(root, 0, new int[]{0});
        if (found == null) {
            return false;
        }
        AccessibilityNodeInfo click = clickable(found);
        if (click == null) {
            return false;
        }
        boolean clicked = click.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        if (!clicked) {
            return false;
        }
        navCount++;
        navAt = up;
        handler.removeCallbacks(read);
        retryPending = false;
        nextRetry = 0;
        handler.postDelayed(read, 950);
        return true;
    }

    private AccessibilityNodeInfo findNav(AccessibilityNodeInfo node, int depth, int[] counter) {
        if (node == null || depth > 24 || counter[0] >= 450) {
            return null;
        }
        counter[0]++;
        if (node.isVisibleToUser()) {
            String t = navLabel(node);
            if (t.length() > 0 && t.length() <= 14 && matchNav(t)) {
                return node;
            }
        }
        int n = node.getChildCount();
        for (int i = 0; i < n && counter[0] < 450; i++) {
            try {
                AccessibilityNodeInfo c = node.getChild(i);
                if (c != null) {
                    AccessibilityNodeInfo r = findNav(c, depth + 1, counter);
                    if (r != null) {
                        return r;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String navLabel(AccessibilityNodeInfo node) {
        CharSequence t = node.getText();
        if (t == null || t.length() == 0) {
            t = node.getContentDescription();
        }
        return t == null ? "" : t.toString().replace("\n", "").trim();
    }

    private static boolean matchNav(String t) {
        for (String b : NAV_BLOCK) {
            if (t.contains(b)) {
                return false;
            }
        }
        for (String k : NAV_TEXTS) {
            if (t.equals(k) || t.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private static AccessibilityNodeInfo clickable(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 5 && cur != null; i++) {
            if (cur.isClickable()) {
                return cur;
            }
            AccessibilityNodeInfo par;
            try {
                par = cur.getParent();
            } catch (Throwable t) {
                par = null;
            }
            if (par == cur) {
                break;
            }
            cur = par;
        }
        return cur;
    }

    private void retry(String reason) {
        if (nextRetry < RETRY_DELAY_MS.length) {
            retryPending = true;
            handler.postDelayed(read, RETRY_DELAY_MS[nextRetry++]);
            return;
        }
        String carrier = CarrierPageParser.carrierForPackage(requestedPkg == null ? "" : requestedPkg);
        SharedPreferences.Editor ed = CardFetcher.prefs(this).edit();
        ed.putString("a11y_msg", (carrier.isEmpty() ? "" : carrier + "：") + reason);
        ed.apply();
    }

    private AccessibilityNodeInfo foregroundRoot() {
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows == null) {
            return null;
        }
        AccessibilityWindowInfo target = null;
        for (AccessibilityWindowInfo w : windows) {
            if (w == null) {
                continue;
            }
            if (w.isActive()) {
                target = w;
                break;
            }
            if (target == null && w.isFocused()) {
                target = w;
            }
        }
        AccessibilityNodeInfo root = null;
        if (target != null && target.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
            try {
                root = Build.VERSION.SDK_INT >= 33 ? target.getRoot(0) : target.getRoot();
            } catch (Throwable ignored) {
            }
        }
        for (AccessibilityWindowInfo w : windows) {
            recycleWindow(w);
        }
        return root;
    }

    private void collect(AccessibilityNodeInfo node, List<String> texts, int depth, int[] counter) {
        if (node == null || depth > MAX_DEPTH || counter[0] >= MAX_NODES || texts.size() >= MAX_TEXT_ITEMS) {
            return;
        }
        counter[0]++;
        if (node.isVisibleToUser()) {
            add(texts, node.getText());
            add(texts, node.getContentDescription());
        }
        int n = node.getChildCount();
        for (int i = 0; i < n && counter[0] < MAX_NODES && texts.size() < MAX_TEXT_ITEMS; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                if (child != null) {
                    collect(child, texts, depth + 1, counter);
                }
            } catch (Throwable ignored) {
            } finally {
                recycle(child);
            }
        }
    }

    private static void add(List<String> texts, CharSequence v) {
        if (v != null && v.length() > 0) {
            texts.add(v.toString());
        }
    }

    @SuppressWarnings("deprecation")
    private static void recycle(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < 33) {
            try {
                node.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void recycleWindow(AccessibilityWindowInfo w) {
        if (w != null && Build.VERSION.SDK_INT < 33) {
            try {
                w.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    private void markStopped(String msg) {
        handler.removeCallbacks(read);
        requestedPkg = null;
        retryPending = false;
        nextRetry = 0;
        try {
            SharedPreferences.Editor ed = CardFetcher.prefs(this).edit();
            ed.putBoolean("a11y_connected", false);
            ed.putString("a11y_msg", msg);
            ed.apply();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
        markStopped("读取服务被中断");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        markStopped("读取服务已关闭（可在面板点「重试读取服务」重新开启）");
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(read);
        super.onDestroy();
    }
}
