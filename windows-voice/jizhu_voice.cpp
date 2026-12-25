#include "dictation_error.h"
#include "microphone.h"
#include "voice_log.h"
#include <build_config.h>

#include <windows.h>
#include <conio.h>
#include <fcntl.h>
#include <io.h>
#include <json.hpp>
#include <vosk_api.h>

#include <algorithm>
#include <charconv>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <memory>
#include <optional>

namespace fs = std::filesystem;
using nlohmann::json;
using namespace jizhu::voice;

namespace {
constexpr ULONGLONG kDefaultIdleReleaseMs = 3ULL * 60 * 1000;

struct Options {
    fs::path model = environment(L"JIZHU_VOICE_MODEL");
    VoiceModel identity{bundledModelId, bundledModelVersion};
    fs::path wav;
    std::string app = "jizhu-windows-voice";
    std::string edit;
    Destination destination;
    bool tsf = false;
    bool tsfWorker = false;
    bool syncOnly = false;
    bool background = false;
    ULONGLONG idleReleaseMs = kDefaultIdleReleaseMs;
};

std::optional<uint64_t> parsePositiveUint(std::string_view token) {
    if (token.empty()) return std::nullopt;
    uint64_t value = 0;
    const auto* begin = token.data();
    const auto* end = begin + token.size();
    auto [ptr, ec] = std::from_chars(begin, end, value);
    if (ec != std::errc{} || ptr != end || value == 0) return std::nullopt;
    return value;
}

Options parse(int argc, wchar_t** argv) {
    Options options;
    const auto configuredServer = serverAddress(environment(L"JIZHU_VOICE_SERVER"));
    options.destination.server = configuredServer;
    bool microphone = false;
    for (int i = 1; i < argc; ++i) {
        const std::wstring arg = argv[i];
        auto value = [&]() -> std::wstring {
            if (++i >= argc || !*argv[i]) throw std::runtime_error("missing option value");
            return argv[i];
        };
        if (arg == L"--wav") options.wav = value();
        else if (arg == L"--microphone") microphone = true;
        else if (arg == L"--sync") options.syncOnly = true;
        else if (arg == L"--background") options.background = true;
        else if (arg == L"--tsf") {
            options.tsf = true;
            options.app = utf8(value());
        } else if (arg == L"--tsf-worker") {
            options.tsfWorker = true;
            options.app = utf8(value());
        } else if (arg == L"--model") options.model = value();
        else if (arg == L"--edit") options.edit = utf8(value());
        else if (arg == L"--server") options.destination.server = serverAddress(value());
        else if (arg == L"--token") options.destination.token = value();
        else throw std::runtime_error("usage: jizhu-voice (--wav file.wav | --microphone | --sync) "
                                      "[--edit text] [--server URL] [--token token]");
    }
    if (options.background && !options.syncOnly) {
        throw std::runtime_error("--background requires --sync");
    }
    if (int(!options.wav.empty()) + microphone + options.tsf + options.tsfWorker + options.syncOnly != 1) {
        throw std::runtime_error("choose a single voice input or --sync");
    }
    if (options.tsf || options.tsfWorker) {
        if (GetFileType(GetStdHandle(STD_INPUT_HANDLE)) != FILE_TYPE_PIPE ||
            GetFileType(GetStdHandle(STD_OUTPUT_HANDLE)) != FILE_TYPE_PIPE || !options.edit.empty()) {
            throw std::runtime_error("TSF requires the IME control and preview pipes");
        }
        options.wav = environment(L"JIZHU_VOICE_WAV");
        _setmode(_fileno(stdout), _O_BINARY);
        if (options.tsfWorker) {
            const auto idleEnv = environment(L"JIZHU_VOICE_IDLE_MS");
            if (!idleEnv.empty()) {
                const auto parsed = parsePositiveUint(utf8(idleEnv));
                if (!parsed) throw VoiceError(ErrorCode::config_invalid, "invalid JIZHU_VOICE_IDLE_MS");
                options.idleReleaseMs = *parsed;
            }
        }
    }
    if (options.model.empty()) {
        wchar_t path[MAX_PATH]{};
        const auto length = GetModuleFileNameW(nullptr, path, MAX_PATH);
        if (!length || length >= MAX_PATH) throw std::runtime_error("cannot locate voice executable");
        options.model = fs::path(path).parent_path() / "model" / bundledModel;
    } else {
        options.identity.id = utf8(environment(L"JIZHU_VOICE_MODEL_ID"));
        if (options.identity.id.empty()) options.identity.id = "vosk-custom";
        options.identity.version = utf8(environment(L"JIZHU_VOICE_MODEL_VERSION"));
    }
    auto& destination = options.destination;
    if (!destination.server.empty() && destination.token.empty() &&
        destination.server == configuredServer) {
        destination.token = environment(L"JIZHU_API_TOKEN");
    }
    destination.validate();
    if (options.syncOnly && destination.server.empty()) throw std::runtime_error("server is required for --sync");
    return options;
}

Control control(bool tsf) {
    if (tsf) {
        DWORD available = 0;
        if (!PeekNamedPipe(GetStdHandle(STD_INPUT_HANDLE), nullptr, 0, nullptr, &available, nullptr)) {
            return Control::cancel;
        }
        if (!available) return Control::listen;
        std::string command;
        return std::getline(std::cin, command) && command == "stop" ? Control::stop : Control::cancel;
    }
    if (_kbhit()) {
        int key = _getwch();
        if (key == 27) return Control::cancel;
        if (key == 13) return Control::stop;
        if (key == 0 || key == 0xe0) _getwch();
    }
    return Control::listen;
}

std::optional<std::string> review(const Options& options, const std::string& transcript) {
    if (options.tsf) {
        std::cout << "final " << transcript << std::endl;
        std::string command;
        while (std::getline(std::cin, command)) {
            if (command == "stop") continue;
            if (command.starts_with("commit ") && command.size() > 7) return command.substr(7);
            break;
        }
        return std::nullopt;
    }
    if (!options.edit.empty()) return options.edit;
    if (!options.wav.empty()) return transcript;
    std::cout << "[final] " << transcript << "\n[edit] Enter to keep, or enter a correction: " << std::flush;
    wchar_t line[4096]{};
    DWORD length = 0;
    if (!ReadConsoleW(GetStdHandle(STD_INPUT_HANDLE), line, std::size(line), &length, nullptr)) return std::nullopt;
    while (length && (line[length - 1] == '\r' || line[length - 1] == '\n')) --length;
    return length ? utf8(std::wstring(line, length)) : transcript;
}

std::string decoded(const char* result, const char* key) {
    if (!result) throw VoiceError(ErrorCode::decoding_failed, "no recognition result");
    auto text = json::parse(result).at(key).get<std::string>();
    // Match the Android Chinese dictation policy for Vosk token separators.
    std::erase(text, ' ');
    return text;
}

// Return the PCM payload length with the stream positioned at its first frame.
uint32_t wavData(std::istream& input) {
    auto tag = [&]() {
        char value[4]{};
        input.read(value, 4);
        return std::string(value, 4);
    };
    auto number = [&](int bytes) {
        uint32_t value = 0;
        input.read(reinterpret_cast<char*>(&value), bytes);
        return value;
    };
    if (tag() != "RIFF") throw VoiceError(ErrorCode::audio_read_failed, "expected RIFF");
    number(4);
    if (tag() != "WAVE") throw VoiceError(ErrorCode::audio_read_failed, "expected WAVE");
    bool pcm = false;
    while (input) {
        auto chunk = tag();
        uint32_t size = number(4);
        if (chunk == "fmt ") {
            if (size < 16 || number(2) != 1 || number(2) != 1 || number(4) != 16000 ||
                number(4) != 32000 || number(2) != 2 || number(2) != 16) {
                throw VoiceError(ErrorCode::audio_read_failed, "WAV must be 16 kHz mono PCM16");
            }
            pcm = true;
            size -= 16;
        } else if (chunk == "data") {
            if (!pcm || !size || size % 2) throw VoiceError(ErrorCode::audio_read_failed, "invalid WAV data");
            return size;
        }
        input.seekg(std::streamoff(size) + (size & 1), std::ios::cur);
    }
    throw VoiceError(ErrorCode::audio_read_failed, "WAV lacks audio data");
}

std::string recognizeWithModel(VoskModel* model, const Options& options, std::string& started,
                               const std::function<Control()>& pollControl,
                               const std::function<void()>& emitReady,
                               const std::function<void(const std::string&)>& emitPartial,
                               bool pacedWav) {
    std::unique_ptr<VoskRecognizer, decltype(&vosk_recognizer_free)> recognizer(
        vosk_recognizer_new(model, 16000), vosk_recognizer_free);
    if (!recognizer) throw VoiceError(ErrorCode::decoding_failed, "cannot create recognizer");

    std::string confirmed, last;
    auto ready = [&]() {
        started = timestamp();
        emitReady();
    };
    auto audio = [&](const char* data, std::size_t length) {
        int result = vosk_recognizer_accept_waveform(recognizer.get(), data, static_cast<int>(length));
        if (result < 0) throw VoiceError(ErrorCode::decoding_failed, "voice decoding failed");
        if (result) confirmed += decoded(vosk_recognizer_result(recognizer.get()), "text");
        auto preview = confirmed;
        if (!result) preview += decoded(vosk_recognizer_partial_result(recognizer.get()), "partial");
        if (preview != last) {
            emitPartial(preview);
            last = preview;
        }
    };

    if (options.wav.empty()) {
        if (pacedWav && pollControl() != Control::listen) return {};
        if (!captureMicrophone(pollControl, ready, audio)) return {};
    } else {
        std::ifstream file(options.wav, std::ios::binary);
        if (!file) throw VoiceError(ErrorCode::audio_read_failed, "cannot open WAV");
        auto remaining = wavData(file);
        ready();
        char frame[3200];
        while (remaining) {
            if (pacedWav) {
                auto action = pollControl();
                if (action == Control::cancel) return {};
                if (action == Control::stop) break;
                Sleep(100);
            }
            auto count = std::min<uint32_t>(remaining, sizeof(frame));
            if (!file.read(frame, count)) throw VoiceError(ErrorCode::audio_read_failed, "truncated WAV");
            audio(frame, count);
            remaining -= count;
        }
    }
    confirmed += decoded(vosk_recognizer_final_result(recognizer.get()), "text");
    if (confirmed.empty()) throw VoiceError(ErrorCode::empty_speech, "empty recognition result");
    return confirmed;
}

std::string recognize(const Options& options, std::string& started) {
    if (options.tsf && control(true) != Control::listen) return {};
    vosk_set_log_level(-1);
    std::unique_ptr<VoskModel, decltype(&vosk_model_free)> model(
        vosk_model_new(utf8(options.model.wstring()).c_str()), vosk_model_free);
    if (!model) throw VoiceError(ErrorCode::model_load_failed, "cannot load voice model");
    return recognizeWithModel(
        model.get(), options, started,
        [&]() { return control(options.tsf); },
        [&]() {
            if (options.tsf) std::cout << "ready" << std::endl;
            else if (options.wav.empty()) std::cout << "[mic] Enter to finish, Esc to cancel" << std::endl;
        },
        [&](const std::string& preview) {
            std::cout << (options.tsf ? "partial " : "[partial] ") << preview << std::endl;
        },
        options.tsf);
}

class PipeReader {
public:
    enum class Status { line, empty, eof };

