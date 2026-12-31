package dev.tanner.jizhu;

import java.net.URI;
import java.util.Locale;

final class SetupState {
    private SetupState() {}

    static final class DeviceIdentity {
        private DeviceIdentity() {}

        static String shortSuffix(String deviceId) {
            if (deviceId == null) return "";
            String trimmed = deviceId.trim();
            if (trimmed.isEmpty()) return "";
            String cleaned = trimmed.replaceFirst("(?i)^(windows|android)-", "")
                    .replace("{", "")
                    .replace("}", "");
            if (cleaned.length() <= 6) return cleaned;
            return cleaned.substring(cleaned.length() - 6);
        }

        static String badgeLabel(String deviceId) {
            String suffix = shortSuffix(deviceId);
            return suffix.isEmpty() ? "Android" : "Android · " + suffix;
        }
    }

    static final class MicPermission {
        enum Mode {
            GRANTED,
            NEEDS_REQUEST,
            RATIONALE_NEEDED,
            PERMANENTLY_DENIED
        }

        private MicPermission() {}

        static Mode evaluate(boolean granted, boolean hasRequested, boolean showRationale) {
            if (granted) return Mode.GRANTED;
            if (showRationale) return Mode.RATIONALE_NEEDED;
            return hasRequested ? Mode.PERMANENTLY_DENIED : Mode.NEEDS_REQUEST;
        }

        static Mode onPermissionResult(boolean granted, boolean showRationale) {
            if (granted) return Mode.GRANTED;
            return showRationale ? Mode.RATIONALE_NEEDED : Mode.PERMANENTLY_DENIED;
        }

        static boolean nextHasRequested(boolean granted, boolean currentHasRequested) {
            return !granted && currentHasRequested;
        }
    }

    static final class BackGuard {
        enum Action { NONE, REGISTER, UNREGISTER }
        enum BackHandling { EXIT, PROMPT_DIRTY }

        private boolean registered;
        private boolean destroyed;

        Action onDirtyChanged(boolean dirty) {
            if (destroyed) return Action.NONE;
            if (dirty && !registered) {
                registered = true;
                return Action.REGISTER;
            }
            if (!dirty && registered) {
                registered = false;
                return Action.UNREGISTER;
            }
            return Action.NONE;
        }

        Action onDestroy() {
            destroyed = true;
            if (registered) {
                registered = false;
                return Action.UNREGISTER;
            }
            return Action.NONE;
        }

        boolean isRegistered() {
            return registered;
        }

        static BackHandling onBackRequested(boolean dirty) {
            return dirty ? BackHandling.PROMPT_DIRTY : BackHandling.EXIT;
        }
    }

    static final class SaveVerification {
        enum FeedbackTone { NONE, MUTED, SUCCESS, WARN, ERROR }

        private int generation;
        private boolean verifying;
        private String feedbackText = "";
        private FeedbackTone feedbackTone = FeedbackTone.NONE;

        int begin() {
            verifying = true;
            feedbackText = "已保存，正在验证服务连接与令牌…";
            feedbackTone = FeedbackTone.MUTED;
            return ++generation;
        }

        void showSavedDisabled() {
            generation++;
            verifying = false;
            feedbackText = "已保存（同步已关闭）";
            feedbackTone = FeedbackTone.MUTED;
        }

        void cancel() {
            generation++;
            verifying = false;
            feedbackText = "";
            feedbackTone = FeedbackTone.NONE;
        }

        boolean finish(int completedGeneration, JizhuEventReporter.VerificationResult result) {
            if (completedGeneration != generation) return false;
            verifying = false;
            if (result == null) {
                feedbackText = "";
                feedbackTone = FeedbackTone.NONE;
                return true;
            }
            switch (result.state()) {
                case VERIFIED -> {
                    feedbackText = "已保存，连接与令牌验证通过";
                    feedbackTone = FeedbackTone.SUCCESS;
                }
                case AUTH_ERROR -> {
                    feedbackText = "已保存，但认证失败（HTTP " + result.httpCode() + "），请检查访问令牌";
                    feedbackTone = FeedbackTone.ERROR;
                }
                case REQUEST_ERROR -> {
                    feedbackText = result.httpCode() == 200
                            ? "已保存，但该地址返回的不是机杼服务响应（HTTP 200），请检查服务地址"
                            : "已保存，但服务返回异常（HTTP " + result.httpCode() + "），请检查服务地址";
                    feedbackTone = FeedbackTone.ERROR;
                }
                case UNREACHABLE -> {
                    feedbackText = result.httpCode() > 0
                            ? "已离线保存，服务端暂时不可用（HTTP " + result.httpCode() + "），稍后将自动重试"
                            : "已离线保存，暂时无法连接服务，恢复网络后将自动重试";
                    feedbackTone = FeedbackTone.WARN;
                }
            }
            return true;
        }

