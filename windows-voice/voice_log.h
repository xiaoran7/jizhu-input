#pragma once

#include "input_settings.h"

namespace jizhu::voice {

std::string utf8(const std::wstring& text);
using jizhu::environment;
using jizhu::serverAddress;
std::string timestamp();

struct Destination {
    std::wstring server;
    std::wstring token;

    void validate() const;
};

struct VoiceModel {
    std::string id;
    std::string version;
};

std::string saveRecording(const Destination& destination, const std::string& app, const VoiceModel& model,
                          const std::string& started, const std::string& finished,
                          const std::string& transcript, const std::string& corrected);

bool syncPending(const Destination& destination, bool background);
void inputWorker(const std::wstring& device);

}  // namespace jizhu::voice
