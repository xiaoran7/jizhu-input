#include "voice_log.h"
#include "habits.h"
#include "device_id.h"

#include <windows.h>
#include <build_config.h>
#include <winhttp.h>
#include <json.hpp>

#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <unordered_set>

namespace fs = std::filesystem;
using nlohmann::json;

namespace jizhu::voice {

std::string utf8(const std::wstring& text) {
    int size = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, text.data(), text.size(),
                                   nullptr, 0, nullptr, nullptr);
    if (!size && !text.empty()) throw std::runtime_error("invalid Unicode");
    std::string result(size, '\0');
    WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, text.data(), text.size(),
                        result.data(), size, nullptr, nullptr);
    return result;
}

std::string timestamp() {
    SYSTEMTIME utc{};
    GetSystemTime(&utc);
    char buffer[32]{};
    std::snprintf(buffer, sizeof(buffer), "%04u-%02u-%02uT%02u:%02u:%02u.%03uZ",
                  utc.wYear, utc.wMonth, utc.wDay, utc.wHour, utc.wMinute, utc.wSecond, utc.wMilliseconds);
    return buffer;
}

namespace {
fs::path localFolder() {
    fs::path root = environment(L"LOCALAPPDATA");
    if (!root.is_absolute()) throw std::runtime_error("LOCALAPPDATA is unavailable");
    return root / "Jizhu" / "Input";
}

struct Endpoint {
    std::wstring host;
    std::wstring prefix;
    INTERNET_PORT port;
    DWORD flags;

    explicit Endpoint(const std::wstring& url) {
        URL_COMPONENTS parts{};
        parts.dwStructSize = sizeof(parts);
        parts.dwHostNameLength = parts.dwUrlPathLength = DWORD(-1);
        if (url.find_first_of(L"?#@\\\r\n\t ") != std::wstring::npos ||
            !WinHttpCrackUrl(url.c_str(), 0, 0, &parts) || !parts.dwHostNameLength ||
            (parts.nScheme != INTERNET_SCHEME_HTTP && parts.nScheme != INTERNET_SCHEME_HTTPS)) {
            throw std::runtime_error("invalid voice server URL");
        }
        host.assign(parts.lpszHostName, parts.dwHostNameLength);
        if (parts.dwUrlPathLength) prefix.assign(parts.lpszUrlPath, parts.dwUrlPathLength);
        port = parts.nPort;
        flags = parts.nScheme == INTERNET_SCHEME_HTTPS ? WINHTTP_FLAG_SECURE : 0;
        if (!flags && host != L"127.0.0.1" && host != L"localhost" && host != L"[::1]" && host != L"::1") {
            throw std::runtime_error("use HTTPS for a non-loopback voice server");
        }
    }
};

using InternetHandle = std::unique_ptr<void, decltype(&WinHttpCloseHandle)>;
enum class Result { delivered, retry, denied, rejected };

class Upload {
public:
    explicit Upload(const Destination& destination)
        : endpoint_(destination.server),
          session_(WinHttpOpen(voiceAgent, WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
                               WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0), WinHttpCloseHandle) {
        if (!session_ || !WinHttpSetTimeouts(session_.get(), 4000, 4000, 5000, 5000)) return;
        if (!destination.token.empty()) headers_ += L"Authorization: Bearer " + destination.token + L"\r\n";
        connection_.reset(WinHttpConnect(session_.get(), endpoint_.host.c_str(), endpoint_.port, 0));
    }

    Result habits(const std::wstring& device, json& response) {
        return requestJson(L"GET", endpoint_.prefix + L"/v1/input/habits?device_id=" + device, {}, response);
    }

    Result sendInput(json event) {
        event.erase("sync_server");
        return post(endpoint_.prefix + L"/v1/input/events", event, {});
    }

    Result send(const json& bundle) {
        const auto& session = bundle.at("session");
        const auto id = session.at("session_id").get<std::string>();
        const auto& events = bundle.at("events");
        if (!events.is_array() || events.empty() || events.back().at("event_type") != "session_completed" ||
            id.empty() || id.find_first_not_of("0123456789abcdefABCDEF-{}") != std::string::npos) {
            return Result::rejected;
        }
        const std::wstring base = endpoint_.prefix + L"/v1/input/voice-sessions";
        auto result = post(base, session, id);
        if (result != Result::delivered) return result;
        const auto path = base + L"/" + std::wstring(id.begin(), id.end()) + L"/events";
        for (const auto& event : events) {
            if (!event.contains("event_id") || !event["event_id"].is_string()) return Result::rejected;
            result = post(path, event, id);
            if (result != Result::delivered) return result;
        }
        return Result::delivered;
    }

private:
    Result post(const std::wstring& path, const json& record, const std::string& sessionId) {
        json ack;
        auto result = requestJson(L"POST", path, record.dump(), ack);
        if (result != Result::delivered) return result;
        if (!sessionId.empty() && (!ack.contains("session_id") || ack["session_id"] != sessionId))
            return Result::rejected;
        if (record.contains("event_id") &&
            (!ack.contains("event_id") || ack["event_id"] != record["event_id"])) return Result::rejected;
        return Result::delivered;
    }