        boolean isVerifying() {
            return verifying;
        }

        String saveButtonLabel() {
            return verifying ? "正在验证…" : "保存设置";
        }

        boolean hasFeedback() {
            return !feedbackText.isEmpty() && feedbackTone != FeedbackTone.NONE;
        }

        String feedbackText() {
            return feedbackText;
        }

        FeedbackTone feedbackTone() {
            return feedbackTone;
        }
    }

    static final class SyncForm {
        private JizhuEventReporter.Settings saved;
        private boolean tokenPreloaded;
        private boolean tokenClearedNotice;
        private boolean tokenVisible;

        SyncForm(JizhuEventReporter.Settings saved) {
            onSaved(saved);
        }

        void onSaved(JizhuEventReporter.Settings updated) {
            this.saved = updated;
            this.tokenPreloaded = !updated.token().isEmpty();
            this.tokenClearedNotice = false;
            this.tokenVisible = false;
        }

        boolean isTokenPreloaded() {
            return tokenPreloaded;
        }

        boolean isTokenClearedNoticeVisible() {
            return tokenClearedNotice;
        }

        boolean isTokenVisible() {
            return tokenVisible;
        }

        boolean toggleTokenVisibility() {
            tokenVisible = !tokenVisible;
            return tokenVisible;
        }

        boolean setTokenVisible(boolean visible) {
            boolean changed = tokenVisible != visible;
            tokenVisible = visible;
            return changed;
        }

        boolean resetTokenVisibility() {
            return setTokenVisible(false);
        }

        String tokenVisibilityButtonLabel() {
            return tokenVisible ? "隐藏" : "显示";
        }

        String tokenVisibilityContentDescription() {
            return tokenVisible ? "隐藏访问令牌" : "显示访问令牌";
        }

        void onTokenUserEdited() {
            tokenPreloaded = false;
            tokenClearedNotice = false;
        }

        boolean shouldClearTokenOnAddressChange(String newAddress) {
            if (!tokenPreloaded || saved.address().isEmpty()) return false;
            String savedOrigin = normalizedOrigin(saved.address());
            if (savedOrigin == null || savedOrigin.isEmpty()) return false;
            String currentOrigin = normalizedOrigin(newAddress);
            if (currentOrigin == null) return false;
            if (!currentOrigin.equals(savedOrigin)) {
                tokenPreloaded = false;
                tokenClearedNotice = true;
                return true;
            }
            return false;
        }

        boolean isDirty(String address, String token, boolean enabled, boolean voice, boolean english, boolean dream) {
            String trimmedAddress = address == null ? "" : address.trim();
            String trimmedToken = token == null ? "" : token.trim();
            return enabled != saved.enabled()
                    || voice != saved.voice()
                    || english != saved.english()
                    || dream != saved.dream()
                    || !trimmedAddress.equals(saved.address())
                    || !trimmedToken.equals(saved.token());
        }

        static String normalizedOrigin(String rawUrl) {
            if (rawUrl == null) return "";
            String value = rawUrl.trim();
            if (value.isEmpty()) return "";
            final URI uri;
            try {
                uri = URI.create(value);
            } catch (IllegalArgumentException error) {
                return null;
            }
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) return null;
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"https".equals(lowerScheme) && !"http".equals(lowerScheme)) return null;
            int port = uri.getPort();
            if (port == 0 || port > 65535) return null;
            int effectivePort = port > 0 ? port : ("https".equals(lowerScheme) ? 443 : 80);
            return lowerScheme + "://" + host.toLowerCase(Locale.ROOT) + ":" + effectivePort;
        }
    }

    static final class RimeEngineStatus {
        enum Tone {
            IDLE,
            LOADING,
            READY,
            ERROR
        }

        record Presentation(Tone tone, String summary, String detail, String buttonLabel, boolean buttonEnabled) {}

        private RimeEngineStatus() {}

        static Presentation present(Rime.Status status) {
            if (status == null) {
                return new Presentation(Tone.IDLE, "拼音词库尚未初始化", "", "修复词库 / 重新部署", true);
            }
            if (status.loading()) {
                return new Presentation(Tone.LOADING, "正在部署拼音词库…", "", "正在部署…", false);
            }
            if (status.ready()) {
                String version = status.version();
                String summary = (version == null || version.isBlank())
                        ? "拼音词库正常"
                        : "拼音词库正常（Rime " + version + "）";
                return new Presentation(Tone.READY, summary, "", "修复词库 / 重新部署", true);
            }
            if (status.hasError()) {
                String summary = RimeErrorPrompt.of(status.error()).message();
                return new Presentation(Tone.ERROR, summary, status.detail(), "修复词库 / 重新部署", true);
            }
            return new Presentation(Tone.IDLE, "拼音词库尚未初始化", "", "修复词库 / 重新部署", true);
        }
    }
}
