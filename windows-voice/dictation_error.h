#pragma once

#include <charconv>
#include <cstdint>
#include <optional>
#include <stdexcept>
#include <string>
#include <string_view>

namespace jizhu::voice {

enum class ErrorCode {
    permission_denied,
    microphone_unavailable,
    audio_read_failed,
    model_load_failed,
    storage_failed,
    config_invalid,
    worker_launch_failed,
    empty_speech,
    decoding_failed,
    unknown
};

class VoiceError : public std::runtime_error {
public:
    VoiceError(ErrorCode code, const std::string& message)
        : std::runtime_error(message), code_(code) {}
    VoiceError(ErrorCode code, const char* message)
        : std::runtime_error(message), code_(code) {}

    ErrorCode code() const noexcept { return code_; }

private:
    ErrorCode code_;
};

constexpr std::string_view errorCodeName(ErrorCode code) noexcept {
    switch (code) {
        case ErrorCode::permission_denied: return "permission_denied";
        case ErrorCode::microphone_unavailable: return "microphone_unavailable";
        case ErrorCode::audio_read_failed: return "audio_read_failed";
        case ErrorCode::model_load_failed: return "model_load_failed";
        case ErrorCode::storage_failed: return "storage_failed";
        case ErrorCode::config_invalid: return "config_invalid";
        case ErrorCode::worker_launch_failed: return "worker_launch_failed";
        case ErrorCode::empty_speech: return "empty_speech";
        case ErrorCode::decoding_failed: return "decoding_failed";
        case ErrorCode::unknown: return "unknown";
    }
    return "unknown";
}

constexpr std::optional<ErrorCode> parseErrorCode(std::string_view token) noexcept {
    if (token == "permission_denied") return ErrorCode::permission_denied;
    if (token == "microphone_unavailable") return ErrorCode::microphone_unavailable;
    if (token == "audio_read_failed") return ErrorCode::audio_read_failed;
    if (token == "model_load_failed") return ErrorCode::model_load_failed;
    if (token == "storage_failed") return ErrorCode::storage_failed;
    if (token == "config_invalid") return ErrorCode::config_invalid;
    if (token == "worker_launch_failed") return ErrorCode::worker_launch_failed;
    if (token == "empty_speech") return ErrorCode::empty_speech;
    if (token == "decoding_failed") return ErrorCode::decoding_failed;
    if (token == "unknown") return ErrorCode::unknown;
    return std::nullopt;
}

constexpr const wchar_t* errorMessage(ErrorCode code) noexcept {
    switch (code) {
        case ErrorCode::permission_denied:
            return L"未获得麦克风权限，请在系统隐私设置中开启";
        case ErrorCode::microphone_unavailable:
            return L"麦克风不可用或正被其他应用占用";
        case ErrorCode::audio_read_failed:
            return L"录音读取中断，请重试";
        case ErrorCode::model_load_failed:
            return L"离线语音模型加载失败，请检查模型文件";
        case ErrorCode::storage_failed:
            return L"本地存储读写失败，请检查磁盘空间和权限";
        case ErrorCode::config_invalid:
            return L"语音同步设置无效，请检查服务地址和令牌";
        case ErrorCode::worker_launch_failed:
            return L"离线听写服务启动失败，请重试";
        case ErrorCode::empty_speech:
            return L"没有听清，请重新听写";
        case ErrorCode::decoding_failed:
            return L"语音识别出错，请重试";
        case ErrorCode::unknown:
            return L"听写失败，请重试";
    }
    return L"听写失败，请重试";
}

enum class ErrorAction {
    dismiss,
    retry,
    open_privacy_settings,
};

constexpr const wchar_t* kMicrophonePrivacySettingsUri = L"ms-settings:privacy-microphone";

constexpr ErrorAction errorActionFor(ErrorCode code, bool retryable = true) noexcept {
    if (!retryable) return ErrorAction::dismiss;
    if (code == ErrorCode::permission_denied) return ErrorAction::open_privacy_settings;
    return ErrorAction::retry;
}

constexpr const wchar_t* errorHint(ErrorAction action) noexcept {
    switch (action) {
        case ErrorAction::retry:
            return L"Enter 重试    Esc 关闭";
        case ErrorAction::open_privacy_settings:
            return L"Enter 打开隐私设置    Esc 关闭";
        case ErrorAction::dismiss:
            return L"Esc 关闭";
    }
    return L"Esc 关闭";
}

constexpr const wchar_t* errorHint(bool retryable) noexcept {
    return errorHint(retryable ? ErrorAction::retry : ErrorAction::dismiss);
}

struct WorkerReply {
    std::string_view verb;
    uint64_t id = 0;
    std::string_view payload;
    bool fatal = false;
    ErrorCode error = ErrorCode::unknown;
};

inline bool parseSessionId(std::string_view token, uint64_t& out) noexcept {
    if (token.empty()) return false;
    uint64_t value = 0;
    const auto* begin = token.data();
    const auto* end = begin + token.size();
    auto [ptr, ec] = std::from_chars(begin, end, value);
    if (ec != std::errc{} || ptr != end || value == 0) return false;
    out = value;
    return true;
}

inline bool parseWorkerReply(std::string_view line, WorkerReply& out) noexcept {
    if (line.starts_with("jizhu-windows-voice:")) {
        out = {line, 0, {}, true, ErrorCode::unknown};
        return true;
    }
    if (line.starts_with("fatal ")) {
        const auto rest = line.substr(6);
        const auto sp = rest.find(' ');
        const auto token = sp == std::string_view::npos ? rest : rest.substr(0, sp);
        if (const auto parsed = parseErrorCode(token)) {
            const auto detail = sp == std::string_view::npos ? std::string_view{} : rest.substr(sp + 1);
            out = {"fatal", 0, detail, true, *parsed};
        } else {
            out = {"fatal", 0, rest, true, ErrorCode::unknown};
        }
        return true;
    }
    const auto sp1 = line.find(' ');
    if (sp1 == std::string_view::npos) return false;
    const auto verb = line.substr(0, sp1);
    const auto rest = line.substr(sp1 + 1);
    const auto sp2 = rest.find(' ');
    const auto idToken = sp2 == std::string_view::npos ? rest : rest.substr(0, sp2);
    uint64_t id = 0;
    if (!parseSessionId(idToken, id)) return false;
    auto payload = sp2 == std::string_view::npos ? std::string_view{} : rest.substr(sp2 + 1);
    ErrorCode error = ErrorCode::unknown;
    if (verb == "error") {
        const auto sp3 = payload.find(' ');
        const auto codeToken = sp3 == std::string_view::npos ? payload : payload.substr(0, sp3);
        if (const auto parsed = parseErrorCode(codeToken)) {
            error = *parsed;
            payload = sp3 == std::string_view::npos ? std::string_view{} : payload.substr(sp3 + 1);
        } else if (payload.find("empty recognition result") != std::string_view::npos) {
            error = ErrorCode::empty_speech;
        }
    }
    out = {verb, id, payload, false, error};
    return true;
}

}  // namespace jizhu::voice