    Result requestJson(const wchar_t* method, const std::wstring& path, std::string body, json& responseJson) {
        if (!connection_) return Result::retry;
        InternetHandle request(WinHttpOpenRequest(connection_.get(), method, path.c_str(), nullptr,
            WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES, endpoint_.flags), WinHttpCloseHandle);
        DWORD policy = WINHTTP_OPTION_REDIRECT_POLICY_NEVER;
        if (!request || !WinHttpSetOption(request.get(), WINHTTP_OPTION_REDIRECT_POLICY, &policy, sizeof(policy)) ||
            !WinHttpSendRequest(request.get(), headers_.c_str(), headers_.size(), body.data(),
                                body.size(), body.size(), 0) ||
            !WinHttpReceiveResponse(request.get(), nullptr)) return Result::retry;
        DWORD status = 0;
        DWORD size = sizeof(status);
        if (!WinHttpQueryHeaders(request.get(), WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
                                 nullptr, &status, &size, nullptr)) return Result::retry;
        if (status == 401 || status == 403) return Result::denied;
        if (status >= 500 || status == 408 || status == 429) return Result::retry;
        if (status != 200 && (body.empty() || status != 201)) return Result::rejected;

        std::string response;
        char buffer[4096];
        DWORD read = 0;
        do {
            if (!WinHttpReadData(request.get(), buffer, sizeof(buffer), &read)) return Result::retry;
            response.append(buffer, read);
            if (response.size() > (body.empty() ? 65536 : 1024 * 1024)) return Result::rejected;
        } while (read);
        responseJson = json::parse(response, nullptr, false);
        return responseJson.is_object() ? Result::delivered : Result::rejected;
    }

    Endpoint endpoint_;
    InternetHandle session_;
    InternetHandle connection_{nullptr, WinHttpCloseHandle};
    std::wstring headers_ = L"Content-Type: application/json; charset=utf-8\r\n";
};

// The immutable ledger is also the outbox. A crash before the receipt only
// repeats the original IDs. Entries without a destination were local-only.
Result deliverPending(const Destination& destination, const InputSettings* typing = nullptr) {
    const auto folder = localFolder();
    const auto ledger = folder / (typing ? "input-events.ndjson" : "voice-events.ndjson");
    const auto receipts = folder / (typing ? "input-uploaded.ids" : "voice-uploaded.ids");
    if (!fs::exists(ledger)) return Result::delivered;

    // One sender per ledger. Wait before reading receipts and release the
    // lock on return, before syncPending sleeps. Recording can still append.
    HANDLE file = CreateFileW((folder / (typing ? "input-upload.lock" : "voice-upload.lock")).c_str(), GENERIC_WRITE,
                              FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS, 0, nullptr);
    if (file == INVALID_HANDLE_VALUE) throw std::runtime_error("cannot open upload lock");
    std::unique_ptr<void, decltype(&CloseHandle)> lock(file, CloseHandle);
    OVERLAPPED offset{};
    if (!LockFileEx(file, LOCKFILE_EXCLUSIVE_LOCK, 0, 1, 0, &offset))
        throw std::runtime_error("cannot lock pending uploads");

    std::unordered_set<std::string> delivered;
    std::string line;
    if (fs::exists(receipts)) {
        std::ifstream input(receipts);
        if (!input) throw std::runtime_error("cannot read upload receipts");
        while (std::getline(input, line)) delivered.insert(line);
        if (input.bad()) throw std::runtime_error("cannot read upload receipts");
    }
    std::ifstream input(ledger);
    if (!input) throw std::runtime_error("cannot read voice ledger");
    const auto server = utf8(destination.server);
    std::unique_ptr<Upload> upload;
    auto outcome = Result::delivered;
    while (std::getline(input, line)) {
        if (input.eof()) break;  // A concurrent append has not finished its line.
        const auto bundle = json::parse(line, nullptr, false);
        if (bundle.is_discarded()) {
            outcome = Result::rejected;
            continue;
        }
        if (!bundle.contains("sync_server") || bundle["sync_server"] != server) continue;
        try {
            const auto id = (typing ? bundle.at("event_id") : bundle.at("session").at("session_id")).get<std::string>();
            if (delivered.contains(id)) continue;
            if (typing) {
                if (bundle.at("event_type") != "candidate_accepted") continue;
                const auto& payload = bundle.at("payload");
                if (payload.at("kind") == "english") {
                    if (!typing->english || bundle.at("language") != "en-US" ||
                        payload.at("candidate") == payload.at("input")) continue;
                } else if (!typing->pinyin || bundle.at("language") != "zh-CN") continue;
            }
            if (!upload) upload = std::make_unique<Upload>(destination);
            auto result = typing ? upload->sendInput(bundle) : upload->send(bundle);
            if (result == Result::denied || result == Result::retry) return result;
            if (result == Result::delivered) {
                appendLine(receipts, id);
                delivered.insert(id);
            } else outcome = result;
        } catch (const json::exception&) {
            outcome = Result::rejected;
        }
    }
    if (input.bad()) throw std::runtime_error("cannot read voice record");
    return outcome;
}
}  // namespace

