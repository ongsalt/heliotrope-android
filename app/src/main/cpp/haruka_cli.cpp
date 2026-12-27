#include "haruka_engine.h"

#include <sys/resource.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <numeric>
#include <string>
#include <vector>

namespace {

bool loadPpmAsRgba(const std::string& path, std::vector<uint8_t>& rgba, int& w, int& h, std::string& err) {
  std::ifstream ifs(path, std::ios::binary);
  if (!ifs) { err = "cannot open PPM: " + path; return false; }
  std::string magic;
  ifs >> magic;
  if (magic != "P6") { err = "only binary P6 PPM supported"; return false; }
  auto skipComments = [&]() {
    char c;
    while (ifs >> std::ws && ifs.peek() == '#') {
      while (ifs.get(c) && c != '\n') {}
    }
  };
  skipComments();
  int maxVal = 0;
  ifs >> w;
  skipComments();
  ifs >> h;
  skipComments();
  ifs >> maxVal;
  ifs.get(); // single whitespace char after maxVal
  if (w <= 0 || h <= 0 || maxVal != 255) { err = "invalid PPM header"; return false; }
  std::vector<uint8_t> rgb(static_cast<size_t>(w) * h * 3);
  ifs.read(reinterpret_cast<char*>(rgb.data()), static_cast<std::streamsize>(rgb.size()));
  if (!ifs) { err = "truncated PPM data"; return false; }
  rgba.resize(static_cast<size_t>(w) * h * 4);
  for (size_t i = 0; i < static_cast<size_t>(w) * h; i++) {
    rgba[i * 4] = rgb[i * 3];
    rgba[i * 4 + 1] = rgb[i * 3 + 1];
    rgba[i * 4 + 2] = rgb[i * 3 + 2];
    rgba[i * 4 + 3] = 255;
  }
  return true;
}

bool loadRawRgba(const std::string& path, int w, int h, std::vector<uint8_t>& rgba, std::string& err) {
  std::ifstream ifs(path, std::ios::binary);
  if (!ifs) { err = "cannot open raw RGBA: " + path; return false; }
  rgba.resize(static_cast<size_t>(w) * h * 4);
  ifs.read(reinterpret_cast<char*>(rgba.data()), static_cast<std::streamsize>(rgba.size()));
  if (!ifs) { err = "truncated raw RGBA data"; return false; }
  return true;
}

void generateTestPattern(int w, int h, std::vector<uint8_t>& rgba) {
  rgba.resize(static_cast<size_t>(w) * h * 4);
  for (int y = 0; y < h; y++) {
    for (int x = 0; x < w; x++) {
      size_t i = (static_cast<size_t>(y) * w + x) * 4;
      rgba[i] = static_cast<uint8_t>((x * 255) / std::max(1, w - 1));
      rgba[i + 1] = static_cast<uint8_t>((y * 255) / std::max(1, h - 1));
      rgba[i + 2] = static_cast<uint8_t>(((x + y) * 127) / std::max(1, w + h - 2));
      rgba[i + 3] = 255;
    }
  }
}

long peakRssKb() {
  struct rusage ru {};
  getrusage(RUSAGE_SELF, &ru);
  return ru.ru_maxrss;
}

} // namespace

