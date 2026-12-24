#pragma once

#include <windows.h>
#include <filesystem>
#include <fstream>
#include <stdexcept>
#include <string>

namespace jizhu {
inline std::string guid() {
    GUID id{};
    if (FAILED(CoCreateGuid(&id))) throw std::runtime_error("cannot create id");
    wchar_t value[40]{};
    StringFromGUID2(id, value, std::size(value));
    return std::string(value, value + 38);
}

inline void appendLine(const std::filesystem::path& path, const std::string& line) {
    // One append per record, including its newline, even with several TSF hosts.
    const std::string data = line + '\n';
    HANDLE file = CreateFileW(path.c_str(), FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE,
                              nullptr, OPEN_ALWAYS, FILE_FLAG_WRITE_THROUGH, nullptr);
    if (file == INVALID_HANDLE_VALUE) throw std::runtime_error("cannot open ledger");
    DWORD written = 0;
    bool ok = WriteFile(file, data.data(), data.size(), &written, nullptr) && written == data.size();
    CloseHandle(file);
    if (!ok) throw std::runtime_error("cannot append record");
}

inline std::string deviceId(const std::filesystem::path& path) {
    if (!std::filesystem::exists(path)) {
        const auto id = guid();
        const auto temp = path.parent_path() / (id + ".tmp");
        appendLine(temp, id);
        if (MoveFileW(temp.c_str(), path.c_str())) return id;
        const auto error = GetLastError();
        std::filesystem::remove(temp);
        if (error != ERROR_ALREADY_EXISTS) throw std::runtime_error("cannot save device id");
    }
    std::ifstream input(path);
    std::string id;
    if (!std::getline(input, id) || id.size() != 38 || id.front() != '{' || id.back() != '}' ||
        id.find_first_not_of("{}0123456789ABCDEFabcdef-") != std::string::npos) {
        throw std::runtime_error("invalid device id");
    }
    return id;
}

}  // namespace jizhu