    explicit PipeReader(HANDLE pipe) : pipe_(pipe) {}

    Status pollLine(std::string& out) {
        if (extractLine(out)) return Status::line;
        for (;;) {
            DWORD available = 0;
            if (!PeekNamedPipe(pipe_, nullptr, 0, nullptr, &available, nullptr)) {
                return Status::eof;
            }
            if (!available) return Status::empty;
            char chunk[4096];
            DWORD read = 0;
            if (!ReadFile(pipe_, chunk, std::min<DWORD>(available, sizeof(chunk)), &read, nullptr) || !read) {
                return Status::eof;
            }
            buffer_.append(chunk, read);
            if (extractLine(out)) return Status::line;
            if (buffer_.size() > 65536) return Status::eof;
        }
    }

    Status waitLineUntil(std::string& out, ULONGLONG deadline, bool hasDeadline) {
        for (;;) {
            const auto status = pollLine(out);
            if (status != Status::empty) return status;
            if (hasDeadline) {
                const ULONGLONG now = GetTickCount64();
                if (now >= deadline) return Status::empty;
                Sleep(static_cast<DWORD>(std::min<ULONGLONG>(10, deadline - now)));
            } else {
                Sleep(10);
            }
        }
    }

private:
    bool extractLine(std::string& out) {
        const auto pos = buffer_.find('\n');
        if (pos == std::string::npos) return false;
        out = buffer_.substr(0, pos);
        if (!out.empty() && out.back() == '\r') out.pop_back();
        buffer_.erase(0, pos + 1);
        return true;
    }