void inputWorker(const std::wstring& device) {
    InputSettings settings;
    if (!settings.enabled() || !device.starts_with(L"windows-") ||
        device.find_first_not_of(L"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-") != std::wstring::npos)
        throw std::runtime_error("invalid input sync settings");
    Destination destination{settings.server, environment(L"JIZHU_INPUT_TOKEN")};
    destination.validate();
    const auto ledger = localFolder() / "input-events.ndjson";
    ULONGLONG refresh = 0, retry = 0;
    uintmax_t previousSize = 0;
    std::string previous;
    for (;;) {
        DWORD available;
        const bool active = PeekNamedPipe(GetStdHandle(STD_INPUT_HANDLE), nullptr, 0, nullptr, &available, nullptr);
        const auto now = GetTickCount64();
        if (active && settings.dream && now >= refresh) {
            json snapshot;
            if (Upload(destination).habits(device, snapshot) == Result::delivered && validHabits(snapshot)) {
                auto words = json::array();
                for (const auto& item : snapshot["habits"]) {
                    words.push_back({{"text", item["text"]}, {"kind", item["kind"]}, {"spelling", item["spelling"]}});
                }
                auto message = words.dump();
                // A device can be disabled without incrementing the dictionary version.
                if (message != previous) {
                    std::cout << message << std::endl;
                    previous = std::move(message);
                }
                refresh = now + 300000;
            } else refresh = now + 60000;
        }
        if ((settings.pinyin || settings.english) && fs::exists(ledger)) {
            const auto size = fs::file_size(ledger);
            if (size != previousSize || (retry && now >= retry)) {
                previousSize = size;
                auto result = deliverPending(destination, &settings);
                retry = result == Result::retry ? now + 30000 : 0;
            }
        }
        // EOF follows deactivation. The final pass includes the last committed word.
        if (!active) break;
        Sleep(1000);
    }
}

void Destination::validate() const {
    if (server.empty()) return;
    if (token.find_first_of(L"\r\n") != std::wstring::npos) throw std::runtime_error("invalid API token");
    Endpoint checked(server);
}

std::string saveRecording(const Destination& destination, const std::string& app, const VoiceModel& model,
                          const std::string& started, const std::string& finished,
                          const std::string& transcript, const std::string& corrected) {
    const auto folder = localFolder();
    fs::create_directories(folder);
    const auto id = guid();
    json session{
        {"session_id", id}, {"device_id", deviceId(folder / "voice-device.id")}, {"app_id", app}, {"language", "zh-CN"},
        {"started_at", started}, {"model_id", model.id}
    };
    if (!model.version.empty()) session["model_version"] = model.version;
    json events = json::array();
    events.push_back({{"event_id", guid()}, {"event_type", "final_transcript"},
                      {"occurred_at", finished}, {"final_text", transcript}});
    if (corrected != transcript) {
        events.push_back({{"event_id", guid()}, {"event_type", "user_correction"},
                          {"occurred_at", timestamp()}, {"final_text", transcript}, {"corrected_text", corrected}});
    }
    events.push_back({{"event_id", guid()}, {"event_type", "session_completed"}, {"occurred_at", timestamp()}});
    json bundle{{"session", session}, {"events", events}};
    if (!destination.server.empty()) bundle["sync_server"] = utf8(destination.server);
    appendLine(folder / "voice-events.ndjson", bundle.dump());
    return id;
}

bool syncPending(const Destination& destination, bool background) {
    if (destination.server.empty()) return true;
    auto result = deliverPending(destination);
    for (DWORD delay : {2000u, 6000u, 30000u, 120000u}) {
        if (result != Result::retry || (!background && delay > 6000)) break;
        Sleep(delay);
        result = deliverPending(destination);
    }
    if (result == Result::denied) std::cerr << "voice server denied access; check JIZHU_API_TOKEN\n";
    if (result != Result::delivered) std::cerr << "voice upload pending; local records retained\n";
    return result == Result::delivered;
}

}  // namespace jizhu::voice
