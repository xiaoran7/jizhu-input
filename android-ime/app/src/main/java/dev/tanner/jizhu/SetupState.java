package dev.tanner.jizhu;

import java.net.URI;
import java.util.Locale;

final class SetupState {
    private SetupState() {}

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
        private int generation;
        private boolean verifying;

        int begin() {
            verifying = true;
            return ++generation;
        }

        void cancel() {
            generation++;
            verifying = false;
        }

        boolean finish(int completedGeneration) {
            if (completedGeneration != generation) return false;
            verifying = false;
            return true;
        }

        boolean isVerifying() {
            return verifying;
        }

        String saveButtonLabel() {
            return verifying ? "正在验证…" : "保存设置";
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
}