int main(int argc, char** argv) {
  std::string modelDir;
  std::string ppmPath;
  std::string rgbaPath;
  std::string dumpProbsPath;
  int rawW = 0, rawH = 0;
  int iters = 5;
  int topK = 20;
  haruka::HarukaOptions opts;

  for (int i = 1; i < argc; i++) {
    std::string arg = argv[i];
    auto next = [&]() -> std::string {
      if (i + 1 >= argc) { std::fprintf(stderr, "missing value for %s\n", arg.c_str()); std::exit(2); }
      return argv[++i];
    };
    if (arg == "--model") modelDir = next();
    else if (arg == "--ppm") ppmPath = next();
    else if (arg == "--rgba") rgbaPath = next();
    else if (arg == "--w") rawW = std::stoi(next());
    else if (arg == "--h") rawH = std::stoi(next());
    else if (arg == "--iters") iters = std::stoi(next());
    else if (arg == "--chunks") opts.blocksPerChunk = std::stoi(next());
    else if (arg == "--cache") opts.vk.pipelineCachePath = next();
    else if (arg == "--dump-probs") dumpProbsPath = next();
    else if (arg == "--top") topK = std::stoi(next());
    else if (arg == "--queue") opts.vk.forceMainQueue = (next() == "main");
    else if (arg == "--priority") opts.vk.lowGlobalPriority = (next() == "low");
    else if (arg == "--profile") opts.enableProfiling = true;
    else if (arg == "--validate") opts.vk.enableValidation = true;
    else if (arg == "--cpu-pre") opts.useCpuPreprocess = true;
    else {
      std::fprintf(stderr, "unknown arg: %s\n", arg.c_str());
      return 2;
    }
  }

  if (modelDir.empty()) {
    std::fprintf(stderr,
                 "usage: haruka_cli --model <dir> [--ppm img.ppm | --rgba img.rgba --w W --h H] "
                 "[--iters N] [--chunks B] [--cache path] [--queue auto|main] [--priority default|low] "
                 "[--profile] [--validate] [--dump-probs out.f32] [--top K]\n");
    return 2;
  }

  std::vector<uint8_t> rgba;
  int imgW = 448, imgH = 448;
  std::string err;
  if (!ppmPath.empty()) {
    if (!loadPpmAsRgba(ppmPath, rgba, imgW, imgH, err)) {
      std::fprintf(stderr, "error: %s\n", err.c_str());
      return 1;
    }
  } else if (!rgbaPath.empty()) {
    imgW = rawW;
    imgH = rawH;
    if (imgW <= 0 || imgH <= 0 || !loadRawRgba(rgbaPath, imgW, imgH, rgba, err)) {
      std::fprintf(stderr, "error: %s\n", err.empty() ? "invalid --w/--h" : err.c_str());
      return 1;
    }
  } else {
    generateTestPattern(imgW, imgH, rgba);
  }

  haruka::HarukaEngine engine;
  haruka::HarukaLoadStats lstats;
  if (!engine.load(modelDir, opts, lstats, err)) {
    std::fprintf(stderr, "LOAD FAILED: %s\n", err.c_str());
    return 1;
  }

  const auto& vk = engine.vk();
  std::printf("=== Vulkan Device ===\n");
  std::printf("Device: %s\n", vk.deviceName.c_str());
  std::printf("Driver: %s (%s)\n", vk.driverName.c_str(), vk.driverInfo.c_str());
  std::printf("API: %u.%u.%u | subgroup=%u (min=%u max=%u force64=%d)\n",
              VK_API_VERSION_MAJOR(vk.apiVersion),
              VK_API_VERSION_MINOR(vk.apiVersion),
              VK_API_VERSION_PATCH(vk.apiVersion),
              vk.subgroupSize, vk.minSubgroupSize, vk.maxSubgroupSize, vk.canForceSubgroup64 ? 1 : 0);
  std::printf("Queue: fam=%u dedicated_compute=%d low_priority=%d | blocks_per_chunk=%d\n",
              vk.queueFamilyIndex, vk.usingDedicatedComputeQueue ? 1 : 0,
              vk.usingLowPriority ? 1 : 0, opts.blocksPerChunk);
  std::printf("Arenas: weights=%.1f MB | activations=%.1f MB | io=%.1f MB\n",
              lstats.weightsArenaBytes / (1024.0 * 1024.0),
              lstats.activationsArenaBytes / (1024.0 * 1024.0),
              lstats.ioArenaBytes / (1024.0 * 1024.0));
  std::printf("=== Load Stats ===\n");
  std::printf("vkInit=%.1f ms | config=%.1f ms | pipelines=%.1f ms (cacheHit=%d) | gunzip=%.1f ms | upload+dequant=%.1f ms | TOTAL=%.1f ms\n",
              lstats.initVkMs, lstats.parseConfigMs, lstats.createPipelinesMs,
              lstats.pipelineCacheHit ? 1 : 0,
              lstats.gunzipMs, lstats.uploadAndDequantMs, lstats.totalLoadMs);

  std::vector<float> probs;
  std::vector<haruka::HarukaRunStats> runs;
  for (int i = 0; i < iters; i++) {
    haruka::HarukaRunStats rs;
    if (!engine.runRgba(rgba.data(), imgW, imgH, probs, rs, err)) {
      std::fprintf(stderr, "RUN %d FAILED: %s\n", i, err.c_str());
      return 1;
    }
    runs.push_back(rs);
    std::printf("iter %d: total=%.2f ms (pre=%.2f [up=%.2f gpu=%.2f], gpuWall=%.2f, read=%.2f)",
                i, rs.totalMs, rs.preprocessMs, rs.preprocessUploadMs, rs.preprocessGpuMs,
                rs.gpuSubmitWaitMs, rs.readbackMs);
    if (opts.enableProfiling && rs.gpuTotalMs > 0.0) {
      std::printf(" | GPU ts: total=%.2f (patch=%.2f, blocks=%.2f, pool=%.2f, head=%.2f)",
                  rs.gpuTotalMs, rs.gpuPatchAndEarlyMs, rs.gpuBlocksMs, rs.gpuPoolMs, rs.gpuHeadMs);
    }
    std::printf("\n");
  }

  if (iters > 1) {
    double sum = 0.0, best = 1e30;
    for (int i = 1; i < iters; i++) {
      sum += runs[i].totalMs;
      best = std::min(best, runs[i].totalMs);
    }
    std::printf("Warm avg (iters 1..%d): %.2f ms | best: %.2f ms\n",
                iters - 1, sum / (iters - 1), best);
    if (runs.back().chunkWallMs.size() > 1) {
      std::printf("Last iter chunk wall ms:");
      for (double c : runs.back().chunkWallMs) std::printf(" %.2f", c);
      std::printf("\n");
    }
  }

  int nanCount = 0, infCount = 0;
  for (float p : probs) {
    if (std::isnan(p)) nanCount++;
    if (std::isinf(p)) infCount++;
  }
  std::printf("Health: tags=%zu NaN=%d Inf=%d | peakRSS=%.1f MB\n",
              probs.size(), nanCount, infCount, peakRssKb() / 1024.0);

  if (!dumpProbsPath.empty()) {
    std::ofstream ofs(dumpProbsPath, std::ios::binary | std::ios::trunc);
    if (ofs) {
      ofs.write(reinterpret_cast<const char*>(probs.data()),
                static_cast<std::streamsize>(probs.size() * sizeof(float)));
    }
  }

  std::vector<int> idx(probs.size());
  std::iota(idx.begin(), idx.end(), 0);
  int show = std::min(topK, static_cast<int>(idx.size()));
  std::partial_sort(idx.begin(), idx.begin() + show, idx.end(),
                    [&](int a, int b) { return probs[a] > probs[b]; });
  std::printf("=== Top %d Tags (img %dx%d) ===\n", show, imgW, imgH);
  const auto& cfg = engine.config();
  for (int i = 0; i < show; i++) {
    int id = idx[i];
    int cat = id < static_cast<int>(cfg.categories.size()) ? cfg.categories[id] : -1;
    std::printf("%2d. [c=%d] %-35s %.6f\n", i + 1, cat, cfg.tags[id].c_str(), probs[id]);
  }

  return (nanCount == 0 && infCount == 0) ? 0 : 1;
}
