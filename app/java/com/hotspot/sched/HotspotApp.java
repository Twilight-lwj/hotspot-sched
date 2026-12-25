package com.hotspot.sched;

import android.app.Application;

/**
 * 进程入口：在任何网络/DNS 解析之前关闭 Android libcore 的 DNS 负缓存。
 * libcore 仅在 InetAddress 类初始化时读取 System 属性（不是 Security 属性），
 * 且默认负缓存 10 秒——放在这里设置，失败后的重试才会真正重新解析。
 */
public class HotspotApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        try {
            System.setProperty("networkaddress.cache.negative.ttl", "0");
        } catch (Throwable ignored) {
        }
        // 旧版两套定时配置迁移为统一任务，并（在后台线程）恢复闹钟，避免主线程跑 su
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CardFetcher.migrateTaskConfig(HotspotApp.this);
                    TaskScheduler.reschedule(HotspotApp.this);
                } catch (Throwable ignored) {
                }
            }
        }).start();
    }
}
