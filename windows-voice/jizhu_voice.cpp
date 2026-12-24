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
#include <filesystem>
#include <fstream>
#include <iostream>
#include <memory>
#include <optional>

namespace fs = std::filesystem;
using nlohmann::json;
using namespace jizhu::voice;

namespace {
struct Options {
    fs::path model = environment(L"JIZHU_VOICE_MODEL");
    VoiceModel identity{bundledModelId, bundledModelVersion};
    fs::path wav;
    std::string app = "jizhu-windows-voice";
    std::string edit;
    Destination destination;
    bool tsf = false;
    bool syncOnly = false;
};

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
        else if (arg == L"--tsf") {
            options.tsf = true;
            options.app = utf8(value());
        } else if (arg == L"--model") options.model = value();
        else if (arg == L"--edit") options.edit = utf8(value());
        else if (arg == L"--server") options.destination.server = serverAddress(value());
        else if (arg == L"--token") options.destination.token = value();
        else throw std::runtime_error("usage: jizhu-voice (--wav file.wav | --microphone | --sync) "
                                      "[--edit text] [--server URL] [--token token]");
    }
    if (int(!options.wav.empty()) + microphone + options.tsf + options.syncOnly != 1) {
        throw std::runtime_error("choose a single voice input or --sync");
    }
    if (options.tsf) {
        if (GetFileType(GetStdHandle(STD_INPUT_HANDLE)) != FILE_TYPE_PIPE ||
            GetFileType(GetStdHandle(STD_OUTPUT_HANDLE)) != FILE_TYPE_PIPE || !options.edit.empty()) {
            throw std::runtime_error("TSF requires the IME control and preview pipes");
        }
        options.wav = environment(L"JIZHU_VOICE_WAV");
        _setmode(_fileno(stdout), _O_BINARY);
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
    if (!result) throw std::runtime_error("no recognition result");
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
    if (tag() != "RIFF") throw std::runtime_error("expected RIFF");
    number(4);
    if (tag() != "WAVE") throw std::runtime_error("expected WAVE");
    bool pcm = false;
    while (input) {
        auto chunk = tag();
        uint32_t size = number(4);
        if (chunk == "fmt ") {
            if (size < 16 || number(2) != 1 || number(2) != 1 || number(4) != 16000 ||
                number(4) != 32000 || number(2) != 2 || number(2) != 16) {
                throw std::runtime_error("WAV must be 16 kHz mono PCM16");
            }
            pcm = true;
            size -= 16;
        } else if (chunk == "data") {
            if (!pcm || !size || size % 2) throw std::runtime_error("invalid WAV data");
            return size;
        }
        input.seekg(std::streamoff(size) + (size & 1), std::ios::cur);
    }
    throw std::runtime_error("WAV lacks audio data");
}

std::string recognize(const Options& options, std::string& started) {
    if (options.tsf && control(true) != Control::listen) return {};
    vosk_set_log_level(-1);
    std::unique_ptr<VoskModel, decltype(&vosk_model_free)> model(
        vosk_model_new(utf8(options.model.wstring()).c_str()), vosk_model_free);
    if (!model) throw std::runtime_error("cannot load voice model");
    std::unique_ptr<VoskRecognizer, decltype(&vosk_recognizer_free)> recognizer(
        vosk_recognizer_new(model.get(), 16000), vosk_recognizer_free);
    if (!recognizer) throw std::runtime_error("cannot create recognizer");

    std::string confirmed, last;
    auto ready = [&]() {
        started = timestamp();
        if (options.tsf) std::cout << "ready" << std::endl;
        else if (options.wav.empty()) std::cout << "[mic] Enter to finish, Esc to cancel" << std::endl;
    };
    auto audio = [&](const char* data, std::size_t length) {
        int result = vosk_recognizer_accept_waveform(recognizer.get(), data, static_cast<int>(length));
        if (result < 0) throw std::runtime_error("voice decoding failed");
        if (result) confirmed += decoded(vosk_recognizer_result(recognizer.get()), "text");
        auto preview = confirmed;
        if (!result) preview += decoded(vosk_recognizer_partial_result(recognizer.get()), "partial");
        if (preview != last) {
            std::cout << (options.tsf ? "partial " : "[partial] ") << preview << std::endl;
            last = preview;
        }
    };

    if (options.wav.empty()) {
        if (options.tsf && control(true) != Control::listen) return {};
        if (!captureMicrophone([&]() { return control(options.tsf); }, ready, audio)) return {};
    } else {
        std::ifstream file(options.wav, std::ios::binary);
        if (!file) throw std::runtime_error("cannot open WAV");
        auto remaining = wavData(file);
        ready();
        char frame[3200];
        while (remaining) {
            if (options.tsf) {
                auto action = control(true);
                if (action == Control::cancel) return {};
                if (action == Control::stop) break;
                Sleep(100);
            }
            auto count = std::min<uint32_t>(remaining, sizeof(frame));
            if (!file.read(frame, count)) throw std::runtime_error("truncated WAV");
            audio(frame, count);
            remaining -= count;
        }
    }
    confirmed += decoded(vosk_recognizer_final_result(recognizer.get()), "text");
    if (confirmed.empty()) throw std::runtime_error("empty recognition result");
    return confirmed;
}
}  // namespace

int wmain(int argc, wchar_t** argv) {
    try {
        if (argc == 3 && std::wstring_view(argv[1]) == L"--input-worker") {
            _setmode(_fileno(stdout), _O_BINARY);
            inputWorker(argv[2]);
            return 0;
        }
        auto options = parse(argc, argv);
        if (options.syncOnly) return syncPending(options.destination, false) ? 0 : 1;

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
    } catch (const std::exception& error) {
        std::cerr << "jizhu-windows-voice: " << error.what() << std::endl;
        return 1;
    }
}
