package dev.tanner.jizhu;

final class RimeErrorPrompt {
    enum Action {
        RETRY,
        REPAIR,
        OPEN_SETTINGS
    }

    enum ToolbarAction {
        SWITCH_LANGUAGE,
        SHOW_RECOVERY,
        NO_OP
    }

    record Prompt(Rime.ErrorCategory category, String message, Action primaryAction, String primaryLabel) {}

    record ActiveStripState(String hint, Prompt recoveryPrompt) {
        boolean showRecoveryChoices() {
            return recoveryPrompt != null;
        }
    }

    private RimeErrorPrompt() {}

    static Prompt of(Rime.ErrorCategory category) {
        Rime.ErrorCategory effective = category == null ? Rime.ErrorCategory.NONE : category;
        return switch (effective) {
            case NATIVE_LIBRARY_LOAD -> new Prompt(
                    effective, "输入引擎加载失败，请打开设置检查", Action.OPEN_SETTINGS, "打开设置");
            case ASSET_COPY -> new Prompt(
                    effective, "词库文件准备失败，请尝试修复词库", Action.REPAIR, "修复词库");
            case STORAGE_IO -> new Prompt(
                    effective, "设备存储异常，词库暂不可用", Action.RETRY, "重试");
            case SCHEMA_DEPLOY -> new Prompt(
                    effective, "拼音词库部署失败，可重试或修复", Action.REPAIR, "修复词库");
            case SESSION_BLOCKED -> new Prompt(
                    effective, "拼音词库暂时异常，请重试或修复", Action.RETRY, "重试");
            case NONE -> new Prompt(
                    effective, "拼音词库暂不可用，请重试", Action.RETRY, "重试");
        };
    }

    static Prompt ofStatus(Rime.Status status, boolean rimeBlocked) {
        Rime.ErrorCategory category = status == null ? null : status.error();
        if (rimeBlocked && (category == null || category == Rime.ErrorCategory.NONE)) {
            category = Rime.ErrorCategory.SESSION_BLOCKED;
        }
        return of(category);
    }

    static ActiveStripState resolveActiveStrip(String stateHint, String engineVersion, boolean loading,
                                               boolean rimeBlocked, Rime.Status rimeStatus,
                                               boolean recoveryDismissed) {
        boolean rimeFailed = !loading && (engineVersion == null || rimeBlocked);
        if (rimeFailed) {
            Prompt prompt = ofStatus(rimeStatus, rimeBlocked);
            return new ActiveStripState(prompt.message(), recoveryDismissed ? null : prompt);
        }
        if (loading) {
            return new ActiveStripState("加载中，空格直输", null);
        }
        return new ActiveStripState(stateHint, null);
    }

    static ToolbarAction resolveToolbarClick(boolean directOnly, boolean engineReady, boolean loading,
                                             boolean rimeBlocked) {
        if (directOnly || loading) return ToolbarAction.NO_OP;
        if (!engineReady || rimeBlocked) return ToolbarAction.SHOW_RECOVERY;
        return ToolbarAction.SWITCH_LANGUAGE;
    }

    static boolean shouldShowStandalonePrompt(boolean directOnly, boolean promptVisible, boolean loading,
                                              boolean engineReady, boolean rimeBlocked) {
        if (directOnly) return false;
        return promptVisible && !loading && (!engineReady || rimeBlocked);
    }
}
