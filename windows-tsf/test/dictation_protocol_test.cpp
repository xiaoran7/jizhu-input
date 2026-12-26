#include "../../windows-voice/dictation_error.h"

#include <cassert>
#include <iostream>
#include <set>
#include <string>
#include <string_view>

using jizhu::voice::ErrorAction;
using jizhu::voice::ErrorCode;
using jizhu::voice::VoiceError;
using jizhu::voice::WorkerReply;
using jizhu::voice::errorActionFor;
using jizhu::voice::errorCodeName;
using jizhu::voice::errorHint;
using jizhu::voice::errorMessage;
using jizhu::voice::kMicrophonePrivacySettingsUri;
using jizhu::voice::parseErrorCode;
using jizhu::voice::parseWorkerReply;

namespace {

void testRoundTripErrorCodesAndDistinctPlainMessages() {
    const ErrorCode all[] = {
        ErrorCode::permission_denied,
        ErrorCode::microphone_unavailable,
        ErrorCode::audio_read_failed,
        ErrorCode::model_load_failed,
        ErrorCode::storage_failed,
        ErrorCode::config_invalid,
        ErrorCode::worker_launch_failed,
        ErrorCode::empty_speech,
        ErrorCode::decoding_failed,
        ErrorCode::unknown,
    };

    std::set<std::wstring> messages;
    for (ErrorCode code : all) {
        const auto name = errorCodeName(code);
        assert(!name.empty());
        const auto parsed = parseErrorCode(name);
        assert(parsed.has_value());
        assert(*parsed == code);

        const std::wstring msg = errorMessage(code);
        assert(!msg.empty());
        assert(msg.find(L"voice") == std::wstring::npos);
        assert(msg.find(L"VOICE") == std::wstring::npos);
        assert(msg.find(L"\\") == std::wstring::npos);
        assert(msg.find(L"/") == std::wstring::npos);
        const auto [it, inserted] = messages.insert(msg);
        (void)it;
        assert(inserted);
    }

    assert(!parseErrorCode("").has_value());
    assert(!parseErrorCode("cannot").has_value());
    assert(!parseErrorCode("not_a_real_code").has_value());
}

void testTypedFatalAndErrorReplies() {
    WorkerReply reply;

    assert(parseWorkerReply("fatal model_load_failed cannot load voice model", reply));
    assert(reply.fatal);
    assert(reply.verb == "fatal");
    assert(reply.id == 0);
    assert(reply.error == ErrorCode::model_load_failed);
    assert(reply.payload == "cannot load voice model");

    assert(parseWorkerReply("fatal config_invalid use HTTPS for a non-loopback voice server", reply));
    assert(reply.fatal);
    assert(reply.error == ErrorCode::config_invalid);
    assert(reply.payload == "use HTTPS for a non-loopback voice server");

    assert(parseWorkerReply("fatal model_load_failed", reply));
    assert(reply.fatal);
    assert(reply.error == ErrorCode::model_load_failed);
    assert(reply.payload.empty());

    assert(parseWorkerReply("error 3 microphone_unavailable cannot open microphone", reply));
    assert(!reply.fatal);
    assert(reply.verb == "error");
    assert(reply.id == 3);
    assert(reply.error == ErrorCode::microphone_unavailable);
    assert(reply.payload == "cannot open microphone");

    assert(parseWorkerReply("error 7 empty_speech empty recognition result", reply));
    assert(!reply.fatal);
    assert(reply.verb == "error");
    assert(reply.id == 7);
    assert(reply.error == ErrorCode::empty_speech);
    assert(reply.payload == "empty recognition result");

    assert(parseWorkerReply("error 9 audio_read_failed", reply));
    assert(!reply.fatal);
    assert(reply.verb == "error");
    assert(reply.id == 9);
    assert(reply.error == ErrorCode::audio_read_failed);
    assert(reply.payload.empty());

    assert(parseWorkerReply("error 11 decoding_failed voice decoding failed", reply));
    assert(!reply.fatal);
    assert(reply.verb == "error");
    assert(reply.id == 11);
    assert(reply.error == ErrorCode::decoding_failed);

    assert(parseWorkerReply("error 12 permission_denied microphone access denied for desktop apps", reply));
    assert(!reply.fatal);
    assert(reply.verb == "error");
    assert(reply.id == 12);
    assert(reply.error == ErrorCode::permission_denied);
    assert(reply.payload == "microphone access denied for desktop apps");
}

void testLegacyReplyBackwardCompatibility() {
    WorkerReply reply;

    assert(parseWorkerReply("fatal cannot load voice model", reply));
    assert(reply.fatal);
    assert(reply.error == ErrorCode::unknown);
    assert(reply.payload == "cannot load voice model");

    assert(parseWorkerReply("jizhu-windows-voice: invalid voice server URL", reply));
    assert(reply.fatal);
    assert(reply.error == ErrorCode::unknown);

    assert(parseWorkerReply("error 4 empty recognition result", reply));
    assert(!reply.fatal);
    assert(reply.verb == "error");
    assert(reply.id == 4);
    assert(reply.error == ErrorCode::empty_speech);

    assert(parseWorkerReply("error 5 cannot open microphone", reply));
    assert(!reply.fatal);
    assert(reply.verb == "error");
    assert(reply.id == 5);
    assert(reply.error == ErrorCode::unknown);
    assert(reply.payload == "cannot open microphone");
}

void testNonErrorRepliesAndInvalidLines() {
    WorkerReply reply;

    assert(parseWorkerReply("ready 1", reply));
    assert(!reply.fatal);
    assert(reply.verb == "ready");
    assert(reply.id == 1);
    assert(reply.payload.empty());

    assert(parseWorkerReply("partial 2 你好", reply));
    assert(!reply.fatal);
    assert(reply.verb == "partial");
    assert(reply.id == 2);
    assert(reply.payload == "你好");

    assert(parseWorkerReply("final 2 你好世界", reply));
    assert(!reply.fatal);
    assert(reply.verb == "final");
    assert(reply.id == 2);
    assert(reply.payload == "你好世界");

    assert(!parseWorkerReply("", reply));
    assert(!parseWorkerReply("ready", reply));
    assert(!parseWorkerReply("ready 0", reply));
    assert(!parseWorkerReply("ready abc", reply));
}

void testVoiceErrorException() {
    const VoiceError err(ErrorCode::microphone_unavailable, "cannot open microphone");
    assert(err.code() == ErrorCode::microphone_unavailable);
    assert(std::string_view(err.what()) == "cannot open microphone");
}

void testErrorHintsDistinguishRetryableAndSaveFailure() {
    const std::wstring retryable = errorHint(true);
    assert(retryable == L"Enter 重试    Esc 关闭");
    assert(retryable.find(L"Enter") != std::wstring::npos);
    assert(retryable.find(L"重试") != std::wstring::npos);
    assert(retryable.find(L"Esc") != std::wstring::npos);

    const std::wstring dismissOnly = errorHint(false);
    assert(dismissOnly == L"Esc 关闭");
    assert(dismissOnly.find(L"Enter") == std::wstring::npos);
    assert(dismissOnly.find(L"重试") == std::wstring::npos);
    assert(dismissOnly.find(L"Esc") != std::wstring::npos);
}

void testPermissionDeniedErrorActionAndHint() {
    assert(errorActionFor(ErrorCode::permission_denied, true) == ErrorAction::open_privacy_settings);
    assert(errorActionFor(ErrorCode::permission_denied, false) == ErrorAction::dismiss);
    assert(errorActionFor(ErrorCode::microphone_unavailable, true) == ErrorAction::retry);
    assert(errorActionFor(ErrorCode::empty_speech, true) == ErrorAction::retry);
    assert(errorActionFor(ErrorCode::storage_failed, false) == ErrorAction::dismiss);

    const std::wstring privacyHint = errorHint(ErrorAction::open_privacy_settings);
    assert(privacyHint == L"Enter 打开隐私设置    Esc 关闭");
    assert(privacyHint.find(L"Enter") != std::wstring::npos);
    assert(privacyHint.find(L"隐私设置") != std::wstring::npos);
    assert(privacyHint.find(L"重试") == std::wstring::npos);
    assert(privacyHint.find(L"Esc") != std::wstring::npos);

    assert(std::wstring_view(errorHint(ErrorAction::retry)) == L"Enter 重试    Esc 关闭");
    assert(std::wstring_view(errorHint(ErrorAction::dismiss)) == L"Esc 关闭");
    assert(std::wstring_view(kMicrophonePrivacySettingsUri) == L"ms-settings:privacy-microphone");
}

}  // namespace

int main() {
    testRoundTripErrorCodesAndDistinctPlainMessages();
    testTypedFatalAndErrorReplies();
    testLegacyReplyBackwardCompatibility();
    testNonErrorRepliesAndInvalidLines();
    testVoiceErrorException();
    testErrorHintsDistinguishRetryableAndSaveFailure();
    testPermissionDeniedErrorActionAndHint();
    std::cout << "dictation_protocol_test passed\n";
    return 0;
}
