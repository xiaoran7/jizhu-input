#include "voice_log.h"
#include "batch_sync.h"
#include "dictation_error.h"
#include "habits.h"
#include "device_id.h"

#include <windows.h>
#include <build_config.h>
#include <winhttp.h>
#include <json.hpp>

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <functional>
#include <iostream>
#include <limits>
#include <memory>
#include <mutex>
#include <optional>
#include <stdexcept>
#include <string_view>
#include <unordered_set>
#include <vector>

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
    if (!root.is_absolute()) throw VoiceError(ErrorCode::storage_failed, "LOCALAPPDATA is unavailable");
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
            throw VoiceError(ErrorCode::config_invalid, "invalid voice server URL");
        }
        host.assign(parts.lpszHostName, parts.dwHostNameLength);
        if (parts.dwUrlPathLength) prefix.assign(parts.lpszUrlPath, parts.dwUrlPathLength);
        port = parts.nPort;
        flags = parts.nScheme == INTERNET_SCHEME_HTTPS ? WINHTTP_FLAG_SECURE : 0;
        if (!flags && host != L"127.0.0.1" && host != L"localhost" && host != L"[::1]" && host != L"::1") {
            throw VoiceError(ErrorCode::config_invalid, "use HTTPS for a non-loopback voice server");
        }
    }
};

using InternetHandle = std::unique_ptr<void, decltype(&WinHttpCloseHandle)>;
enum class Result { delivered, retry, denied, rejected };

struct BatchSendResult {
    Result result = Result::delivered;
    bool fallbackToSingle = false;
};

std::mutex& batchFallbackMutex() {
    static std::mutex mutex;
    return mutex;
}

std::unordered_set<std::string>& batchFallbackServers() {
    static std::unordered_set<std::string> servers;
    return servers;
}

bool isBatchSupportedForServer(const std::string& server) {
    std::lock_guard<std::mutex> lock(batchFallbackMutex());
    return !batchFallbackServers().contains(server);
}

void markBatchUnsupportedForServer(const std::string& server) {
    std::lock_guard<std::mutex> lock(batchFallbackMutex());
    batchFallbackServers().insert(server);
}

