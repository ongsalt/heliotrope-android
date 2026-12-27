#pragma once

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace haruka {

struct TensorView {
  std::string dtype;
  std::vector<int64_t> shape;
  const uint8_t* data = nullptr;
  size_t byteSize = 0;

  size_t elementCount() const {
    size_t n = 1;
    for (int64_t s : shape) n *= static_cast<size_t>(s);
    return n;
  }
};

class SafetensorsFile {
 public:
  SafetensorsFile() = default;
  ~SafetensorsFile();
  SafetensorsFile(const SafetensorsFile&) = delete;
  SafetensorsFile& operator=(const SafetensorsFile&) = delete;

  bool open(const std::string& path, std::string& err);
  const TensorView* find(const std::string& name) const;
  const TensorView& get(const std::string& name) const;

 private:
  int fd_ = -1;
  uint8_t* map_ = nullptr;
  size_t fileSize_ = 0;
  std::unordered_map<std::string, TensorView> tensors_;
};

// Decompress gzip bytes into out. If expectedSize > 0, reserves/validates size.
bool gunzipBytes(const uint8_t* src, size_t srcLen, std::vector<uint8_t>& out, std::string& err,
                 size_t expectedSize = 0);

// IEEE-754 binary16 <-> float32 helpers.
float halfToFloat(uint16_t h);
uint16_t floatToHalf(float f);

} // namespace haruka
