#include "safetensors.h"
#include "json_min.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>

#include <cstring>
#include <stdexcept>

namespace haruka {

SafetensorsFile::~SafetensorsFile() {
  if (map_ && map_ != MAP_FAILED) {
    munmap(map_, fileSize_);
  }
  if (fd_ >= 0) {
    close(fd_);
  }
}

bool SafetensorsFile::open(const std::string& path, std::string& err) {
  fd_ = ::open(path.c_str(), O_RDONLY);
  if (fd_ < 0) {
    err = "failed to open safetensors: " + path;
    return false;
  }
  struct stat st {};
  if (fstat(fd_, &st) != 0 || st.st_size < 8) {
    err = "invalid safetensors file size: " + path;
    return false;
  }
  fileSize_ = static_cast<size_t>(st.st_size);
  void* ptr = mmap(nullptr, fileSize_, PROT_READ, MAP_PRIVATE, fd_, 0);
  if (ptr == MAP_FAILED) {
    err = "mmap failed: " + path;
    return false;
  }
  map_ = static_cast<uint8_t*>(ptr);

  uint64_t headerLen = 0;
  std::memcpy(&headerLen, map_, 8);
  if (headerLen == 0 || 8 + headerLen > fileSize_) {
    err = "corrupt safetensors header length";
    return false;
  }

  JsonValue header;
  if (!parseJson(reinterpret_cast<const char*>(map_ + 8), static_cast<size_t>(headerLen), header, err)) {
    err = "safetensors header JSON error: " + err;
    return false;
  }
  if (!header.isObject()) {
    err = "safetensors header is not an object";
    return false;
  }

  const size_t dataStart = 8 + static_cast<size_t>(headerLen);
  for (const auto& kv : header.objVal) {
    if (kv.first == "__metadata__") continue;
    const auto& obj = kv.second;
    if (!obj.isObject()) continue;
    TensorView tv;
    tv.dtype = obj.at("dtype").asString();
    const auto& shapeArr = obj.at("shape").arrVal;
    tv.shape.reserve(shapeArr.size());
    for (const auto& d : shapeArr) tv.shape.push_back(d.asInt64());
    const auto& offs = obj.at("data_offsets").arrVal;
    if (offs.size() != 2) {
      err = "invalid data_offsets for " + kv.first;
      return false;
    }
    const size_t a = static_cast<size_t>(offs[0].asInt64());
    const size_t b = static_cast<size_t>(offs[1].asInt64());
    if (b < a || dataStart + b > fileSize_) {
      err = "out-of-bounds tensor offsets for " + kv.first;
      return false;
    }
    tv.data = map_ + dataStart + a;
    tv.byteSize = b - a;
    tensors_.emplace(kv.first, std::move(tv));
  }
  return true;
}

const TensorView* SafetensorsFile::find(const std::string& name) const {
  auto it = tensors_.find(name);
  return it == tensors_.end() ? nullptr : &it->second;
}

const TensorView& SafetensorsFile::get(const std::string& name) const {
  auto* tv = find(name);
  if (!tv) throw std::runtime_error("missing tensor: " + name);
  return *tv;
}

bool gunzipBytes(const uint8_t* src, size_t srcLen, std::vector<uint8_t>& out, std::string& err,
                 size_t expectedSize) {
  z_stream zs {};
  if (inflateInit2(&zs, 16 + MAX_WBITS) != Z_OK) {
    err = "inflateInit2 failed";
    return false;
  }
  zs.next_in = const_cast<Bytef*>(src);
  zs.avail_in = static_cast<uInt>(srcLen);

  if (expectedSize > 0) {
    out.resize(expectedSize);
    zs.next_out = out.data();
    zs.avail_out = static_cast<uInt>(expectedSize);
    int rc = inflate(&zs, Z_FINISH);
    size_t produced = zs.total_out;
    inflateEnd(&zs);
    if (rc == Z_STREAM_END && produced == expectedSize) return true;
    // Fallback to streaming if size hint didn't match.
    out.clear();
    zs = {};
    if (inflateInit2(&zs, 16 + MAX_WBITS) != Z_OK) {
      err = "inflateInit2 retry failed";
      return false;
    }
    zs.next_in = const_cast<Bytef*>(src);
    zs.avail_in = static_cast<uInt>(srcLen);
  }

  out.clear();
  uint8_t tmp[65536];
  int rc = Z_OK;
  while (rc == Z_OK) {
    zs.next_out = tmp;
    zs.avail_out = sizeof(tmp);
    rc = inflate(&zs, 0);
    if (out.size() < zs.total_out) {
      out.insert(out.end(), tmp, tmp + (zs.total_out - out.size()));
    }
  }
  inflateEnd(&zs);
  if (rc != Z_STREAM_END) {
    err = "gzip inflate failed (code " + std::to_string(rc) + ")";
    return false;
  }
  return true;
}

float halfToFloat(uint16_t h) {
  uint32_t s = (h & 0x8000u) << 16;
  uint32_t e = (h >> 10) & 0x1Fu;
  uint32_t f = h & 0x3FFu;
  uint32_t bits = 0;
  if (e == 0) {
    if (f == 0) {
      bits = s;
    } else {
      e = 1;
      while ((f & 0x400u) == 0) {
        f <<= 1;
        --e;
      }
      f &= 0x3FFu;
      bits = s | ((e + (127 - 15)) << 23) | (f << 13);
    }
  } else if (e == 31) {
    bits = s | 0x7F800000u | (f << 13);
  } else {
    bits = s | ((e + (127 - 15)) << 23) | (f << 13);
  }
  float out;
  std::memcpy(&out, &bits, 4);
  return out;
}

uint16_t floatToHalf(float x) {
  uint32_t f = 0;
  std::memcpy(&f, &x, 4);
  uint32_t s = (f >> 16) & 0x8000u;
  int32_t e = static_cast<int32_t>((f >> 23) & 0xFFu) - 127 + 15;
  uint32_t m = f & 0x7FFFFFu;
  if (e <= 0) {
    if (e < -10) return static_cast<uint16_t>(s);
    m = (m | 0x800000u) >> (1 - e);
    return static_cast<uint16_t>(s | ((m + 0x1000u) >> 13));
  }
  if (e >= 31) {
    if ((f & 0x7FFFFFFFu) > 0x7F800000u) return static_cast<uint16_t>(s | 0x7E00u);
    return static_cast<uint16_t>(s | 0x7C00u);
  }
  return static_cast<uint16_t>(s | (static_cast<uint32_t>(e) << 10) | ((m + 0x1000u) >> 13));
}

} // namespace haruka
