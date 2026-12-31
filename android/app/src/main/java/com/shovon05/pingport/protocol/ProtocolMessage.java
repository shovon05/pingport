package com.shovon05.pingport.protocol;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Plaintext JSON message with strict zero-dependency encoding and parsing.
 * Supports DND state/ack (exact 4-field format) and rich Android -> Mac notification mirroring
 * (adapted from vmd1/gossip, Apache-2.0).
 */
public final class ProtocolMessage {
    public static final int MAX_ACTIONS = 3;
    public static final int MAX_SMART_REPLIES = 3;
    public static final int MAX_ACTIVE_IDS = 200;
    public static final int MAX_MEDIA_BASE64_LENGTH = 32_768;

    public enum MessageType {
        STATE("state"),
        ACK("ack"),
        NOTIFICATION_POSTED("notificationPosted"),
        NOTIFICATION_REMOVED("notificationRemoved"),
        NOTIFICATION_REPLY("notificationReply"),
        NOTIFICATION_ACTION("notificationAction"),
        NOTIFICATION_CALL_CONTROL("notificationCallControl"),
        NOTIFICATION_DISMISS("notificationDismiss"),
        NOTIFICATION_ACTIVE("notificationActive"),
        DEVICE_INFO("deviceInfo");

        private final String wireValue;

        MessageType(String wireValue) {
            this.wireValue = wireValue;
        }

        public String getWireValue() {
            return wireValue;
        }

        public static MessageType fromWireValue(String value) throws ProtocolException {
            for (MessageType candidate : values()) {
                if (candidate.wireValue.equals(value)) {
                    return candidate;
                }
            }
            throw new ProtocolException("Unsupported message type: " + value);
        }
    }

    public static final class NotificationActionInfo {
        public final int index;
        public final String title;

