package com.gaeul.allin;

/**
 * 宿主（Next）进程内桥（1.5.5）：余额胶囊读 All-in 积分需调管理接口
 * /api/config 与 /api/providers/billing，管理凭证只在本进程内传递，
 * 不落日志、不出设备。网关未启动时返回空串，调用方按读取失败处理。
 */
public final class AllInHostBridge {
    private AllInHostBridge() {}

    public static String managementCredential() {
        try {
            String credential = GatewayManagementCredential.get();
            return credential == null ? "" : credential;
        } catch (Throwable ignored) {
            return "";
        }
    }
}