    HANDLE pipe_;
    std::string buffer_;
};

enum class WorkerCommandKind { start, stop, cancel, commit, shutdown, unknown };

struct WorkerCommand {
    WorkerCommandKind kind = WorkerCommandKind::unknown;
    uint64_t id = 0;
    std::string text;
};

WorkerCommand parseWorkerCommand(std::string_view line) {
    if (line == "shutdown") return {WorkerCommandKind::shutdown, 0, {}};
    const auto sp1 = line.find(' ');
    if (sp1 == std::string_view::npos) return {};
    const auto verb = line.substr(0, sp1);
    const auto rest = line.substr(sp1 + 1);
    const auto sp2 = rest.find(' ');
    const auto idToken = sp2 == std::string_view::npos ? rest : rest.substr(0, sp2);
    const auto parsedId = parsePositiveUint(idToken);
    if (!parsedId) return {};
    if (sp2 == std::string_view::npos) {
        if (verb == "start") return {WorkerCommandKind::start, *parsedId, {}};
        if (verb == "stop") return {WorkerCommandKind::stop, *parsedId, {}};
        if (verb == "cancel") return {WorkerCommandKind::cancel, *parsedId, {}};
        return {};
    }
    if (verb == "commit" && sp2 + 1 < rest.size()) {
        return {WorkerCommandKind::commit, *parsedId, std::string(rest.substr(sp2 + 1))};
    }
    return {};
}

std::string sanitizeLine(std::string text) {
    for (char& ch : text) {
        if (ch == '\r' || ch == '\n') ch = ' ';
    }
    return text;
}

void spawnDetachedSync() {
    wchar_t path[MAX_PATH]{};
    const auto length = GetModuleFileNameW(nullptr, path, MAX_PATH);
    if (!length || length >= MAX_PATH) return;
    std::wstring command = L"\"" + std::wstring(path, length) + L"\" --sync --background";
    STARTUPINFOW info{};
    info.cb = sizeof(info);
    PROCESS_INFORMATION process{};
    if (CreateProcessW(path, command.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW,
                       nullptr, fs::path(path).parent_path().c_str(), &info, &process)) {
        CloseHandle(process.hThread);
        CloseHandle(process.hProcess);
    }
}

int runTsfWorker(const Options& options) {
    vosk_set_log_level(-1);
    std::unique_ptr<VoskModel, decltype(&vosk_model_free)> model(
        vosk_model_new(utf8(options.model.wstring()).c_str()), vosk_model_free);
    if (!model) {
        std::cout << "fatal " << errorCodeName(ErrorCode::model_load_failed) << " cannot load voice model"
                  << std::endl;
        return 1;
    }

    PipeReader reader(GetStdHandle(STD_INPUT_HANDLE));
    std::optional<uint64_t> pendingStart;
    bool exitRequested = false;

    while (!exitRequested && std::cout.good()) {
        uint64_t sessionId = 0;
        if (pendingStart) {
            sessionId = *pendingStart;
            pendingStart.reset();
        } else {
            const ULONGLONG deadline = GetTickCount64() + options.idleReleaseMs;
            std::string line;
            while (!sessionId && !exitRequested) {
                const auto status = reader.waitLineUntil(line, deadline, true);
                if (status != PipeReader::Status::line) {
                    exitRequested = true;
                    break;
                }
                const auto cmd = parseWorkerCommand(line);
                if (cmd.kind == WorkerCommandKind::shutdown) {
                    exitRequested = true;
                    break;
                }
                if (cmd.kind == WorkerCommandKind::start) {
                    sessionId = cmd.id;
                }
            }
        }
        if (exitRequested || !sessionId) break;

        auto pollSession = [&]() -> Control {
            std::string line;
            for (;;) {
                const auto status = reader.pollLine(line);
                if (status == PipeReader::Status::empty) return Control::listen;
                if (status == PipeReader::Status::eof) {
                    exitRequested = true;
                    return Control::cancel;
                }
                const auto cmd = parseWorkerCommand(line);
                if (cmd.kind == WorkerCommandKind::shutdown) {
                    exitRequested = true;
                    return Control::cancel;
                }
                if (cmd.kind == WorkerCommandKind::start) {
                    pendingStart = cmd.id;
                    return Control::cancel;
                }
                if (cmd.id != sessionId) continue;
                if (cmd.kind == WorkerCommandKind::cancel) return Control::cancel;
                if (cmd.kind == WorkerCommandKind::stop) return Control::stop;
            }
        };

        try {
            if (pollSession() != Control::listen) continue;
            std::string started;
            auto transcript = recognizeWithModel(
                model.get(), options, started, pollSession,
                [&]() { std::cout << "ready " << sessionId << std::endl; },
                [&](const std::string& preview) { std::cout << "partial " << sessionId << ' ' << preview << std::endl; },
                true);
            if (transcript.empty() || exitRequested || pendingStart) continue;

            const auto finished = timestamp();
            std::cout << "final " << sessionId << ' ' << transcript << std::endl;
            if (!std::cout.good()) break;

            std::optional<std::string> corrected;
            std::string line;
            while (!exitRequested && !pendingStart && !corrected) {
                const auto status = reader.waitLineUntil(line, 0, false);
                if (status != PipeReader::Status::line) {
                    exitRequested = true;
                    break;
                }
                const auto cmd = parseWorkerCommand(line);
                if (cmd.kind == WorkerCommandKind::shutdown) {
                    exitRequested = true;
                    break;
                }
                if (cmd.kind == WorkerCommandKind::start) {
                    pendingStart = cmd.id;
                    break;
                }
                if (cmd.id != sessionId) continue;
                if (cmd.kind == WorkerCommandKind::stop) continue;
                if (cmd.kind == WorkerCommandKind::cancel) break;
                if (cmd.kind == WorkerCommandKind::commit) {
                    corrected = cmd.text;
                }
            }
            if (!corrected) continue;

            saveRecording(options.destination, options.app, options.identity, started, finished, transcript, *corrected);
            std::cout << "saved " << sessionId << std::endl;
            if (!options.destination.server.empty()) spawnDetachedSync();
        } catch (const VoiceError& error) {
            std::cout << "error " << sessionId << ' ' << errorCodeName(error.code()) << ' '
                      << sanitizeLine(error.what()) << std::endl;
        } catch (const json::exception& error) {
            std::cout << "error " << sessionId << ' ' << errorCodeName(ErrorCode::decoding_failed) << ' '
                      << sanitizeLine(error.what()) << std::endl;
        } catch (const fs::filesystem_error& error) {
            std::cout << "error " << sessionId << ' ' << errorCodeName(ErrorCode::storage_failed) << ' '
                      << sanitizeLine(error.what()) << std::endl;
        } catch (const std::exception& error) {
            std::cout << "error " << sessionId << ' ' << errorCodeName(ErrorCode::unknown) << ' '
                      << sanitizeLine(error.what()) << std::endl;
        }
    }
    return 0;
}
}  // namespace

