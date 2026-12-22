#pragma once

#include <cstddef>
#include <functional>

namespace jizhu::voice {

enum class Control { listen, stop, cancel };

bool captureMicrophone(const std::function<Control()>& control,
                       const std::function<void()>& ready,
                       const std::function<void(const char*, std::size_t)>& audio);

}  // namespace jizhu::voice