void appendLines(const fs::path& path, const std::vector<std::string>& lines) {
    if (lines.empty()) return;
    std::string data;
    std::size_t totalBytes = 0;
    for (const auto& line : lines) totalBytes += line.size() + 1;
    data.reserve(totalBytes);
    for (const auto& line : lines) {
        data.append(line);
        data.push_back('\n');
    }
    HANDLE file = CreateFileW(path.c_str(), FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE,
                              nullptr, OPEN_ALWAYS, FILE_FLAG_WRITE_THROUGH, nullptr);
    if (file == INVALID_HANDLE_VALUE) throw std::runtime_error("cannot open ledger");
    std::size_t writtenTotal = 0;
    bool ok = true;
    while (writtenTotal < data.size()) {
        const auto chunk = static_cast<DWORD>(
            (std::min)(data.size() - writtenTotal, static_cast<std::size_t>((std::numeric_limits<DWORD>::max)())));
        DWORD written = 0;
        if (!WriteFile(file, data.data() + writtenTotal, chunk, &written, nullptr) || written == 0) {
            ok = false;
            break;
        }
        writtenTotal += written;
    }
    CloseHandle(file);
    if (!ok) throw std::runtime_error("cannot append record");
}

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
        return requestJson(L"GET", endpoint_.prefix + L"/v1/input/habits?device_id=" + device + L"&platform=windows", {}, response);
    }

    Result sendInput(json event) {
        event.erase("sync_server");
        if (!event.contains("platform")) event["platform"] = "windows";
        return post(endpoint_.prefix + L"/v1/input/events", event, {});
    }

    BatchSendResult sendInputBatch(const std::vector<json>& events, const std::vector<std::string>& ids) {
        json arr = json::array();
        for (json event : events) {
            event.erase("sync_server");
            if (!event.contains("platform")) event["platform"] = "windows";
            arr.push_back(std::move(event));
        }
        json body = {{"events", std::move(arr)}};
        json ack;
        DWORD status = 0;
        auto result = requestJson(L"POST", endpoint_.prefix + L"/v1/input/events/batch", body.dump(), ack, &status);
        if (status == 404) return {Result::rejected, true};
        if (result != Result::delivered) return {result, false};
        if (!ack.contains("event_ids") || !ack["event_ids"].is_array() || ack["event_ids"].size() != ids.size()) {
            return {Result::rejected, false};
        }
        for (std::size_t i = 0; i < ids.size(); ++i) {
            if (!ack["event_ids"][i].is_string() || ack["event_ids"][i] != ids[i]) {
                return {Result::rejected, false};
            }
        }
        return {Result::delivered, false};
    }

    BatchSendResult sendVoiceBatch(const std::vector<json>& bundles, const std::vector<std::string>& sessionIds) {
        json sessions = json::array();
        for (std::size_t i = 0; i < bundles.size(); ++i) {
            const auto& bundle = bundles[i];
            const auto& session = bundle.at("session");
            const auto id = session.at("session_id").get<std::string>();
            const auto& events = bundle.at("events");
            if (!events.is_array() || events.empty() || events.back().at("event_type") != "session_completed" ||
                id.empty() || id.find_first_not_of("0123456789abcdefABCDEF-{}") != std::string::npos ||
                id != sessionIds[i]) {
                return {Result::rejected, false};
            }
            for (const auto& event : events) {
                if (!event.contains("event_id") || !event["event_id"].is_string()) {
                    return {Result::rejected, false};
                }
            }
            sessions.push_back({{"session", session}, {"events", events}});
        }
        json body = {{"sessions", std::move(sessions)}};
        json ack;
        DWORD status = 0;
        auto result = requestJson(L"POST", endpoint_.prefix + L"/v1/input/voice-sessions/batch", body.dump(), ack, &status);
        if (status == 404) return {Result::rejected, true};
        if (result != Result::delivered) return {result, false};
        if (!ack.contains("session_ids") || !ack["session_ids"].is_array() ||
            ack["session_ids"].size() != sessionIds.size()) {
            return {Result::rejected, false};
        }
        for (std::size_t i = 0; i < sessionIds.size(); ++i) {
            if (!ack["session_ids"][i].is_string() || ack["session_ids"][i] != sessionIds[i]) {
                return {Result::rejected, false};
            }
        }
        return {Result::delivered, false};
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

    Result requestJson(const wchar_t* method, const std::wstring& path, std::string body, json& responseJson,
                       DWORD* outStatus = nullptr) {
        if (outStatus) *outStatus = 0;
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
        if (outStatus) *outStatus = status;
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
struct StringHash {
    using is_transparent = void;
    std::size_t operator()(std::string_view value) const noexcept {
        return std::hash<std::string_view>{}(value);
    }
};

bool isHex(char ch) {
    return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
}

bool isGuid(std::string_view value) {
    if (value.size() != 38 || value.front() != '{' || value.back() != '}') return false;
    for (std::size_t i = 1; i + 1 < value.size(); ++i) {
        if (i == 9 || i == 14 || i == 19 || i == 24) {
            if (value[i] != '-') return false;
        } else if (!isHex(value[i])) {
            return false;
        }
    }
    return true;
}

std::optional<std::string_view> extractGuidField(std::string_view line, std::string_view key) {
    std::size_t pos = 0;
    while ((pos = line.find(key, pos)) != std::string_view::npos) {
        if (pos > 0 && line[pos - 1] == '\\') {
            pos += key.size();
            continue;
        }
        const std::size_t start = pos + key.size();
        if (start + 38 < line.size() && line[start + 38] == '"') {
            const auto candidate = line.substr(start, 38);
            if (isGuid(candidate)) return candidate;
        }
        pos += key.size();
    }
    return std::nullopt;
}

std::optional<std::string_view> extractSessionId(std::string_view line) {
    return extractGuidField(line, "\"session_id\":\"");
}

std::optional<std::string_view> extractEventId(std::string_view line) {
    return extractGuidField(line, "\"event_id\":\"");
}

constexpr std::uint64_t kBoundaryWindowBytes = 1024;

std::uint64_t combineU64(DWORD high, DWORD low) {
    return (static_cast<std::uint64_t>(high) << 32) | static_cast<std::uint64_t>(low);
}

std::string sha256Hex(std::string_view data) {
    static constexpr std::array<std::uint32_t, 64> k = {
        0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
        0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
        0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
        0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
        0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
        0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
        0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
        0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
    };
    std::array<std::uint32_t, 8> state = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u
    };
    auto rotr = [](std::uint32_t x, unsigned n) -> std::uint32_t { return (x >> n) | (x << (32u - n)); };
    auto compress = [&](const std::uint8_t* block) {
        std::uint32_t w[64]{};
        for (int i = 0; i < 16; ++i) {
            w[i] = (static_cast<std::uint32_t>(block[i * 4]) << 24) |
                   (static_cast<std::uint32_t>(block[i * 4 + 1]) << 16) |
                   (static_cast<std::uint32_t>(block[i * 4 + 2]) << 8) |
                   static_cast<std::uint32_t>(block[i * 4 + 3]);
        }
        for (int i = 16; i < 64; ++i) {
            const std::uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
            const std::uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        std::uint32_t a = state[0], b = state[1], c = state[2], d = state[3];
        std::uint32_t e = state[4], f = state[5], g = state[6], h = state[7];
        for (int i = 0; i < 64; ++i) {
            const std::uint32_t s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
            const std::uint32_t ch = (e & f) ^ (~e & g);
            const std::uint32_t t1 = h + s1 + ch + k[i] + w[i];
            const std::uint32_t s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
            const std::uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            const std::uint32_t t2 = s0 + maj;
            h = g; g = f; f = e; e = d + t1;
            d = c; c = b; b = a; a = t1 + t2;
        }
        state[0] += a; state[1] += b; state[2] += c; state[3] += d;
        state[4] += e; state[5] += f; state[6] += g; state[7] += h;
    };

    const auto* bytes = reinterpret_cast<const std::uint8_t*>(data.data());
    std::size_t offset = 0;
    while (data.size() - offset >= 64) {
        compress(bytes + offset);
        offset += 64;
    }
    std::uint8_t tail[128]{};
    const std::size_t rem = data.size() - offset;
    if (rem > 0) std::memcpy(tail, bytes + offset, rem);
    tail[rem] = 0x80u;
    const std::size_t totalBlocks = rem < 56 ? 1 : 2;
    const std::uint64_t bitLen = static_cast<std::uint64_t>(data.size()) * 8u;
    const std::size_t lenPos = totalBlocks * 64 - 8;
    for (int i = 0; i < 8; ++i) {
        tail[lenPos + i] = static_cast<std::uint8_t>((bitLen >> (56 - i * 8)) & 0xffu);
    }
    compress(tail);
    if (totalBlocks == 2) compress(tail + 64);

    static constexpr char hexDigits[] = "0123456789abcdef";
    std::string out(64, '0');
    for (std::size_t i = 0; i < 8; ++i) {
        for (int shift = 28, j = 0; shift >= 0; shift -= 4, ++j) {
            out[i * 8 + j] = hexDigits[(state[i] >> shift) & 0xfu];
        }
    }
    return out;
}

bool isSha256Hex(std::string_view value) {
    if (value.size() != 64) return false;
    for (char ch : value) {
        if (!isHex(ch)) return false;
    }
    return true;
}

struct FileIdentity {
    std::uint32_t volumeSerial = 0;
    std::uint64_t fileIndex = 0;
    std::uint64_t creationTime = 0;
    std::uint64_t fileSize = 0;
};

struct TypingCheckpoint {
    std::uint64_t offset = 0;
    std::uint32_t volumeSerial = 0;
    std::uint64_t fileIndex = 0;
    std::uint64_t creationTime = 0;
    std::string headHash;
    std::string tailHash;
};

struct BoundaryWindow {
    std::string head;
    std::string tail;

    void appendLine(std::string_view line) {
        if (head.size() < kBoundaryWindowBytes) {
            const std::size_t take =
                (std::min)(static_cast<std::size_t>(kBoundaryWindowBytes) - head.size(), line.size());
            head.append(line.data(), take);
            if (head.size() < kBoundaryWindowBytes) head.push_back('\n');
        }
        const std::size_t lineBytes = line.size() + 1;
        if (lineBytes >= kBoundaryWindowBytes) {
            const std::size_t fromLine = static_cast<std::size_t>(kBoundaryWindowBytes) - 1;
            tail.assign(line.data() + (line.size() - fromLine), fromLine);
            tail.push_back('\n');
        } else {
            const std::size_t maxKeep = static_cast<std::size_t>(kBoundaryWindowBytes) - lineBytes;
            if (tail.size() > maxKeep) tail.erase(0, tail.size() - maxKeep);
            tail.append(line.data(), line.size());
            tail.push_back('\n');
        }
    }
};

struct LedgerProbe {
    std::uint64_t size = 0;
    std::uint64_t writeTime = 0;
    std::uint64_t creationTime = 0;
    bool valid = false;

    bool operator==(const LedgerProbe&) const = default;
};

LedgerProbe probeLedger(const fs::path& path) {
    WIN32_FILE_ATTRIBUTE_DATA data{};
    if (!GetFileAttributesExW(path.c_str(), GetFileExInfoStandard, &data) ||
        (data.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY)) {
        return {};
    }
    return {
        combineU64(data.nFileSizeHigh, data.nFileSizeLow),
        combineU64(data.ftLastWriteTime.dwHighDateTime, data.ftLastWriteTime.dwLowDateTime),
        combineU64(data.ftCreationTime.dwHighDateTime, data.ftCreationTime.dwLowDateTime),
        true
    };
}

bool readFileIdentity(HANDLE file, FileIdentity& out) {
    BY_HANDLE_FILE_INFORMATION info{};
    if (!GetFileInformationByHandle(file, &info)) return false;
    out.volumeSerial = info.dwVolumeSerialNumber;
    out.fileIndex = combineU64(info.nFileIndexHigh, info.nFileIndexLow);
    out.creationTime = combineU64(info.ftCreationTime.dwHighDateTime, info.ftCreationTime.dwLowDateTime);
    out.fileSize = combineU64(info.nFileSizeHigh, info.nFileSizeLow);
    return true;
}

bool readExactAt(HANDLE file, std::uint64_t offset, std::size_t length, std::string& out) {
    out.clear();
    if (length == 0) return true;
    if (offset > static_cast<std::uint64_t>((std::numeric_limits<LONGLONG>::max)())) return false;
    LARGE_INTEGER pos{};
    pos.QuadPart = static_cast<LONGLONG>(offset);
    if (!SetFilePointerEx(file, pos, nullptr, FILE_BEGIN)) return false;
    out.resize(length);
    std::size_t total = 0;
    while (total < length) {
        const auto chunk = static_cast<DWORD>(
            (std::min)(length - total, static_cast<std::size_t>((std::numeric_limits<DWORD>::max)())));
        DWORD got = 0;
        if (!ReadFile(file, out.data() + total, chunk, &got, nullptr) || got == 0) return false;
        total += got;
    }
    return true;
}

bool readUnsignedField(const json& obj, const char* key, std::uint64_t& out) {
    const auto it = obj.find(key);
    if (it == obj.end()) return false;
    if (it->is_number_unsigned()) {
        out = it->get<std::uint64_t>();
        return true;
    }
    if (it->is_number_integer() && it->get<std::int64_t>() >= 0) {
        out = static_cast<std::uint64_t>(it->get<std::int64_t>());
        return true;
    }
    return false;
}

bool parseTypingCheckpoint(const json& entry, TypingCheckpoint& out) {
    if (!entry.is_object()) return false;
    std::uint64_t volumeSerial = 0;
    if (!readUnsignedField(entry, "offset", out.offset) ||
        !readUnsignedField(entry, "volume_serial", volumeSerial) ||
        volumeSerial > static_cast<std::uint64_t>((std::numeric_limits<std::uint32_t>::max)()) ||
        !readUnsignedField(entry, "file_index", out.fileIndex) ||
        !readUnsignedField(entry, "creation_time", out.creationTime)) {
        return false;
    }
    out.volumeSerial = static_cast<std::uint32_t>(volumeSerial);
    const auto headIt = entry.find("head_hash");
    const auto tailIt = entry.find("tail_hash");
    if (headIt == entry.end() || !headIt->is_string() || tailIt == entry.end() || !tailIt->is_string()) {
        return false;
    }
    out.headHash = headIt->get<std::string>();
    out.tailHash = tailIt->get<std::string>();
    if (out.offset > 0 && (!isSha256Hex(out.headHash) || !isSha256Hex(out.tailHash))) {
        return false;
    }
    return true;
}

bool validateTypingCheckpoint(HANDLE file, const FileIdentity& identity, const TypingCheckpoint& cp,
                              BoundaryWindow& outWindow) {
    outWindow = {};
    if (cp.offset == 0 || cp.offset > identity.fileSize) return false;
    if (cp.volumeSerial != identity.volumeSerial ||
        cp.fileIndex != identity.fileIndex ||
        cp.creationTime != identity.creationTime) {
        return false;
    }
    const std::size_t tailLen = static_cast<std::size_t>((std::min)(cp.offset, kBoundaryWindowBytes));
    std::string tailBytes;
    if (!readExactAt(file, cp.offset - tailLen, tailLen, tailBytes) ||
        tailBytes.empty() || tailBytes.back() != '\n' ||
        sha256Hex(tailBytes) != cp.tailHash) {
        return false;
    }
    const std::size_t headLen = static_cast<std::size_t>((std::min)(cp.offset, kBoundaryWindowBytes));
    std::string headBytes;
    if (cp.offset <= kBoundaryWindowBytes) {
        if (cp.headHash != cp.tailHash) return false;
        headBytes = tailBytes;
    } else if (!readExactAt(file, 0, headLen, headBytes) ||
               sha256Hex(headBytes) != cp.headHash) {
        return false;
    }
    outWindow.head = std::move(headBytes);
    outWindow.tail = std::move(tailBytes);
    return true;
}

bool buildTypingCheckpointJson(HANDLE file, const FileIdentity& identity, std::uint64_t offset,
                               const BoundaryWindow& tracked, json& out) {
    FileIdentity current{};
    if (!readFileIdentity(file, current) ||
        current.volumeSerial != identity.volumeSerial ||
        current.fileIndex != identity.fileIndex ||
        current.creationTime != identity.creationTime ||
        offset > current.fileSize) {
        return false;
    }
    std::string headHash;
    std::string tailHash;
    if (offset > 0) {
        const std::size_t expectedLen = static_cast<std::size_t>((std::min)(offset, kBoundaryWindowBytes));
        if (tracked.head.size() != expectedLen || tracked.tail.size() != expectedLen ||
            tracked.tail.empty() || tracked.tail.back() != '\n') {
            return false;
        }
        std::string currentTail;
        if (!readExactAt(file, offset - expectedLen, expectedLen, currentTail) ||
            currentTail != tracked.tail) {
            return false;
        }
        if (offset <= kBoundaryWindowBytes) {
            if (currentTail != tracked.head) return false;
        } else {
            std::string currentHead;
            if (!readExactAt(file, 0, expectedLen, currentHead) ||
                currentHead != tracked.head) {
                return false;
            }
        }
        headHash = sha256Hex(tracked.head);
        tailHash = sha256Hex(tracked.tail);
    }
    out = json{
        {"offset", offset},
        {"volume_serial", identity.volumeSerial},
        {"file_index", identity.fileIndex},
        {"creation_time", identity.creationTime},
        {"head_hash", headHash},
        {"tail_hash", tailHash}
    };
    return true;
}

class LedgerLineReader {
public:
    explicit LedgerLineReader(HANDLE file) : file_(file) {}

    bool seek(std::uint64_t offset) {
        if (offset > static_cast<std::uint64_t>((std::numeric_limits<LONGLONG>::max)())) return false;
        LARGE_INTEGER pos{};
        pos.QuadPart = static_cast<LONGLONG>(offset);
        if (!SetFilePointerEx(file_, pos, nullptr, FILE_BEGIN)) return false;
        pos_ = 0;
        len_ = 0;
        bad_ = false;
        return true;
    }

    bool nextLine(std::string& line) {
        line.clear();
        for (;;) {
            if (pos_ < len_) {
                const char* start = buffer_ + pos_;
                const std::size_t avail = len_ - pos_;
                if (const char* nl = static_cast<const char*>(std::memchr(start, '\n', avail))) {
                    const std::size_t count = static_cast<std::size_t>(nl - start);
                    line.append(start, count);
                    pos_ += count + 1;
                    return true;
                }
                line.append(start, avail);
                pos_ = len_;
            }
            DWORD got = 0;
            if (!ReadFile(file_, buffer_, sizeof(buffer_), &got, nullptr)) {
                bad_ = true;
                return false;
            }
            if (got == 0) return false;
            pos_ = 0;
            len_ = got;
        }
    }

    bool bad() const { return bad_; }

private:
    HANDLE file_;
    char buffer_[65536]{};
    std::size_t pos_ = 0;
    std::size_t len_ = 0;
    bool bad_ = false;
};

std::string checkpointKey(const std::string& server, const InputSettings* typing) {
    if (!typing) return server;
    return server + "|pinyin=" + (typing->pinyin ? "1" : "0") + "&english=" + (typing->english ? "1" : "0");
}

json loadOffsets(const fs::path& path, bool& corrupt) {
    corrupt = false;
    std::error_code ec;
    if (!fs::exists(path, ec) || ec) return json::object();
    std::ifstream input(path, std::ios::binary);
    if (!input) {
        corrupt = true;
        return json::object();
    }
    const auto parsed = json::parse(input, nullptr, false);
    if (parsed.is_discarded() || !parsed.is_object()) {
        corrupt = true;
        return json::object();
    }
    return parsed;
}

void saveOffsets(const fs::path& path, const json& offsets) {
    const std::string data = offsets.dump() + '\n';
    const auto temp = path.parent_path() / (path.stem().string() + "." + guid() + ".tmp");
    HANDLE file = CreateFileW(temp.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS,
                              FILE_FLAG_WRITE_THROUGH, nullptr);
    if (file == INVALID_HANDLE_VALUE) return;
    std::size_t total = 0;
    bool ok = true;
    while (total < data.size()) {
        const auto chunk = static_cast<DWORD>(
            (std::min)(data.size() - total, static_cast<std::size_t>((std::numeric_limits<DWORD>::max)())));
        DWORD written = 0;
        if (!WriteFile(file, data.data() + total, chunk, &written, nullptr) || written == 0) {
            ok = false;
            break;
        }
        total += written;
    }
    CloseHandle(file);
    if (!ok || !MoveFileExW(temp.c_str(), path.c_str(), MOVEFILE_REPLACE_EXISTING)) {
        std::error_code ec;
        fs::remove(temp, ec);
    }
}

Result deliverPending(const Destination& destination, const InputSettings* typing = nullptr) {
    const auto folder = localFolder();
    const auto ledger = folder / (typing ? "input-events.ndjson" : "voice-events.ndjson");
    const auto receipts = folder / (typing ? "input-uploaded.ids" : "voice-uploaded.ids");
    const auto offsetsPath = folder / (typing ? "input-sync-offsets.json" : "voice-sync-offsets.json");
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

    const auto server = utf8(destination.server);
    const auto offsetKey = checkpointKey(server, typing);
    bool offsetsCorrupt = false;
    bool checkpointMismatch = false;
    json offsets = loadOffsets(offsetsPath, offsetsCorrupt);
    std::uint64_t storedOffset = 0;
    bool hadStoredOffset = false;
    TypingCheckpoint storedTypingCheckpoint{};
    if (const auto it = offsets.find(offsetKey); it != offsets.end()) {
        if (typing) {
            if (parseTypingCheckpoint(*it, storedTypingCheckpoint)) {
                storedOffset = storedTypingCheckpoint.offset;
                hadStoredOffset = true;
            } else {
                offsetsCorrupt = true;
            }
        } else if (it->is_number_unsigned()) {
            storedOffset = it->get<std::uint64_t>();
            hadStoredOffset = true;
        } else if (it->is_number_integer() && it->get<std::int64_t>() >= 0) {
            storedOffset = static_cast<std::uint64_t>(it->get<std::int64_t>());
            hadStoredOffset = true;
        } else {
            offsetsCorrupt = true;
        }
    }

    HANDLE rawLedger = CreateFileW(ledger.c_str(), GENERIC_READ,
                                   FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr,
                                   OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (rawLedger == INVALID_HANDLE_VALUE) throw std::runtime_error("cannot read voice ledger");
    std::unique_ptr<void, decltype(&CloseHandle)> ledgerFile(rawLedger, CloseHandle);
    FileIdentity identity{};
    if (!readFileIdentity(ledgerFile.get(), identity)) {
        throw std::runtime_error("cannot read voice ledger");
    }

    std::uint64_t startOffset = 0;
    BoundaryWindow boundary;
    if (typing) {
        if (hadStoredOffset && storedOffset > 0) {
            if (validateTypingCheckpoint(ledgerFile.get(), identity, storedTypingCheckpoint, boundary)) {
                startOffset = storedOffset;
            } else {
                checkpointMismatch = true;
            }
        } else if (hadStoredOffset &&
                   (storedTypingCheckpoint.volumeSerial != identity.volumeSerial ||
                    storedTypingCheckpoint.fileIndex != identity.fileIndex ||
                    storedTypingCheckpoint.creationTime != identity.creationTime)) {
            checkpointMismatch = true;
        }
    } else if (storedOffset > 0 && storedOffset <= identity.fileSize) {
        std::string prev;
        if (readExactAt(ledgerFile.get(), storedOffset - 1, 1, prev) && prev.size() == 1 && prev[0] == '\n') {
            startOffset = storedOffset;
        }
    }

    LedgerLineReader reader(ledgerFile.get());
    if (!reader.seek(startOffset)) throw std::runtime_error("cannot read voice ledger");

    bool receiptsLoaded = false;
    std::unordered_set<std::string, StringHash, std::equal_to<>> delivered;
    auto ensureReceiptsLoaded = [&]() {
        if (receiptsLoaded) return;
        receiptsLoaded = true;
        if (fs::exists(receipts)) {
            std::ifstream receiptInput(receipts);
            if (!receiptInput) throw std::runtime_error("cannot read upload receipts");
            std::string receiptLine;
            while (std::getline(receiptInput, receiptLine)) delivered.insert(receiptLine);
            if (receiptInput.bad()) throw std::runtime_error("cannot read upload receipts");
        }
    };
    if (startOffset == 0) ensureReceiptsLoaded();

    std::uint64_t lineStart = startOffset;
    std::uint64_t contiguousOffset = startOffset;
    bool contiguous = true;
    auto advanceContiguous = [&](std::string_view scannedLine, std::uint64_t nextOffset) {
        if (!contiguous) return;
        contiguousOffset = nextOffset;
        if (typing) boundary.appendLine(scannedLine);
    };
    auto persistOffset = [&]() -> bool {
        if (offsetsCorrupt || checkpointMismatch ||
            (hadStoredOffset ? contiguousOffset != storedOffset : contiguousOffset > 0)) {
            if (typing) {
                json entry;
                if (!buildTypingCheckpointJson(ledgerFile.get(), identity, contiguousOffset, boundary, entry)) {
                    if (offsets.erase(offsetKey) > 0 || offsetsCorrupt) {
                        saveOffsets(offsetsPath, offsets);
                    }
                    return false;
                }
                offsets[offsetKey] = std::move(entry);
            } else {
                offsets[offsetKey] = contiguousOffset;
            }
            saveOffsets(offsetsPath, offsets);
        }
        return true;
    };

    std::unique_ptr<Upload> upload;
    auto outcome = Result::delivered;
    bool batchSupported = isBatchSupportedForServer(server);
    struct PendingBatchEntry {
        std::string id;
        json payload;
    };
    BatchSizer sizer(kMaxBatchItems, kMaxBatchBytes);
    std::vector<PendingBatchEntry> batch;
    std::unordered_set<std::string> batchIds;
    std::vector<BufferedContiguousLine> bufferedLines;

    auto clearBatch = [&]() {
        batch.clear();
        batchIds.clear();
        bufferedLines.clear();
        sizer.reset();
    };

    auto recordSkippedLine = [&](const std::string& skippedLine, std::uint64_t nextOffset) {
        if (batch.empty()) {
            advanceContiguous(skippedLine, nextOffset);
        } else if (contiguous) {
            bufferedLines.push_back({skippedLine, nextOffset, false, 0});
        }
    };

    auto sendIndividually = [&]() -> Result {
        auto deliverOne = [&](const PendingBatchEntry& item, const std::string* rawLine,
                              std::uint64_t nextOffset) -> Result {
            if (!upload) upload = std::make_unique<Upload>(destination);
            Result result = Result::rejected;
            try {
                result = typing ? upload->sendInput(item.payload) : upload->send(item.payload);
            } catch (const json::exception&) {
                result = Result::rejected;
            }
            if (result == Result::denied || result == Result::retry) return result;
            if (result == Result::delivered) {
                appendLine(receipts, item.id);
                delivered.insert(item.id);
                if (rawLine) advanceContiguous(*rawLine, nextOffset);
            } else {
                outcome = result;
                contiguous = false;
                ensureReceiptsLoaded();
            }
            return Result::delivered;
        };

        if (contiguous) {
            for (const auto& entry : bufferedLines) {
                if (!entry.isItem) {
                    advanceContiguous(entry.line, entry.nextOffset);
                    continue;
                }
                auto result = deliverOne(batch[entry.itemIndex], &entry.line, entry.nextOffset);
                if (result == Result::denied || result == Result::retry) {
                    clearBatch();
                    return result;
                }
            }
        } else {
            for (const auto& item : batch) {
                auto result = deliverOne(item, nullptr, 0);
                if (result == Result::denied || result == Result::retry) {
                    clearBatch();
                    return result;
                }
            }
        }
        clearBatch();
        return Result::delivered;
    };

    auto flushBatch = [&]() -> Result {
        if (batch.empty()) return Result::delivered;
        if (!batchSupported) return sendIndividually();

        if (!upload) upload = std::make_unique<Upload>(destination);
        std::vector<json> payloads;
        std::vector<std::string> ids;
        payloads.reserve(batch.size());
        ids.reserve(batch.size());
        for (const auto& item : batch) {
            payloads.push_back(item.payload);
            ids.push_back(item.id);
        }

        BatchSendResult batchRes;
        try {
            batchRes = typing ? upload->sendInputBatch(payloads, ids) : upload->sendVoiceBatch(payloads, ids);
        } catch (const json::exception&) {
            batchRes = {Result::rejected, false};
        }

        if (batchRes.fallbackToSingle) {
            markBatchUnsupportedForServer(server);
            batchSupported = false;
            return sendIndividually();
        }
        if (batchRes.result == Result::denied || batchRes.result == Result::retry) {
            return batchRes.result;
        }
        if (batchRes.result == Result::delivered) {
            appendLines(receipts, ids);
            for (const auto& id : ids) delivered.insert(id);
            if (contiguous) {
                for (const auto& entry : bufferedLines) {
                    advanceContiguous(entry.line, entry.nextOffset);
                }
            }
            clearBatch();
            return Result::delivered;
        }
        if (batch.size() > 1) return sendIndividually();
        outcome = batchRes.result;
        contiguous = false;
        ensureReceiptsLoaded();
        clearBatch();
        return Result::delivered;
    };

    std::string line;
    while (reader.nextLine(line)) {
        const std::uint64_t nextOffset = lineStart + line.size() + 1;
        lineStart = nextOffset;

        if (!delivered.empty()) {
            const auto fastId = typing ? extractEventId(line) : extractSessionId(line);
            if (fastId && delivered.contains(*fastId)) {
                recordSkippedLine(line, nextOffset);
                continue;
            }
        }

        const auto bundle = json::parse(line, nullptr, false);
        if (bundle.is_discarded()) {
            auto flushRes = flushBatch();
            if (flushRes == Result::denied || flushRes == Result::retry) {
                persistOffset();
                return flushRes;
            }
            outcome = Result::rejected;
            contiguous = false;
            ensureReceiptsLoaded();
            continue;
        }
        if (!bundle.contains("sync_server") || bundle["sync_server"] != server) {
            recordSkippedLine(line, nextOffset);
            continue;
        }
        try {
            const auto id = (typing ? bundle.at("event_id") : bundle.at("session").at("session_id")).get<std::string>();
            if (delivered.contains(id) || batchIds.contains(id)) {
                recordSkippedLine(line, nextOffset);
                continue;
            }
            if (typing) {
                bool eligible = bundle.at("event_type") == "candidate_accepted";
                if (eligible) {
                    const auto& payload = bundle.at("payload");
                    if (payload.at("kind") == "english") {
                        eligible = typing->english && bundle.at("language") == "en-US" &&
                                   payload.at("candidate") != payload.at("input");
                    } else {
                        eligible = typing->pinyin && bundle.at("language") == "zh-CN";
                    }
                }
                if (!eligible) {
                    recordSkippedLine(line, nextOffset);
                    continue;
                }
            }

            if (sizer.wouldExceed(line.size())) {
                auto flushRes = flushBatch();
                if (flushRes == Result::denied || flushRes == Result::retry) {
                    persistOffset();
                    return flushRes;
                }
            }
            const std::size_t itemIndex = batch.size();
            batch.push_back({id, bundle});
            batchIds.insert(id);
            sizer.add(line.size());
            if (contiguous) {
                bufferedLines.push_back({line, nextOffset, true, itemIndex});
            }
            if (!batchSupported || sizer.full()) {
                auto flushRes = flushBatch();
                if (flushRes == Result::denied || flushRes == Result::retry) {
                    persistOffset();
                    return flushRes;
                }
            }
        } catch (const json::exception&) {
            auto flushRes = flushBatch();
            if (flushRes == Result::denied || flushRes == Result::retry) {
                persistOffset();
                return flushRes;
            }
            outcome = Result::rejected;
            contiguous = false;
            ensureReceiptsLoaded();
        }
    }
    if (reader.bad()) throw std::runtime_error("cannot read voice record");
    auto tailRes = flushBatch();
    if (tailRes == Result::denied || tailRes == Result::retry) {
        persistOffset();
        return tailRes;
    }
    if (!persistOffset() && outcome == Result::delivered) return Result::retry;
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
    LedgerProbe previousProbe{};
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
        if (settings.pinyin || settings.english) {
            const auto probe = probeLedger(ledger);
            if (probe.valid && (probe != previousProbe || (retry && now >= retry))) {
                previousProbe = probe;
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
    if (token.find_first_of(L"\r\n") != std::wstring::npos) {
        throw VoiceError(ErrorCode::config_invalid, "invalid API token");
    }
    Endpoint checked(server);
}

std::string saveRecording(const Destination& destination, const std::string& app, const VoiceModel& model,
                          const std::string& started, const std::string& finished,
                          const std::string& transcript, const std::string& corrected) {
    const auto folder = localFolder();
    fs::create_directories(folder);
    const auto id = guid();
    json session{
        {"session_id", id}, {"device_id", deviceId(folder / "voice-device.id")}, {"platform", "windows"},
        {"app_id", app}, {"language", "zh-CN"}, {"started_at", started}, {"model_id", model.id}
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