        public NotificationActionInfo(int index, String title) {
            this.index = index;
            this.title = title == null ? "" : title;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof NotificationActionInfo)) return false;
            NotificationActionInfo that = (NotificationActionInfo) other;
            return index == that.index && Objects.equals(title, that.title);
        }

        @Override
        public int hashCode() {
            return Objects.hash(index, title);
        }
    }

    public static final class NotificationLiveInfo {
        public final String kind; // "progress", "timer", or "call"
        public final Integer progress;
        public final Integer max;
        public final Boolean indeterminate;
        public final Long chronometerBase;

        public NotificationLiveInfo(
                String kind, Integer progress, Integer max, Boolean indeterminate, Long chronometerBase) {
            this.kind = kind;
            this.progress = progress;
            this.max = max;
            this.indeterminate = indeterminate;
            this.chronometerBase = chronometerBase;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof NotificationLiveInfo)) return false;
            NotificationLiveInfo that = (NotificationLiveInfo) other;
            return Objects.equals(kind, that.kind)
                    && Objects.equals(progress, that.progress)
                    && Objects.equals(max, that.max)
                    && Objects.equals(indeterminate, that.indeterminate)
                    && Objects.equals(chronometerBase, that.chronometerBase);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, progress, max, indeterminate, chronometerBase);
        }
    }

    private final MessageType type;
    private final boolean isDndOn;
    private final long stateVersion;
    private final long messageCounter;

    private final String notificationId;
    private final String appName;
    private final String title;
    private final String text;
    private final Boolean hasReplyAction;
    private final String replyText;
    private final String attemptId;
    private final String deviceName;

    private final Long timestamp;
    private final String iconBase64;
    private final String avatarBase64;
    private final String pictureBase64;
    private final List<NotificationActionInfo> actions;
    private final List<String> smartReplies;
    private final NotificationLiveInfo live;
    private final Integer actionIndex;
    private final List<String> activeIds;
    private final String callControl; // "hangup" or "silence" (never answer)

    public ProtocolMessage(MessageType type, boolean isDndOn, long stateVersion, long messageCounter)
            throws ProtocolException {
        if ((type != MessageType.STATE && type != MessageType.ACK)
                || stateVersion < 0
                || messageCounter < 1) {
            throw new ProtocolException("Invalid message field values");
        }
        this.type = type;
        this.isDndOn = isDndOn;
        this.stateVersion = stateVersion;
        this.messageCounter = messageCounter;
        this.notificationId = null;
        this.appName = null;
        this.title = null;
        this.text = null;
        this.hasReplyAction = null;
        this.replyText = null;
        this.attemptId = null;
        this.deviceName = null;
        this.timestamp = null;
        this.iconBase64 = null;
        this.avatarBase64 = null;
        this.pictureBase64 = null;
        this.actions = null;
        this.smartReplies = null;
        this.live = null;
        this.actionIndex = null;
        this.activeIds = null;
        this.callControl = null;
    }

    private ProtocolMessage(
            MessageType type,
            long messageCounter,
            String notificationId,
            String appName,
            String title,
            String text,
            Boolean hasReplyAction,
            String replyText,
            String attemptId,
            String deviceName,
            Long timestamp,
            String iconBase64,
            String avatarBase64,
            String pictureBase64,
            List<NotificationActionInfo> actions,
            List<String> smartReplies,
            NotificationLiveInfo live,
            Integer actionIndex,
            List<String> activeIds) {
        this(type, messageCounter, notificationId, appName, title, text, hasReplyAction,
                replyText, attemptId, deviceName, timestamp, iconBase64, avatarBase64, pictureBase64,
                actions, smartReplies, live, actionIndex, activeIds, null);
    }

    private ProtocolMessage(
            MessageType type,
            long messageCounter,
            String notificationId,
            String appName,
            String title,
            String text,
            Boolean hasReplyAction,
            String replyText,
            String attemptId,
            String deviceName,
            Long timestamp,
            String iconBase64,
            String avatarBase64,
            String pictureBase64,
            List<NotificationActionInfo> actions,
            List<String> smartReplies,
            NotificationLiveInfo live,
            Integer actionIndex,
            List<String> activeIds,
            String callControl) {
        this.type = type;
        this.isDndOn = false;
        this.stateVersion = 0L;
        this.messageCounter = messageCounter;
        this.notificationId = notificationId;
        this.appName = appName;
        this.title = title;
        this.text = text;
        this.hasReplyAction = hasReplyAction;
        this.replyText = replyText;
        this.attemptId = attemptId;
        this.deviceName = deviceName;
        this.timestamp = timestamp;
        this.iconBase64 = iconBase64;
        this.avatarBase64 = avatarBase64;
        this.pictureBase64 = pictureBase64;
        this.actions = actions;
        this.smartReplies = smartReplies;
        this.live = live;
        this.actionIndex = actionIndex;
        this.activeIds = activeIds;
        this.callControl = callControl;
    }

    public static ProtocolMessage deviceInfo(long messageCounter, String deviceName)
            throws ProtocolException {
        String trimmed = deviceName == null ? "" : deviceName.trim();
        if (messageCounter < 1 || trimmed.isEmpty()) {
            throw new ProtocolException("Invalid deviceInfo fields");
        }
        String safe = trimmed.replace("\0", "");
        if (safe.length() > 64) {
            safe = safe.substring(0, 64);
        }
        return new ProtocolMessage(
                MessageType.DEVICE_INFO, messageCounter,
                null, null, null, null, null, null, null, safe,
                null, null, null, null, null, null, null, null, null);
    }

    public static ProtocolMessage notificationPosted(
            long messageCounter,
            String notificationId,
            String appName,
            String title,
            String text,
            boolean hasReplyAction) throws ProtocolException {
        return notificationPosted(
                messageCounter, notificationId, appName, title, text, hasReplyAction,
                null, null, null, null, null, null, null);
    }

    public static ProtocolMessage notificationPosted(
            long messageCounter,
            String notificationId,
            String appName,
            String title,
            String text,
            boolean hasReplyAction,
            Long timestamp,
            String iconBase64,
            String avatarBase64,
            String pictureBase64,
            List<NotificationActionInfo> actions,
            List<String> smartReplies,
            NotificationLiveInfo live) throws ProtocolException {
        if (messageCounter < 1 || notificationId == null || notificationId.isEmpty()) {
            throw new ProtocolException("Invalid notificationPosted fields");
        }
        if (actions != null && actions.size() > MAX_ACTIONS) {
            throw new ProtocolException("Too many notification actions");
        }
        if (smartReplies != null && smartReplies.size() > MAX_SMART_REPLIES) {
            throw new ProtocolException("Too many smart replies");
        }
        if (live != null && !isValidLiveKind(live.kind)) {
            throw new ProtocolException("Invalid live notification kind");
        }
        if ((iconBase64 != null && iconBase64.length() > MAX_MEDIA_BASE64_LENGTH)
                || (avatarBase64 != null && avatarBase64.length() > MAX_MEDIA_BASE64_LENGTH)
                || (pictureBase64 != null && pictureBase64.length() > MAX_MEDIA_BASE64_LENGTH)) {
            throw new ProtocolException("Media attachment exceeds limit");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_POSTED,
                messageCounter,
                notificationId,
                appName == null ? "" : appName,
                title == null ? "" : title,
                text == null ? "" : text,
                hasReplyAction,
                null,
                null,
                null,
                timestamp,
                iconBase64,
                avatarBase64,
                pictureBase64,
                actions == null ? null : Collections.unmodifiableList(new ArrayList<>(actions)),
                smartReplies == null ? null : Collections.unmodifiableList(new ArrayList<>(smartReplies)),
                live,
                null,
                null);
    }

    public static ProtocolMessage notificationRemoved(long messageCounter, String notificationId)
            throws ProtocolException {
        return notificationRemoved(messageCounter, notificationId, null);
    }

    public static ProtocolMessage notificationRemoved(long messageCounter, String notificationId, Long timestamp)
            throws ProtocolException {
        if (messageCounter < 1 || notificationId == null || notificationId.isEmpty()) {
            throw new ProtocolException("Invalid notificationRemoved fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_REMOVED,
                messageCounter, notificationId,
                null, null, null, null, null, null, null,
                timestamp, null, null, null, null, null, null, null, null);
    }

    public static ProtocolMessage notificationReply(
            long messageCounter, String notificationId, String replyText, String attemptId)
            throws ProtocolException {
        if (messageCounter < 1
                || notificationId == null || notificationId.isEmpty()
                || replyText == null || replyText.isEmpty()
                || attemptId == null || attemptId.isEmpty()) {
            throw new ProtocolException("Invalid notificationReply fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_REPLY,
                messageCounter, notificationId,
                null, null, null, null, replyText, attemptId, null,
                null, null, null, null, null, null, null, null, null);
    }

    public static ProtocolMessage notificationAction(
            long messageCounter, String notificationId, int actionIndex, String attemptId)
            throws ProtocolException {
        if (messageCounter < 1
                || notificationId == null || notificationId.isEmpty()
                || actionIndex < 0
                || attemptId == null || attemptId.isEmpty()) {
            throw new ProtocolException("Invalid notificationAction fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_ACTION,
                messageCounter, notificationId,
                null, null, null, null, null, attemptId, null,
                null, null, null, null, null, null, null, actionIndex, null);
    }

    public static ProtocolMessage notificationCallControl(
            long messageCounter, String notificationId, String control, String attemptId)
            throws ProtocolException {
        if (messageCounter < 1
                || notificationId == null || notificationId.isEmpty()
                || (!"hangup".equals(control) && !"silence".equals(control))
                || attemptId == null || attemptId.isEmpty()) {
            throw new ProtocolException("Invalid notificationCallControl fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_CALL_CONTROL,
                messageCounter, notificationId,
                null, null, null, null, null, attemptId, null,
                null, null, null, null, null, null, null, null, null, control);
    }

    public static ProtocolMessage notificationDismiss(long messageCounter, String notificationId)
            throws ProtocolException {
        if (messageCounter < 1 || notificationId == null || notificationId.isEmpty()) {
            throw new ProtocolException("Invalid notificationDismiss fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_DISMISS,
                messageCounter, notificationId,
                null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    public static ProtocolMessage notificationActive(long messageCounter, List<String> ids)
            throws ProtocolException {
        if (messageCounter < 1 || ids == null || ids.size() > MAX_ACTIVE_IDS) {
            throw new ProtocolException("Invalid notificationActive fields");
        }
        return new ProtocolMessage(
                MessageType.NOTIFICATION_ACTIVE,
                messageCounter, null,
                null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                Collections.unmodifiableList(new ArrayList<>(ids)));
    }

    private static boolean isValidLiveKind(String kind) {
        return "progress".equals(kind) || "timer".equals(kind) || "call".equals(kind);
    }

    public MessageType getType() { return type; }
    public boolean isDndOn() { return isDndOn; }
    public long getStateVersion() { return stateVersion; }
    public long getMessageCounter() { return messageCounter; }
    public String getNotificationId() { return notificationId; }
    public String getAppName() { return appName; }
    public String getTitle() { return title; }
    public String getText() { return text; }
    public Boolean getHasReplyAction() { return hasReplyAction; }
    public String getReplyText() { return replyText; }
    public String getAttemptId() { return attemptId; }
    public String getDeviceName() { return deviceName; }
    public Long getTimestamp() { return timestamp; }
    public String getIconBase64() { return iconBase64; }
    public String getAvatarBase64() { return avatarBase64; }
    public String getPictureBase64() { return pictureBase64; }
    public List<NotificationActionInfo> getActions() { return actions; }
    public List<String> getSmartReplies() { return smartReplies; }
    public NotificationLiveInfo getLive() { return live; }
    public Integer getActionIndex() { return actionIndex; }
    public List<String> getActiveIds() { return activeIds; }
    public String getCallControl() { return callControl; }

    public byte[] encodeJson() {
        StringBuilder sb = new StringBuilder();
        switch (type) {
            case STATE:
            case ACK:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"isDndOn\":").append(isDndOn ? "true" : "false")
                        .append(",\"stateVersion\":").append(stateVersion)
                        .append(",\"messageCounter\":").append(messageCounter).append('}');
                break;

            case NOTIFICATION_POSTED:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"notificationId\":").append(quoteJson(notificationId))
                        .append(",\"appName\":").append(quoteJson(appName))
                        .append(",\"title\":").append(quoteJson(title))
                        .append(",\"text\":").append(quoteJson(text))
                        .append(",\"hasReplyAction\":").append(Boolean.TRUE.equals(hasReplyAction) ? "true" : "false");
                if (timestamp != null) {
                    sb.append(",\"timestamp\":").append(timestamp);
                }
                if (iconBase64 != null) {
                    sb.append(",\"iconBase64\":").append(quoteJson(iconBase64));
                }
                if (avatarBase64 != null) {
                    sb.append(",\"avatarBase64\":").append(quoteJson(avatarBase64));
                }
                if (pictureBase64 != null) {
                    sb.append(",\"pictureBase64\":").append(quoteJson(pictureBase64));
                }
                if (actions != null && !actions.isEmpty()) {
                    sb.append(",\"actions\":[");
                    for (int i = 0; i < actions.size(); i++) {
                        if (i > 0) sb.append(',');
                        NotificationActionInfo action = actions.get(i);
                        sb.append("{\"index\":").append(action.index)
                                .append(",\"title\":").append(quoteJson(action.title)).append('}');
                    }
                    sb.append(']');
                }
                if (smartReplies != null && !smartReplies.isEmpty()) {
                    sb.append(",\"smartReplies\":[");
                    for (int i = 0; i < smartReplies.size(); i++) {
                        if (i > 0) sb.append(',');
                        sb.append(quoteJson(smartReplies.get(i)));
                    }
                    sb.append(']');
                }
                if (live != null) {
                    sb.append(",\"live\":{\"kind\":").append(quoteJson(live.kind));
                    if (live.progress != null) sb.append(",\"progress\":").append(live.progress);
                    if (live.max != null) sb.append(",\"max\":").append(live.max);
                    if (live.indeterminate != null) sb.append(",\"indeterminate\":").append(live.indeterminate);
                    if (live.chronometerBase != null) sb.append(",\"chronometerBase\":").append(live.chronometerBase);
                    sb.append('}');
                }
                sb.append('}');
                break;

            case NOTIFICATION_REMOVED:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"notificationId\":").append(quoteJson(notificationId));
                if (timestamp != null) {
                    sb.append(",\"timestamp\":").append(timestamp);
                }
                sb.append('}');
                break;

            case NOTIFICATION_CALL_CONTROL:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"notificationId\":").append(quoteJson(notificationId))
                        .append(",\"control\":").append(quoteJson(callControl))
                        .append(",\"attemptId\":").append(quoteJson(attemptId)).append('}');
                break;

            case NOTIFICATION_DISMISS:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"notificationId\":").append(quoteJson(notificationId)).append("}");
                break;

            case NOTIFICATION_REPLY:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"notificationId\":").append(quoteJson(notificationId))
                        .append(",\"replyText\":").append(quoteJson(replyText))
                        .append(",\"attemptId\":").append(quoteJson(attemptId)).append('}');
                break;

            case NOTIFICATION_ACTION:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"notificationId\":").append(quoteJson(notificationId))
                        .append(",\"actionIndex\":").append(actionIndex == null ? 0 : actionIndex)
                        .append(",\"attemptId\":").append(quoteJson(attemptId)).append('}');
                break;

            case NOTIFICATION_ACTIVE:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"ids\":[");
                if (activeIds != null) {
                    for (int i = 0; i < activeIds.size(); i++) {
                        if (i > 0) sb.append(',');
                        sb.append(quoteJson(activeIds.get(i)));
                    }
                }
                sb.append("]}");
                break;

            case DEVICE_INFO:
                sb.append("{\"type\":\"").append(type.getWireValue())
                        .append("\",\"messageCounter\":").append(messageCounter)
                        .append(",\"deviceName\":").append(quoteJson(deviceName)).append('}');
                break;

            default:
                throw new IllegalStateException("Unhandled type: " + type);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static ProtocolMessage decodeJson(byte[] utf8Bytes) throws ProtocolException {
        if (utf8Bytes == null || utf8Bytes.length == 0) {
            throw new ProtocolException("Empty JSON payload");
        }
        String text = new String(utf8Bytes, StandardCharsets.UTF_8);
        Map<String, Object> fields = new StrictJsonParser(text).parseRootObject();
        Object rawType = fields.get("type");
        if (!(rawType instanceof String)) {
            throw new ProtocolException("Missing or invalid message type");
        }
        MessageType type = MessageType.fromWireValue((String) rawType);

        switch (type) {
            case STATE:
            case ACK: {
                if (fields.size() != 4) {
                    throw new ProtocolException("Expected exactly 4 JSON fields");
                }
                Object rawIsDndOn = fields.get("isDndOn");
                Object rawStateVersion = fields.get("stateVersion");
                Object rawMessageCounter = fields.get("messageCounter");
                if (!(rawIsDndOn instanceof Boolean)
                        || !(rawStateVersion instanceof Long)
                        || !(rawMessageCounter instanceof Long)) {
                    throw new ProtocolException("Invalid JSON field types");
                }
                return new ProtocolMessage(type, (Boolean) rawIsDndOn, (Long) rawStateVersion, (Long) rawMessageCounter);
            }
            case NOTIFICATION_POSTED: {
                Set<String> allowed = new HashSet<>();
                Collections.addAll(allowed,
                        "type", "messageCounter", "notificationId", "appName", "title", "text", "hasReplyAction",
                        "timestamp", "iconBase64", "avatarBase64", "pictureBase64", "actions", "smartReplies", "live");
                if (!allowed.containsAll(fields.keySet())) {
                    throw new ProtocolException("Unexpected field in notificationPosted");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                Object appName = fields.get("appName");
                Object title = fields.get("title");
                Object body = fields.get("text");
                Object hasReply = fields.get("hasReplyAction");
                if (!(counter instanceof Long)
                        || !(id instanceof String)
                        || !(appName instanceof String)
                        || !(title instanceof String)
                        || !(body instanceof String)
                        || !(hasReply instanceof Boolean)) {
                    throw new ProtocolException("Invalid notificationPosted field types");
                }
                Long timestamp = optionalLong(fields, "timestamp");
                String iconBase64 = optionalString(fields, "iconBase64");
                String avatarBase64 = optionalString(fields, "avatarBase64");
                String pictureBase64 = optionalString(fields, "pictureBase64");
                List<NotificationActionInfo> actions = parseActions(fields.get("actions"));
                List<String> smartReplies = parseStringList(fields.get("smartReplies"), MAX_SMART_REPLIES);
                NotificationLiveInfo live = parseLiveInfo(fields.get("live"));
                return notificationPosted(
                        (Long) counter, (String) id, (String) appName, (String) title, (String) body, (Boolean) hasReply,
                        timestamp, iconBase64, avatarBase64, pictureBase64, actions, smartReplies, live);
            }
            case NOTIFICATION_REMOVED: {
                Set<String> allowed = new HashSet<>();
                Collections.addAll(allowed, "type", "messageCounter", "notificationId", "timestamp");
                if (!allowed.containsAll(fields.keySet())) {
                    throw new ProtocolException("Unexpected field in notificationRemoved");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                if (!(counter instanceof Long) || !(id instanceof String)) {
                    throw new ProtocolException("Invalid notificationRemoved field types");
                }
                return notificationRemoved((Long) counter, (String) id, optionalLong(fields, "timestamp"));
            }
            case NOTIFICATION_REPLY: {
                if (fields.size() != 5) {
                    throw new ProtocolException("Expected exactly 5 JSON fields for notificationReply");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                Object replyText = fields.get("replyText");
                Object attemptId = fields.get("attemptId");
                if (!(counter instanceof Long)
                        || !(id instanceof String)
                        || !(replyText instanceof String)
                        || !(attemptId instanceof String)) {
                    throw new ProtocolException("Invalid notificationReply field types");
                }
                return notificationReply((Long) counter, (String) id, (String) replyText, (String) attemptId);
            }
            case NOTIFICATION_ACTION: {
                if (fields.size() != 5) {
                    throw new ProtocolException("Expected exactly 5 JSON fields for notificationAction");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                Object actionIndex = fields.get("actionIndex");
                Object attemptId = fields.get("attemptId");
                if (!(counter instanceof Long)
                        || !(id instanceof String)
                        || !(actionIndex instanceof Long)
                        || (Long) actionIndex < 0L
                        || (Long) actionIndex > Integer.MAX_VALUE
                        || !(attemptId instanceof String)) {
                    throw new ProtocolException("Invalid notificationAction field types");
                }
                return notificationAction((Long) counter, (String) id, ((Long) actionIndex).intValue(), (String) attemptId);
            }
            case NOTIFICATION_CALL_CONTROL: {
                if (fields.size() != 5) {
                    throw new ProtocolException("Expected exactly 5 JSON fields for notificationCallControl");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                Object control = fields.get("control");
                Object attemptId = fields.get("attemptId");
                if (!(counter instanceof Long)
                        || !(id instanceof String)
                        || !(control instanceof String)
                        || !(attemptId instanceof String)) {
                    throw new ProtocolException("Invalid notificationCallControl field types");
                }
                return notificationCallControl((Long) counter, (String) id, (String) control, (String) attemptId);
            }
            case NOTIFICATION_DISMISS: {
                if (fields.size() != 3) {
                    throw new ProtocolException("Expected exactly 3 JSON fields for notificationDismiss");
                }
                Object counter = fields.get("messageCounter");
                Object id = fields.get("notificationId");
                if (!(counter instanceof Long) || !(id instanceof String)) {
                    throw new ProtocolException("Invalid notificationDismiss field types");
                }
                return notificationDismiss((Long) counter, (String) id);
            }
            case NOTIFICATION_ACTIVE: {
                if (fields.size() != 3) {
                    throw new ProtocolException("Expected exactly 3 JSON fields for notificationActive");
                }
                Object counter = fields.get("messageCounter");
                List<String> ids = parseStringList(fields.get("ids"), MAX_ACTIVE_IDS);
                if (!(counter instanceof Long) || ids == null) {
                    throw new ProtocolException("Invalid notificationActive field types");
                }
                return notificationActive((Long) counter, ids);
            }
            case DEVICE_INFO: {
                if (fields.size() != 3) {
                    throw new ProtocolException("Expected exactly 3 JSON fields for deviceInfo");
                }
                Object counter = fields.get("messageCounter");
                Object name = fields.get("deviceName");
                if (!(counter instanceof Long) || !(name instanceof String)) {
                    throw new ProtocolException("Invalid deviceInfo field types");
                }
                return deviceInfo((Long) counter, (String) name);
            }
            default:
                throw new ProtocolException("Unsupported message type");
        }
    }

    private static String optionalString(Map<String, Object> fields, String key) throws ProtocolException {
        if (!fields.containsKey(key)) return null;
        Object val = fields.get(key);
        if (!(val instanceof String)) throw new ProtocolException("Expected string for " + key);
        return (String) val;
    }

    private static Long optionalLong(Map<String, Object> fields, String key) throws ProtocolException {
        if (!fields.containsKey(key)) return null;
        Object val = fields.get(key);
        if (!(val instanceof Long)) throw new ProtocolException("Expected integer for " + key);
        return (Long) val;
    }

    private static List<String> parseStringList(Object raw, int maxCount) throws ProtocolException {
        if (raw == null) return null;
        if (!(raw instanceof List)) throw new ProtocolException("Expected JSON array");
        List<?> list = (List<?>) raw;
        if (list.size() > maxCount) throw new ProtocolException("Array exceeds max length");
        List<String> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String)) throw new ProtocolException("Expected string in array");
            result.add((String) item);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<NotificationActionInfo> parseActions(Object raw) throws ProtocolException {
        if (raw == null) return null;
        if (!(raw instanceof List)) throw new ProtocolException("Expected actions array");
        List<?> list = (List<?>) raw;
        if (list.size() > MAX_ACTIONS) throw new ProtocolException("Too many actions");
        List<NotificationActionInfo> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map)) throw new ProtocolException("Expected action object");
            Map<String, Object> obj = (Map<String, Object>) item;
            if (obj.size() != 2
                    || !(obj.get("index") instanceof Long)
                    || !(obj.get("title") instanceof String)) {
                throw new ProtocolException("Invalid action object");
            }
            long index = (Long) obj.get("index");
            if (index < 0L || index > Integer.MAX_VALUE) {
                throw new ProtocolException("Action index out of range");
            }
            result.add(new NotificationActionInfo((int) index, (String) obj.get("title")));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static NotificationLiveInfo parseLiveInfo(Object raw) throws ProtocolException {
        if (raw == null) return null;
        if (!(raw instanceof Map)) throw new ProtocolException("Expected live object");
        Map<String, Object> obj = (Map<String, Object>) raw;
        Set<String> allowed = new HashSet<>();
        Collections.addAll(allowed, "kind", "progress", "max", "indeterminate", "chronometerBase");
        if (!allowed.containsAll(obj.keySet()) || !(obj.get("kind") instanceof String)) {
            throw new ProtocolException("Invalid live object");
        }
        String kind = (String) obj.get("kind");
        if (!isValidLiveKind(kind)) throw new ProtocolException("Invalid live kind");
        Long progress = optionalLong(obj, "progress");
        Long max = optionalLong(obj, "max");
        Boolean indeterminate = null;
        if (obj.containsKey("indeterminate")) {
            Object rawInd = obj.get("indeterminate");
            if (!(rawInd instanceof Boolean)) throw new ProtocolException("Expected boolean for indeterminate");
            indeterminate = (Boolean) rawInd;
        }
        Long chronometerBase = optionalLong(obj, "chronometerBase");
        return new NotificationLiveInfo(
                kind,
                progress == null ? null : progress.intValue(),
                max == null ? null : max.intValue(),
                indeterminate,
                chronometerBase);
    }

    private static String quoteJson(String value) {
        String safe = value == null ? "" : value;
        StringBuilder builder = new StringBuilder(safe.length() + 2);
        builder.append('"');
        for (int i = 0; i < safe.length(); i++) {
            char character = safe.charAt(i);
            switch (character) {
                case '"': builder.append("\\\""); break;
                case '\\': builder.append("\\\\"); break;
                case '\b': builder.append("\\b"); break;
                case '\f': builder.append("\\f"); break;
                case '\n': builder.append("\\n"); break;
                case '\r': builder.append("\\r"); break;
                case '\t': builder.append("\\t"); break;
                default:
                    if (character < 0x20) {
                        builder.append(String.format("\\u%04x", (int) character));
                    } else {
                        builder.append(character);
                    }
            }
        }
        builder.append('"');
        return builder.toString();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ProtocolMessage)) return false;
        ProtocolMessage that = (ProtocolMessage) other;
        return isDndOn == that.isDndOn
                && stateVersion == that.stateVersion
                && messageCounter == that.messageCounter
                && type == that.type
                && Objects.equals(notificationId, that.notificationId)
                && Objects.equals(appName, that.appName)
                && Objects.equals(title, that.title)
                && Objects.equals(text, that.text)
                && Objects.equals(hasReplyAction, that.hasReplyAction)
                && Objects.equals(replyText, that.replyText)
                && Objects.equals(attemptId, that.attemptId)
                && Objects.equals(deviceName, that.deviceName)
                && Objects.equals(timestamp, that.timestamp)
                && Objects.equals(iconBase64, that.iconBase64)
                && Objects.equals(avatarBase64, that.avatarBase64)
                && Objects.equals(pictureBase64, that.pictureBase64)
                && Objects.equals(actions, that.actions)
                && Objects.equals(smartReplies, that.smartReplies)
                && Objects.equals(live, that.live)
                && Objects.equals(actionIndex, that.actionIndex)
                && Objects.equals(activeIds, that.activeIds)
                && Objects.equals(callControl, that.callControl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                type, isDndOn, stateVersion, messageCounter,
                notificationId, appName, title, text, hasReplyAction, replyText, attemptId, deviceName,
                timestamp, iconBase64, avatarBase64, pictureBase64, actions, smartReplies, live, actionIndex, activeIds, callControl);
    }

    @Override
    public String toString() {
        return new String(encodeJson(), StandardCharsets.UTF_8);
    }

    private static final class StrictJsonParser {
        private static final int MAX_DEPTH = 4;
        private final String input;
        private int position;

        StrictJsonParser(String input) {
            this.input = input;
        }

        Map<String, Object> parseRootObject() throws ProtocolException {
            Map<String, Object> obj = parseObject(0);
            skipWhitespace();
            if (position != input.length()) {
                throw new ProtocolException("Trailing characters after JSON object");
            }
            return obj;
        }

        private Map<String, Object> parseObject(int depth) throws ProtocolException {
            if (depth > MAX_DEPTH) throw new ProtocolException("JSON nesting too deep");
            Map<String, Object> result = new HashMap<>();
            skipWhitespace();
            expectChar('{');
            skipWhitespace();
            if (peekChar() == '}') {
                position++;
                return result;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                if (result.containsKey(key)) {
                    throw new ProtocolException("Duplicate JSON key: " + key);
                }
                skipWhitespace();
                expectChar(':');
                skipWhitespace();
                Object value = parseValue(depth + 1);
                result.put(key, value);
                skipWhitespace();
                char separator = readChar();
                if (separator == '}') break;
                if (separator != ',') {
                    throw new ProtocolException("Expected ',' or '}' in JSON object");
                }
            }
            return result;
        }

        private List<Object> parseArray(int depth) throws ProtocolException {
            if (depth > MAX_DEPTH) throw new ProtocolException("JSON nesting too deep");
            List<Object> result = new ArrayList<>();
            expectChar('[');
            skipWhitespace();
            if (peekChar() == ']') {
                position++;
                return result;
            }
            while (true) {
                skipWhitespace();
                result.add(parseValue(depth + 1));
                skipWhitespace();
                char separator = readChar();
                if (separator == ']') break;
                if (separator != ',') {
                    throw new ProtocolException("Expected ',' or ']' in JSON array");
                }
            }
            return result;
        }

        private Object parseValue(int depth) throws ProtocolException {
            char next = peekChar();
            if (next == '"') return parseString();
            if (next == '{') return parseObject(depth);
            if (next == '[') return parseArray(depth);
            if (next == 't') { expectLiteral("true"); return Boolean.TRUE; }
            if (next == 'f') { expectLiteral("false"); return Boolean.FALSE; }
            if (next == '-' || (next >= '0' && next <= '9')) return parseStrictLong();
            throw new ProtocolException("Unsupported JSON value token");
        }

        private String parseString() throws ProtocolException {
            expectChar('"');
            StringBuilder builder = new StringBuilder();
            while (position < input.length()) {
                char character = input.charAt(position++);
                if (character == '"') return builder.toString();
                if (character == '\\') {
                    if (position >= input.length()) {
                        throw new ProtocolException("Unterminated escape sequence");
                    }
                    char escaped = input.charAt(position++);
                    switch (escaped) {
                        case '"': builder.append('"'); break;
                        case '\\': builder.append('\\'); break;
                        case '/': builder.append('/'); break;
                        case 'b': builder.append('\b'); break;
                        case 'f': builder.append('\f'); break;
                        case 'n': builder.append('\n'); break;
                        case 'r': builder.append('\r'); break;
                        case 't': builder.append('\t'); break;
                        case 'u':
                            if (position + 4 > input.length()) {
                                throw new ProtocolException("Truncated unicode escape");
                            }
                            String hex = input.substring(position, position + 4);
                            try {
                                builder.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException exception) {
                                throw new ProtocolException("Invalid unicode escape", exception);
                            }
                            position += 4;
                            break;
                        default:
                            throw new ProtocolException("Invalid escape character");
                    }
                } else if (character < 0x20) {
                    throw new ProtocolException("Unescaped control character in JSON string");
                } else {
                    builder.append(character);
                }
            }
            throw new ProtocolException("Unterminated JSON string");
        }

        private Long parseStrictLong() throws ProtocolException {
            int start = position;
            if (peekChar() == '-') position++;
            if (position >= input.length() || !isDigit(input.charAt(position))) {
                throw new ProtocolException("Invalid JSON integer");
            }
            if (input.charAt(position) == '0') {
                position++;
                if (position < input.length() && isDigit(input.charAt(position))) {
                    throw new ProtocolException("Leading zero not allowed in JSON integer");
                }
            } else {
                while (position < input.length() && isDigit(input.charAt(position))) position++;
            }
            if (position < input.length()) {
                char trailing = input.charAt(position);
                if (trailing == '.' || trailing == 'e' || trailing == 'E') {
                    throw new ProtocolException("Floating-point numbers are not allowed");
                }
            }
            try {
                return Long.parseLong(input.substring(start, position));
            } catch (NumberFormatException exception) {
                throw new ProtocolException("JSON integer out of range", exception);
            }
        }

        private void expectLiteral(String literal) throws ProtocolException {
            if (!input.startsWith(literal, position)) {
                throw new ProtocolException("Expected literal " + literal);
            }
            position += literal.length();
        }

        private void expectChar(char expected) throws ProtocolException {
            char actual = readChar();
            if (actual != expected) {
                throw new ProtocolException("Expected '" + expected + "'");
            }
        }

        private char readChar() throws ProtocolException {
            if (position >= input.length()) throw new ProtocolException("Unexpected end of JSON input");
            return input.charAt(position++);
        }

        private char peekChar() throws ProtocolException {
            if (position >= input.length()) throw new ProtocolException("Unexpected end of JSON input");
            return input.charAt(position);
        }

        private void skipWhitespace() {
            while (position < input.length()) {
                char c = input.charAt(position);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') position++;
                else break;
            }
        }

        private boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
