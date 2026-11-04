package com.yuanyuan.notification.infrastructure;

import java.time.LocalDateTime;

/** notification_preference 一行。 */
public class PreferenceRow {
    public String recipientType;
    public Long recipientId;
    public String category;
    public String channel;
    public Boolean optedIn;
    public String consentSource;
    public String consentTextVersion;
    public LocalDateTime updatedAt;
}