int wmain(int argc, wchar_t** argv) {
    bool tsfWorkerMode = false;
    for (int i = 1; i < argc; ++i) {
        if (std::wstring_view(argv[i]) == L"--tsf-worker") {
            tsfWorkerMode = true;
            break;
        }
    }
    try {
        if (argc == 3 && std::wstring_view(argv[1]) == L"--input-worker") {
            _setmode(_fileno(stdout), _O_BINARY);
            inputWorker(argv[2]);
            return 0;
        }
        auto options = parse(argc, argv);
        if (options.syncOnly) return syncPending(options.destination, options.background) ? 0 : 1;
        if (options.tsfWorker) return runTsfWorker(options);

        std::string started;
        auto transcript = recognize(options, started);
        if (transcript.empty()) {
            if (!options.tsf) std::cout << "[mic] cancelled\n";
            return 0;
        }
        const auto finished = timestamp();
        auto corrected = review(options, transcript);
        if (!corrected) return 0;
        auto id = saveRecording(options.destination, options.app, options.identity, started, finished, transcript, *corrected);
        if (options.tsf) {
            std::cout << "saved" << std::endl;
        } else {
            std::cout << json{{"session_id", id}, {"final_text", transcript}, {"corrected_text", *corrected}}.dump()
                      << std::endl;
        }
        return syncPending(options.destination, options.tsf) ? 0 : 1;
    } catch (const VoiceError& error) {
        if (tsfWorkerMode) {
            std::cout << "fatal " << errorCodeName(error.code()) << ' ' << sanitizeLine(error.what()) << std::endl;
        } else {
            std::cerr << "jizhu-windows-voice: " << error.what() << std::endl;
        }
        return 1;
    } catch (const std::exception& error) {
        if (tsfWorkerMode) {
            std::cout << "fatal " << errorCodeName(ErrorCode::unknown) << ' ' << sanitizeLine(error.what())
                      << std::endl;
        } else {
            std::cerr << "jizhu-windows-voice: " << error.what() << std::endl;
        }
        return 1;
    }
}
