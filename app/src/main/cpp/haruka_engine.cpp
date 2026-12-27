#include "haruka_engine.h"

#include "bicubic.h"
#include "json_min.h"
#include "safetensors.h"

// Generated embedded SPIR-V headers (compiled by glslc at build time).
#include "attention.spv.h"
#include "bicubic.spv.h"
#include "dequant.spv.h"
#include "head_gemv.spv.h"
#include "layernorm.spv.h"
#include "matmul.spv.h"
#include "pool_mid.spv.h"
#include "pool_tail.spv.h"
#include "slot_gather.spv.h"
#include "slot_logits.spv.h"
#include "swiglu_norm.spv.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <future>
#include <mutex>
#include <stdexcept>
#include <thread>

namespace haruka {

namespace {

using Clock = std::chrono::steady_clock;

double msSince(Clock::time_point t0) {
  return std::chrono::duration<double, std::milli>(Clock::now() - t0).count();
}

constexpr float kEps = 1e-6f;
constexpr uint32_t kTileBM = 32;
constexpr uint32_t kTileBN = 64;
constexpr uint32_t kTileBK = 16;

struct DequantPC {
  uint64_t p0, p1, p2, p3;
  uint64_t step;
  uint64_t outW;
  uint32_t rows, cols, totalWords, stepRowOffset;
};

struct MatmulPC {
  uint64_t A, WT, bias, C, rope;
  uint32_t M, N, K, heads, dim;
};

struct AttentionPC {
  uint64_t qkv, outA;
  uint32_t M, H;
};

struct LayerNormPC {
  uint64_t x, w, b, y;
  uint32_t dim;
  float eps;
};

struct SwigluPC {
  uint64_t gx, w, b, y;
  uint32_t hidden;
  float eps;
};

struct SlotLogitsPC {
  uint64_t kv, queries, qbias, attn;
  uint32_t N, D, Hp, Q;
};

struct SlotGatherPC {
  uint64_t kv, attn, z, mass;
  uint32_t N, D, Hp, Q;
};

struct PoolMidPC {
  uint64_t z, qchild, nw, nb, parent, qleaf;
  uint32_t D, C, Q;
};

struct PoolTailPC {
  uint64_t parent, zc, mass, nw, nb, lw, lb, leaf;
  uint32_t D, Hp, Q, E;
};

struct HeadPC {
  uint64_t W, x, b, probs;
  uint32_t rows, K, row0;
};

struct BicubicPC {
  uint64_t src, kk, bounds, dst;
  uint32_t outW, outH;
  int32_t top, left, regH, regW;
  uint32_t ksize, srcW, row0, patchSize, grid, kpad;
};

std::vector<float> buildRopeTable(int grid, int refGrid, int headDim) {
  const int N = grid * grid + 1;
  const int half = headDim / 2;
  const int nb = headDim / 4;
  std::vector<float> cs(static_cast<size_t>(N) * half * 2);
  for (int n = 0; n < N; n++) {
    for (int b = 0; b < half; b++) {
      float ang = 0.0f;
      if (n > 0) {
        const float gy = static_cast<float>((n - 1) / grid);
        const float gx = static_cast<float>((n - 1) % grid);
        const float expVal = static_cast<float>(b % nb) / static_cast<float>(nb);
        const float band = 1.0f / std::pow(10000.0f, expVal);
        const float pos = ((b < nb ? gy : gx) / static_cast<float>(grid)) * static_cast<float>(refGrid);
        ang = pos * band;
      }
      const size_t idx = (static_cast<size_t>(n) * half + b) * 2;
      cs[idx] = std::cos(ang);
      cs[idx + 1] = std::sin(ang);
    }
  }
  return cs;
}

std::vector<uint16_t> copyHalves(const TensorView& tv) {
  if (tv.dtype != "F16") throw std::runtime_error("expected F16 tensor, got " + tv.dtype);
  std::vector<uint16_t> out(tv.byteSize / 2);
  std::memcpy(out.data(), tv.data, out.size() * 2);
  return out;
}

std::vector<float> toFloat32Vec(const TensorView& tv) {
  auto h = copyHalves(tv);
  std::vector<float> out(h.size());
  for (size_t i = 0; i < h.size(); i++) out[i] = halfToFloat(h[i]);
  return out;
}

VkSpecializationInfo makeSpec(const std::vector<uint32_t>& vals,
                              std::vector<VkSpecializationMapEntry>& entries) {
  entries.resize(vals.size());
  for (size_t i = 0; i < vals.size(); i++) {
    entries[i].constantID = static_cast<uint32_t>(i);
    entries[i].offset = static_cast<uint32_t>(i * sizeof(uint32_t));
    entries[i].size = sizeof(uint32_t);
  }
  VkSpecializationInfo si{};
  si.mapEntryCount = static_cast<uint32_t>(entries.size());
  si.pMapEntries = entries.data();
  si.dataSize = vals.size() * sizeof(uint32_t);
  si.pData = vals.data();
  return si;
}

} // namespace

HarukaEngine::~HarukaEngine() {
  destroy();
}

void HarukaEngine::destroy() {
  if (vk_.device != VK_NULL_HANDLE) {
    vkDeviceWaitIdle(vk_.device);
    if (queryPool_ != VK_NULL_HANDLE) {
      vkDestroyQueryPool(vk_.device, queryPool_, nullptr);
      queryPool_ = VK_NULL_HANDLE;
    }
    for (auto& c : chunks_) {
      if (c.cmd != VK_NULL_HANDLE) vkFreeCommandBuffers(vk_.device, vk_.cmdPool, 1, &c.cmd);
    }
    chunks_.clear();

    auto destroyPipe = [&](VkPipeline& p) {
      if (p != VK_NULL_HANDLE) { vkDestroyPipeline(vk_.device, p, nullptr); p = VK_NULL_HANDLE; }
    };
    for (int t = 0; t < 2; t++) for (int p = 0; p < 4; p++) destroyPipe(dequantPipe_[t][p]);
    for (int e = 0; e < 4; e++) destroyPipe(matmulPipe_[e]);
    destroyPipe(attnPipe_);
    destroyPipe(lnPipe_[0]);
    destroyPipe(lnPipe_[1]);
    destroyPipe(swigluPipe_);
    destroyPipe(slotLogitsPipe_);
    destroyPipe(slotGatherPipe_);
    destroyPipe(poolMidPipe_);
    destroyPipe(poolTailPipe_);
    destroyPipe(headPipe_);
    for (int a = 0; a < 2; a++)
      for (int tp = 0; tp < 2; tp++)
        for (int fr = 0; fr < 2; fr++)
          destroyPipe(bicubicPipe_[a][tp][fr]);

    auto destroyLayout = [&](VkPipelineLayout& l) {
      if (l != VK_NULL_HANDLE) { vkDestroyPipelineLayout(vk_.device, l, nullptr); l = VK_NULL_HANDLE; }
    };
    destroyLayout(dequantLayout_);
    destroyLayout(matmulLayout_);
    destroyLayout(attnLayout_);
    destroyLayout(lnLayout_);
    destroyLayout(swigluLayout_);
    destroyLayout(slotLogitsLayout_);
    destroyLayout(slotGatherLayout_);
    destroyLayout(poolMidLayout_);
    destroyLayout(poolTailLayout_);
    destroyLayout(headLayout_);
    destroyLayout(bicubicLayout_);

    for (auto m : modules_) vkDestroyShaderModule(vk_.device, m, nullptr);
    modules_.clear();

    vk_.destroyArena(preScratchArena_);
    vk_.destroyArena(preSrcArena_);
    vk_.destroyArena(ioArena_);
    vk_.destroyArena(actArena_);
    vk_.destroyArena(weightsArena_);
  }
  vk_.destroy();
}

bool HarukaEngine::loadConfig(const std::string& path, std::string& err) {
  JsonValue root;
  if (!parseJsonFile(path, root, err)) return false;
  try {
    const auto& m = root.at("model");
    if (m.at("architecture").asString() != "haruka-eva02-tree") {
      err = "unsupported architecture: " + m.at("architecture").asString();
      return false;
    }
    if (auto* n = m.find("name")) cfg_.name = n->asString();
    else cfg_.name = "Haruka Tagger";
    cfg_.imgSize = m.at("img_size").asInt();
    cfg_.patchSize = m.at("patch_size").asInt();
    cfg_.dim = m.at("dim").asInt();
    cfg_.heads = m.at("heads").asInt();
    cfg_.depth = m.at("depth").asInt();
    cfg_.mlpHidden = m.at("mlp_hidden").asInt();
    cfg_.poolHeads = m.at("pool_heads").asInt();
    cfg_.coarseQueries = m.at("coarse_queries").asInt();
    cfg_.leafQueries = m.at("leaf_queries").asInt();
    cfg_.leafDim = m.at("leaf_dim").asInt();
    cfg_.ropeRefGrid = m.at("rope_ref_grid").asInt();

    const auto& q = root.at("quantization");
    if (q.at("format").asString() != "foidfinder-haruka-rowstep1") {
      err = "unsupported quantization format: " + q.at("format").asString();
      return false;
    }
    for (const auto& kv : q.at("layers").objVal) {
      HarukaConfig::QuantLayer ql;
      const auto& sh = kv.second.at("shape").arrVal;
      ql.rows = static_cast<int>(sh[0].asInt64());
      ql.cols = static_cast<int>(sh[1].asInt64());
      ql.planes = kv.second.at("planes").asInt();
      cfg_.quantLayers.emplace(kv.first, ql);
    }

    const auto& tagsArr = root.at("tags").arrVal;
    cfg_.tags.reserve(tagsArr.size());
    for (const auto& t : tagsArr) cfg_.tags.push_back(t.asString());

    const auto& catsArr = root.at("categories").arrVal;
    cfg_.categories.reserve(catsArr.size());
    for (const auto& c : catsArr) {
      if (c.isString()) {
        const auto& s = c.asString();
        if (s == "artist") cfg_.categories.push_back(1);
        else if (s == "copyright") cfg_.categories.push_back(3);
        else if (s == "character") cfg_.categories.push_back(4);
        else if (s == "meta" || s == "rating" || s == "year") cfg_.categories.push_back(9);
        else cfg_.categories.push_back(0);
      } else {
        cfg_.categories.push_back(c.asInt());
      }
    }

    const auto& thObj = root.at("thresholds").objVal;
    for (const auto& kv : thObj) cfg_.thresholds.emplace(kv.first, kv.second.asDouble());
  } catch (const std::exception& e) {
    err = std::string("config parse error: ") + e.what();
    return false;
  }

  grid_ = cfg_.imgSize / cfg_.patchSize;
  N_ = grid_ * grid_ + 1;
  const int pk = cfg_.patchSize * cfg_.patchSize * 3;
  kpad_ = ((pk + static_cast<int>(kTileBK) - 1) / static_cast<int>(kTileBK)) * static_cast<int>(kTileBK);
  headCols_ = cfg_.leafQueries * cfg_.leafDim;
  return true;
}

bool HarukaEngine::createPipelines(std::string& err) {
  auto addMod = [&](const uint32_t* words, size_t bytes) -> VkShaderModule {
    VkShaderModule m = vk_.createShaderModule(words, bytes, err);
    if (m != VK_NULL_HANDLE) modules_.push_back(m);
    return m;
  };

  VkShaderModule modDequant = addMod(kDequantSpv, kDequantSpv_SIZE);
  VkShaderModule modMatmul = addMod(kMatmulSpv, kMatmulSpv_SIZE);
  VkShaderModule modAttn = addMod(kAttentionSpv, kAttentionSpv_SIZE);
  VkShaderModule modLn = addMod(kLayernormSpv, kLayernormSpv_SIZE);
  VkShaderModule modSwiglu = addMod(kSwigluNormSpv, kSwigluNormSpv_SIZE);
  VkShaderModule modSlotLogits = addMod(kSlotLogitsSpv, kSlotLogitsSpv_SIZE);
  VkShaderModule modSlotGather = addMod(kSlotGatherSpv, kSlotGatherSpv_SIZE);
  VkShaderModule modPoolMid = addMod(kPoolMidSpv, kPoolMidSpv_SIZE);
  VkShaderModule modPoolTail = addMod(kPoolTailSpv, kPoolTailSpv_SIZE);
  VkShaderModule modHead = addMod(kHeadGemvSpv, kHeadGemvSpv_SIZE);
  VkShaderModule modBicubic = addMod(kBicubicSpv, kBicubicSpv_SIZE);
  if (!modDequant || !modMatmul || !modAttn || !modLn || !modSwiglu ||
      !modSlotLogits || !modSlotGather || !modPoolMid || !modPoolTail || !modHead || !modBicubic) {
    return false;
  }

  dequantLayout_ = vk_.createPushConstLayout(sizeof(DequantPC), err);
  matmulLayout_ = vk_.createPushConstLayout(sizeof(MatmulPC), err);
  attnLayout_ = vk_.createPushConstLayout(sizeof(AttentionPC), err);
  lnLayout_ = vk_.createPushConstLayout(sizeof(LayerNormPC), err);
  swigluLayout_ = vk_.createPushConstLayout(sizeof(SwigluPC), err);
  slotLogitsLayout_ = vk_.createPushConstLayout(sizeof(SlotLogitsPC), err);
  slotGatherLayout_ = vk_.createPushConstLayout(sizeof(SlotGatherPC), err);
  poolMidLayout_ = vk_.createPushConstLayout(sizeof(PoolMidPC), err);
  poolTailLayout_ = vk_.createPushConstLayout(sizeof(PoolTailPC), err);
  headLayout_ = vk_.createPushConstLayout(sizeof(HeadPC), err);
  bicubicLayout_ = vk_.createPushConstLayout(sizeof(BicubicPC), err);
  if (!dequantLayout_ || !matmulLayout_ || !attnLayout_ || !lnLayout_ || !swigluLayout_ ||
      !slotLogitsLayout_ || !slotGatherLayout_ || !poolMidLayout_ || !poolTailLayout_ ||
      !headLayout_ || !bicubicLayout_) {
    return false;
  }

  std::vector<VkSpecializationMapEntry> entries;

  for (uint32_t tr = 0; tr < 2; tr++) {
    for (uint32_t np = 1; np <= 4; np++) {
      std::vector<uint32_t> vals = {tr, np};
      auto si = makeSpec(vals, entries);
      dequantPipe_[tr][np - 1] = vk_.createComputePipeline(modDequant, dequantLayout_, &si, false, err);
      if (!dequantPipe_[tr][np - 1]) return false;
    }
  }

  for (uint32_t ep = 0; ep < 4; ep++) {
    std::vector<uint32_t> vals = {ep};
    auto si = makeSpec(vals, entries);
    matmulPipe_[ep] = vk_.createComputePipeline(modMatmul, matmulLayout_, &si, true, err);
    if (!matmulPipe_[ep]) return false;
  }

  attnPipe_ = vk_.createComputePipeline(modAttn, attnLayout_, nullptr, true, err);
  if (!attnPipe_) return false;

  const uint32_t lnPer = static_cast<uint32_t>(cfg_.dim / 4 / 64);
  for (uint32_t mode = 0; mode < 2; mode++) {
    std::vector<uint32_t> vals = {mode, lnPer};
    auto si = makeSpec(vals, entries);
    lnPipe_[mode] = vk_.createComputePipeline(modLn, lnLayout_, &si, true, err);
    if (!lnPipe_[mode]) return false;
  }

  const uint32_t numSg256 = 256u / vk_.subgroupSize;
  {
    std::vector<uint32_t> vals = {static_cast<uint32_t>(cfg_.mlpHidden / 4 / 256), numSg256};
    auto si = makeSpec(vals, entries);
    swigluPipe_ = vk_.createComputePipeline(modSwiglu, swigluLayout_, &si, true, err);
    if (!swigluPipe_) return false;
  }
  {
    std::vector<uint32_t> vals = {
        static_cast<uint32_t>(std::max(cfg_.coarseQueries, cfg_.leafQueries)),
        static_cast<uint32_t>((cfg_.dim / cfg_.poolHeads) / 4)};
    auto si = makeSpec(vals, entries);
    slotLogitsPipe_ = vk_.createComputePipeline(modSlotLogits, slotLogitsLayout_, &si, false, err);
    if (!slotLogitsPipe_) return false;
  }
  slotGatherPipe_ = vk_.createComputePipeline(modSlotGather, slotGatherLayout_, nullptr, false, err);
  if (!slotGatherPipe_) return false;
  {
    std::vector<uint32_t> vals = {static_cast<uint32_t>(cfg_.dim / 256), numSg256};
    auto si = makeSpec(vals, entries);
    poolMidPipe_ = vk_.createComputePipeline(modPoolMid, poolMidLayout_, &si, true, err);
    if (!poolMidPipe_) return false;
  }
  {
    std::vector<uint32_t> vals = {
        static_cast<uint32_t>(cfg_.dim / 256),
        static_cast<uint32_t>(cfg_.dim),
        numSg256};
    auto si = makeSpec(vals, entries);
    poolTailPipe_ = vk_.createComputePipeline(modPoolTail, poolTailLayout_, &si, true, err);
    if (!poolTailPipe_) return false;
  }
  {
    std::vector<uint32_t> vals = {static_cast<uint32_t>(headCols_ / 4), numSg256};
    auto si = makeSpec(vals, entries);
    headPipe_ = vk_.createComputePipeline(modHead, headLayout_, &si, true, err);
    if (!headPipe_) return false;
  }
  {
    const uint32_t combos[5][3] = {
        {0u, 1u, 1u}, // exact imgSize x imgSize 1-pass
        {0u, 0u, 1u}, // pass 0 horizontal
        {1u, 0u, 1u}, // pass 0 vertical
        {1u, 1u, 0u}, // pass 1 vertical
        {0u, 1u, 0u}, // pass 1 horizontal
    };
    for (const auto& c : combos) {
      std::vector<uint32_t> vals = {c[0], c[1], c[2]};
      auto si = makeSpec(vals, entries);
      bicubicPipe_[c[0]][c[1]][c[2]] =
          vk_.createComputePipeline(modBicubic, bicubicLayout_, &si, false, err);
      if (!bicubicPipe_[c[0]][c[1]][c[2]]) return false;
    }
  }

  return true;
}

bool HarukaEngine::load(const std::string& modelDir, const HarukaOptions& opts,
                        HarukaLoadStats& stats, std::string& err) {
  auto tTotal = Clock::now();
  opts_ = opts;

  auto t = Clock::now();
  if (!vk_.init(opts.vk, err)) return false;
  stats.initVkMs = msSince(t);

  t = Clock::now();
  if (!loadConfig(modelDir + "/config.json", err)) return false;
  stats.parseConfigMs = msSince(t);

  t = Clock::now();
  if (!createPipelines(err)) return false;
  stats.createPipelinesMs = msSince(t);
  stats.pipelineCacheHit = vk_.pipelineCacheLoaded;
  if (!opts.vk.pipelineCachePath.empty() && !vk_.pipelineCacheLoaded) {
    std::string cacheErr;
    vk_.savePipelineCache(opts.vk.pipelineCachePath, cacheErr);
  }

  SafetensorsFile st;
  if (!st.open(modelDir + "/model.safetensors", err)) return false;

  // Estimate weights arena size dynamically (all dequantized F16 matrices + static tensors + padding).
  uint64_t weightBytes = 0;
  for (const auto& kv : cfg_.quantLayers) {
    weightBytes += static_cast<uint64_t>(kv.second.rows) * kv.second.cols * 2ull + 512ull;
  }
  // Extra room for biases, norms, cls, patchWT, RoPE, pool tensors.
  weightBytes += 32ull * 1024ull * 1024ull;
  if (!vk_.createArena(weightBytes, false, false, weightsArena_, err)) return false;
  stats.weightsArenaBytes = weightsArena_.capacity;

  // Decompress all quantized layer planes in parallel using std::async.
  struct DecodedLayer {
    std::string name;
    HarukaConfig::QuantLayer spec;
    std::vector<std::vector<uint8_t>> planes;
  };
  std::vector<std::string> layerNames;
  layerNames.reserve(cfg_.quantLayers.size());
  for (const auto& kv : cfg_.quantLayers) layerNames.push_back(kv.first);
  // Put head.weight first so largest decompression starts immediately.
  std::sort(layerNames.begin(), layerNames.end(), [](const std::string& a, const std::string& b) {
    if (a == "head.weight") return true;
    if (b == "head.weight") return false;
    return a < b;
  });

  t = Clock::now();
  std::vector<DecodedLayer> decoded(layerNames.size());
  std::atomic<size_t> nextIdx{0};
  std::atomic<bool> failed{false};
  std::string workerErr;
  std::mutex errMu;
  const unsigned numWorkers = std::min<unsigned>(
      std::max<unsigned>(2, std::thread::hardware_concurrency() / 2), 6);
  std::vector<std::future<void>> workers;
  workers.reserve(numWorkers);
  for (unsigned wi = 0; wi < numWorkers; wi++) {
    workers.push_back(std::async(std::launch::async, [&]() {
      for (;;) {
        if (failed.load()) return;
        size_t i = nextIdx.fetch_add(1);
        if (i >= layerNames.size()) return;
        const auto& name = layerNames[i];
        const auto& spec = cfg_.quantLayers.at(name);
        DecodedLayer dl;
        dl.name = name;
        dl.spec = spec;
        dl.planes.resize(spec.planes);
        const size_t expected = static_cast<size_t>(spec.rows) * spec.cols;
        for (int p = 0; p < spec.planes; p++) {
          const auto* tv = st.find(name + ".plane" + std::to_string(p));
          if (!tv) {
            std::lock_guard<std::mutex> lk(errMu);
            workerErr = "missing plane tensor: " + name + ".plane" + std::to_string(p);
            failed.store(true);
            return;
          }
          std::string gzErr;
          if (!gunzipBytes(tv->data, tv->byteSize, dl.planes[p], gzErr, expected)) {
            std::lock_guard<std::mutex> lk(errMu);
            workerErr = "gunzip failed for " + name + ": " + gzErr;
            failed.store(true);
            return;
          }
        }
        decoded[i] = std::move(dl);
      }
    }));
  }
  for (auto& f : workers) f.get();
  if (failed.load()) {
    err = workerErr;
    return false;
  }
  stats.gunzipMs = msSince(t);

  // Upload static tensors + GPU dequantize all quantized matrices.
  t = Clock::now();
  std::unordered_map<std::string, VkDeviceAddress> deqAddr;

  auto uploadF16 = [&](const std::string& name) -> VkDeviceAddress {
    auto h = copyHalves(st.get(name));
    VkSlice s;
    if (!vk_.uploadInto(weightsArena_, h.data(), h.size() * 2, s, err)) {
      throw std::runtime_error(err);
    }
    return s.addr;
  };
  auto uploadF32FromF16 = [&](const std::string& name) -> VkDeviceAddress {
    auto f = toFloat32Vec(st.get(name));
    VkSlice s;
    if (!vk_.uploadInto(weightsArena_, f.data(), f.size() * 4, s, err)) {
      throw std::runtime_error(err);
    }
    return s.addr;
  };

  try {
    // Dequantize every compressed matrix using a temporary plane buffer arena sized for head.weight.
    // Free each layer's CPU planes immediately after dispatching to keep RSS low.
    for (auto& dl : decoded) {
      const bool isHead = (dl.name == "head.weight");
      const bool transpose = !isHead;
      const uint64_t totalElems = static_cast<uint64_t>(dl.spec.rows) * dl.spec.cols;
      const uint64_t outBytes = totalElems * 2ull;
      VkSlice outSlice = weightsArena_.alloc(outBytes, 256);

      // Upload step tensor (F16) into weightsArena (or reuse temporary).
      VkDeviceAddress stepAddr = uploadF16(dl.name + ".step");

      // Upload planes into a single temporary host-visible arena.
      VkDeviceSize planeArenaBytes = 0;
      for (const auto& p : dl.planes) planeArenaBytes += ((p.size() + 255) & ~size_t(255));
      VkArena planeArena;
      if (!vk_.createArena(planeArenaBytes, true, false, planeArena, err)) {
        throw std::runtime_error(err);
      }
      uint64_t pAddrs[4] = {0, 0, 0, 0};
      for (size_t p = 0; p < dl.planes.size(); p++) {
        VkSlice ps = planeArena.alloc(((dl.planes[p].size() + 3) & ~size_t(3)), 256);
        std::memcpy(ps.mapped, dl.planes[p].data(), dl.planes[p].size());
        pAddrs[p] = ps.addr;
        std::vector<uint8_t>().swap(dl.planes[p]); // free host RAM immediately
      }

      VkCommandBuffer cmd = VK_NULL_HANDLE;
      if (!vk_.beginOneShot(cmd, err)) {
        vk_.destroyArena(planeArena);
        throw std::runtime_error(err);
      }
      VkPipeline pipe = dequantPipe_[transpose ? 1 : 0][dl.spec.planes - 1];
      vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipe);
      DequantPC pc{};
      pc.p0 = pAddrs[0];
      pc.p1 = pAddrs[1];
      pc.p2 = pAddrs[2];
      pc.p3 = pAddrs[3];
      pc.step = stepAddr;
      pc.outW = outSlice.addr;
      pc.rows = static_cast<uint32_t>(dl.spec.rows);
      pc.cols = static_cast<uint32_t>(dl.spec.cols);
      pc.totalWords = static_cast<uint32_t>(totalElems / 4ull);
      pc.stepRowOffset = 0;
      vkCmdPushConstants(cmd, dequantLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
      uint32_t wgTotal = (pc.totalWords + 255u) / 256u;
      uint32_t gx = std::min(wgTotal, 32768u);
      uint32_t gy = (wgTotal + gx - 1u) / gx;
      vkCmdDispatch(cmd, gx, gy, 1);
      bool ok = vk_.endAndWaitOneShot(cmd, err);
      vk_.destroyArena(planeArena);
      if (!ok) throw std::runtime_error(err);

      deqAddr.emplace(dl.name, outSlice.addr);
    }

    // Patch embedding [D, p*p*3] -> transposed & zero-padded to [kpad, D] F16.
    {
      auto pw = copyHalves(st.get("patch_w"));
      const int pk = cfg_.patchSize * cfg_.patchSize * 3;
      std::vector<uint16_t> pwT(static_cast<size_t>(kpad_) * cfg_.dim, 0);
      for (size_t i = 0; i < pw.size(); i++) {
        const size_t r = i / pk;
        const size_t c = i % pk;
        pwT[c * cfg_.dim + r] = pw[i];
      }
      VkSlice s;
      if (!vk_.uploadInto(weightsArena_, pwT.data(), pwT.size() * 2, s, err)) {
        throw std::runtime_error(err);
      }
      patchWT_ = s.addr;
    }

    clsAddr_ = uploadF32FromF16("cls");
    patchB_ = uploadF16("patch_b");

    auto rope = buildRopeTable(grid_, cfg_.ropeRefGrid, cfg_.dim / cfg_.heads);
    {
      VkSlice s;
      if (!vk_.uploadInto(weightsArena_, rope.data(), rope.size() * 4, s, err)) {
        throw std::runtime_error(err);
      }
      ropeAddr_ = s.addr;
    }

    blocks_.resize(cfg_.depth);
    for (int i = 0; i < cfg_.depth; i++) {
      std::string p = "blocks." + std::to_string(i) + ".";
      auto& b = blocks_[i];
      b.norm1W = uploadF16(p + "norm1.weight");
      b.norm1B = uploadF16(p + "norm1.bias");
      b.qkvW = deqAddr.at(p + "qkv.weight");
      b.qkvB = uploadF16(p + "qkv.bias");
      b.projW = deqAddr.at(p + "proj.weight");
      b.projB = uploadF16(p + "proj.bias");
      b.norm2W = uploadF16(p + "norm2.weight");
      b.norm2B = uploadF16(p + "norm2.bias");
      b.fc1W = deqAddr.at(p + "fc1.weight");
      b.fc1B = uploadF16(p + "fc1.bias");
      b.mlpNormW = uploadF16(p + "mlp_norm.weight");
      b.mlpNormB = uploadF16(p + "mlp_norm.bias");
      b.fc2W = deqAddr.at(p + "fc2.weight");
      b.fc2B = uploadF16(p + "fc2.bias");
    }

    normW_ = uploadF16("norm.weight");
    normB_ = uploadF16("norm.bias");
    poolNormW_ = uploadF16("pool.norm.weight");
    poolNormB_ = uploadF16("pool.norm.bias");
    poolKvW_ = deqAddr.at("pool.kv.weight");
    poolKvB_ = uploadF16("pool.kv.bias");
    poolQCoarse_ = uploadF32FromF16("pool.q_coarse");
    poolQCoarseB_ = uploadF32FromF16("pool.q_coarse_bias");
    poolQChild_ = uploadF16("pool.q_child");
    poolQChildB_ = uploadF32FromF16("pool.q_child_bias");
    poolLeafW_ = uploadF16("pool.leaf.weight");
    poolLeafB_ = uploadF16("pool.leaf.bias");

    auto packNorms = [&](const std::string& kind) -> VkDeviceAddress {
      const char* names[3] = {"trunk_norm", "child_q_norm", "leaf_norm"};
      std::vector<uint16_t> all(static_cast<size_t>(3) * cfg_.dim);
      for (int i = 0; i < 3; i++) {
        auto part = copyHalves(st.get(std::string("pool.") + names[i] + "." + kind));
        std::memcpy(all.data() + i * cfg_.dim, part.data(), cfg_.dim * 2);
      }
      VkSlice s;
      if (!vk_.uploadInto(weightsArena_, all.data(), all.size() * 2, s, err)) {
        throw std::runtime_error(err);
      }
      return s.addr;
    };
    poolNormAllW_ = packNorms("weight");
    poolNormAllB_ = packNorms("bias");

    headW_ = deqAddr.at("head.weight");
    headB_ = uploadF16("head.bias");
  } catch (const std::exception& e) {
    err = std::string("weight upload/dequant error: ") + e.what();
    return false;
  }
  stats.uploadAndDequantMs = msSince(t);

  // Allocate IO arena (HOST_VISIBLE | DEVICE_LOCAL on UMA): patches + probs.
  const VkDeviceSize patchesBytes = static_cast<VkDeviceSize>(N_ - 1) * kpad_ * 2;
  const VkDeviceSize probsBytes = static_cast<VkDeviceSize>(cfg_.tags.size()) * 4;
  const VkDeviceSize ioCap = ((patchesBytes + 255) & ~VkDeviceSize(255)) +
                             ((probsBytes + 255) & ~VkDeviceSize(255)) + 4096;
  if (!vk_.createArena(ioCap, true, true, ioArena_, err)) return false;
  patchesSlice_ = ioArena_.alloc(patchesBytes, 256);
  probsSlice_ = ioArena_.alloc(probsBytes, 256);
  stats.ioArenaBytes = ioArena_.capacity;

  // Allocate device-local activations arena.
  const int D = cfg_.dim, HID = cfg_.mlpHidden;
  const int Hp = cfg_.poolHeads, C = cfg_.coarseQueries, Q = cfg_.leafQueries, E = cfg_.leafDim;
  auto align256 = [](VkDeviceSize b) { return (b + 255) & ~VkDeviceSize(255); };
  VkDeviceSize actCap = 0;
  actCap += align256(static_cast<VkDeviceSize>(N_) * D * 4);       // resid
  actCap += align256(static_cast<VkDeviceSize>(N_) * D * 2);       // xn
  actCap += align256(static_cast<VkDeviceSize>(N_) * 3 * D * 2);   // qkvh
  actCap += align256(static_cast<VkDeviceSize>(N_) * D * 2);       // att
  actCap += align256(static_cast<VkDeviceSize>(N_) * 2 * HID * 2); // gx
  actCap += align256(static_cast<VkDeviceSize>(N_) * HID * 2);     // hm
  actCap += align256(static_cast<VkDeviceSize>(N_) * D * 4);       // xf
  actCap += align256(static_cast<VkDeviceSize>(N_) * 2 * D * 2);   // kv
  actCap += align256(static_cast<VkDeviceSize>(Hp) * C * N_ * 4);  // attn1
  actCap += align256(static_cast<VkDeviceSize>(C) * D * 4);        // z1
  actCap += align256(static_cast<VkDeviceSize>(Hp) * C * 4);       // mass1
  actCap += align256(static_cast<VkDeviceSize>(Q) * D * 4);        // parent
  actCap += align256(static_cast<VkDeviceSize>(Q) * D * 4);        // qleaf
  actCap += align256(static_cast<VkDeviceSize>(Hp) * Q * N_ * 4);  // attn2
  actCap += align256(static_cast<VkDeviceSize>(Q) * D * 4);        // z2
  actCap += align256(static_cast<VkDeviceSize>(Hp) * Q * 4);       // mass2
  actCap += align256(static_cast<VkDeviceSize>(Q) * E * 4);        // leaf
  actCap += 8192;

  if (!vk_.createArena(actCap, false, false, actArena_, err)) return false;
  stats.activationsArenaBytes = actArena_.capacity;

  residSlice_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * D * 4, 256);
  xn_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * D * 2, 256).addr;
  qkvh_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * 3 * D * 2, 256).addr;
  att_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * D * 2, 256).addr;
  gx_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * 2 * HID * 2, 256).addr;
  hm_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * HID * 2, 256).addr;
  xf_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * D * 4, 256).addr;
  kv_ = actArena_.alloc(static_cast<VkDeviceSize>(N_) * 2 * D * 2, 256).addr;
  attn1_ = actArena_.alloc(static_cast<VkDeviceSize>(Hp) * C * N_ * 4, 256).addr;
  z1_ = actArena_.alloc(static_cast<VkDeviceSize>(C) * D * 4, 256).addr;
  mass1_ = actArena_.alloc(static_cast<VkDeviceSize>(Hp) * C * 4, 256).addr;
  parent_ = actArena_.alloc(static_cast<VkDeviceSize>(Q) * D * 4, 256).addr;
  qleaf_ = actArena_.alloc(static_cast<VkDeviceSize>(Q) * D * 4, 256).addr;
  attn2_ = actArena_.alloc(static_cast<VkDeviceSize>(Hp) * Q * N_ * 4, 256).addr;
  z2_ = actArena_.alloc(static_cast<VkDeviceSize>(Q) * D * 4, 256).addr;
  mass2_ = actArena_.alloc(static_cast<VkDeviceSize>(Hp) * Q * 4, 256).addr;
  leaf_ = actArena_.alloc(static_cast<VkDeviceSize>(Q) * E * 4, 256).addr;

  if (opts_.enableProfiling && vk_.timestampsSupported) {
    VkQueryPoolCreateInfo qpci{};
    qpci.sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO;
    qpci.queryType = VK_QUERY_TYPE_TIMESTAMP;
    qpci.queryCount = 16;
    if (vkCreateQueryPool(vk_.device, &qpci, nullptr, &queryPool_) != VK_SUCCESS) {
      queryPool_ = VK_NULL_HANDLE;
    }
  }

  if (!recordGraph(err)) return false;

  stats.totalLoadMs = msSince(tTotal);
  return true;
}

void HarukaEngine::recordPatch(VkCommandBuffer cmd) {
  // Find weightsArena buffer offset for clsAddr_.
  VkBufferCopy copy{};
  copy.srcOffset = static_cast<VkDeviceSize>(clsAddr_ - weightsArena_.baseAddr);
  copy.dstOffset = residSlice_.offset;
  copy.size = static_cast<VkDeviceSize>(cfg_.dim) * 4;
  vkCmdCopyBuffer(cmd, weightsArena_.buffer, actArena_.buffer, 1, &copy);

  VkContext::transferToComputeBarrier(cmd);

  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, matmulPipe_[3]);
  MatmulPC pc{};
  pc.A = patchesSlice_.addr;
  pc.WT = patchWT_;
  pc.bias = patchB_;
  pc.C = residSlice_.addr;
  pc.rope = 0;
  pc.M = static_cast<uint32_t>(N_ - 1);
  pc.N = static_cast<uint32_t>(cfg_.dim);
  pc.K = static_cast<uint32_t>(kpad_);
  pc.heads = 0;
  pc.dim = 0;
  vkCmdPushConstants(cmd, matmulLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
  vkCmdDispatch(cmd, cfg_.dim / kTileBN, ((N_ - 1) + kTileBM - 1) / kTileBM, 1);
  VkContext::computeBarrier(cmd);
}

void HarukaEngine::recordBlock(VkCommandBuffer cmd, int i) {
  const auto& b = blocks_[i];
  const uint32_t N = static_cast<uint32_t>(N_);
  const uint32_t D = static_cast<uint32_t>(cfg_.dim);
  const uint32_t H = static_cast<uint32_t>(cfg_.heads);
  const uint32_t HID = static_cast<uint32_t>(cfg_.mlpHidden);
  const uint32_t rowsM = (N + kTileBM - 1) / kTileBM;

  // norm1: resid(f32) -> xn(f16)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, lnPipe_[0]);
  LayerNormPC ln1{residSlice_.addr, b.norm1W, b.norm1B, xn_, D, kEps};
  vkCmdPushConstants(cmd, lnLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ln1), &ln1);
  vkCmdDispatch(cmd, N, 1, 1);
  VkContext::computeBarrier(cmd);

  // qkv + RoPE: xn * qkvW -> qkvh
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, matmulPipe_[2]);
  MatmulPC qkv{xn_, b.qkvW, b.qkvB, qkvh_, ropeAddr_, N, 3u * D, D, H, D};
  vkCmdPushConstants(cmd, matmulLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(qkv), &qkv);
  vkCmdDispatch(cmd, (3u * D) / kTileBN, rowsM, 1);
  VkContext::computeBarrier(cmd);

  // Flash attention: qkvh -> att
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, attnPipe_);
  AttentionPC apc{qkvh_, att_, N, H};
  vkCmdPushConstants(cmd, attnLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(apc), &apc);
  vkCmdDispatch(cmd, (N + 63u) / 64u, H, 1);
  VkContext::computeBarrier(cmd);

  // proj + residual: att * projW + resid -> resid
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, matmulPipe_[1]);
  MatmulPC proj{att_, b.projW, b.projB, residSlice_.addr, 0, N, D, D, 0, 0};
  vkCmdPushConstants(cmd, matmulLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(proj), &proj);
  vkCmdDispatch(cmd, D / kTileBN, rowsM, 1);
  VkContext::computeBarrier(cmd);

  // norm2: resid(f32) -> xn(f16)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, lnPipe_[0]);
  LayerNormPC ln2{residSlice_.addr, b.norm2W, b.norm2B, xn_, D, kEps};
  vkCmdPushConstants(cmd, lnLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ln2), &ln2);
  vkCmdDispatch(cmd, N, 1, 1);
  VkContext::computeBarrier(cmd);

  // fc1: xn * fc1W -> gx
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, matmulPipe_[0]);
  MatmulPC fc1{xn_, b.fc1W, b.fc1B, gx_, 0, N, 2u * HID, D, 0, 0};
  vkCmdPushConstants(cmd, matmulLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(fc1), &fc1);
  vkCmdDispatch(cmd, (2u * HID) / kTileBN, rowsM, 1);
  VkContext::computeBarrier(cmd);

  // swiglu + norm: gx -> hm
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, swigluPipe_);
  SwigluPC sw{gx_, b.mlpNormW, b.mlpNormB, hm_, HID, kEps};
  vkCmdPushConstants(cmd, swigluLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(sw), &sw);
  vkCmdDispatch(cmd, N, 1, 1);
  VkContext::computeBarrier(cmd);

  // fc2 + residual: hm * fc2W + resid -> resid
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, matmulPipe_[1]);
  MatmulPC fc2{hm_, b.fc2W, b.fc2B, residSlice_.addr, 0, N, D, HID, 0, 0};
  vkCmdPushConstants(cmd, matmulLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(fc2), &fc2);
  vkCmdDispatch(cmd, D / kTileBN, rowsM, 1);
  VkContext::computeBarrier(cmd);
}

void HarukaEngine::recordPool(VkCommandBuffer cmd) {
  const uint32_t N = static_cast<uint32_t>(N_);
  const uint32_t D = static_cast<uint32_t>(cfg_.dim);
  const uint32_t Hp = static_cast<uint32_t>(cfg_.poolHeads);
  const uint32_t C = static_cast<uint32_t>(cfg_.coarseQueries);
  const uint32_t Q = static_cast<uint32_t>(cfg_.leafQueries);
  const uint32_t E = static_cast<uint32_t>(cfg_.leafDim);
  const uint32_t rowsM = (N + kTileBM - 1) / kTileBM;

  // norm: resid(f32) -> xf(f32)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, lnPipe_[1]);
  LayerNormPC lnF{residSlice_.addr, normW_, normB_, xf_, D, kEps};
  vkCmdPushConstants(cmd, lnLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(lnF), &lnF);
  vkCmdDispatch(cmd, N, 1, 1);
  VkContext::computeBarrier(cmd);

  // pool.norm: xf(f32) -> xn(f16)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, lnPipe_[0]);
  LayerNormPC lnP{xf_, poolNormW_, poolNormB_, xn_, D, kEps};
  vkCmdPushConstants(cmd, lnLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(lnP), &lnP);
  vkCmdDispatch(cmd, N, 1, 1);
  VkContext::computeBarrier(cmd);

  // pool.kv: xn * poolKvW -> kv
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, matmulPipe_[0]);
  MatmulPC kvPc{xn_, poolKvW_, poolKvB_, kv_, 0, N, 2u * D, D, 0, 0};
  vkCmdPushConstants(cmd, matmulLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(kvPc), &kvPc);
  vkCmdDispatch(cmd, (2u * D) / kTileBN, rowsM, 1);
  VkContext::computeBarrier(cmd);

  // slotLogits (coarse)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, slotLogitsPipe_);
  SlotLogitsPC sl1{kv_, poolQCoarse_, poolQCoarseB_, attn1_, N, D, Hp, C};
  vkCmdPushConstants(cmd, slotLogitsLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(sl1), &sl1);
  vkCmdDispatch(cmd, (N + 63u) / 64u, Hp, 1);
  VkContext::computeBarrier(cmd);

  // slotGather (coarse)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, slotGatherPipe_);
  SlotGatherPC sg1{kv_, attn1_, z1_, mass1_, N, D, Hp, C};
  vkCmdPushConstants(cmd, slotGatherLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(sg1), &sg1);
  vkCmdDispatch(cmd, C, Hp, 1);
  VkContext::computeBarrier(cmd);

  // poolMid
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, poolMidPipe_);
  PoolMidPC pm{z1_, poolQChild_, poolNormAllW_, poolNormAllB_, parent_, qleaf_, D, C, Q};
  vkCmdPushConstants(cmd, poolMidLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pm), &pm);
  vkCmdDispatch(cmd, Q, 1, 1);
  VkContext::computeBarrier(cmd);

  // slotLogits (leaf)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, slotLogitsPipe_);
  SlotLogitsPC sl2{kv_, qleaf_, poolQChildB_, attn2_, N, D, Hp, Q};
  vkCmdPushConstants(cmd, slotLogitsLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(sl2), &sl2);
  vkCmdDispatch(cmd, (N + 63u) / 64u, Hp, 1);
  VkContext::computeBarrier(cmd);

  // slotGather (leaf)
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, slotGatherPipe_);
  SlotGatherPC sg2{kv_, attn2_, z2_, mass2_, N, D, Hp, Q};
  vkCmdPushConstants(cmd, slotGatherLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(sg2), &sg2);
  vkCmdDispatch(cmd, Q, Hp, 1);
  VkContext::computeBarrier(cmd);

  // poolTail
  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, poolTailPipe_);
  PoolTailPC pt{parent_, z2_, mass2_, poolNormAllW_, poolNormAllB_, poolLeafW_, poolLeafB_, leaf_, D, Hp, Q, E};
  vkCmdPushConstants(cmd, poolTailLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pt), &pt);
  vkCmdDispatch(cmd, Q, 1, 1);
  VkContext::computeBarrier(cmd);
}

void HarukaEngine::recordHead(VkCommandBuffer cmd) {
  const uint32_t rows = static_cast<uint32_t>(cfg_.tags.size());
  const uint32_t rowsPerWg = 256u / vk_.subgroupSize;
  const uint32_t totalWg = (rows + rowsPerWg - 1u) / rowsPerWg;
  const uint32_t gx = std::min(totalWg, 65535u);
  const uint32_t gy = (totalWg + gx - 1u) / gx;

  vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, headPipe_);
  HeadPC pc{headW_, leaf_, headB_, probsSlice_.addr, rows, static_cast<uint32_t>(headCols_), 0u};
  vkCmdPushConstants(cmd, headLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
  vkCmdDispatch(cmd, gx, gy, 1);
  VkContext::computeToHostBarrier(cmd);
}

bool HarukaEngine::recordGraph(std::string& err) {
  const int bpc = opts_.blocksPerChunk <= 0 ? cfg_.depth : opts_.blocksPerChunk;
  const bool useTs = (queryPool_ != VK_NULL_HANDLE);
  uint32_t qIdx = 0;

  auto allocChunk = [&](const std::string& label) -> VkCommandBuffer {
    VkCommandBufferAllocateInfo cbai{};
    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbai.commandPool = vk_.cmdPool;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    if (vkAllocateCommandBuffers(vk_.device, &cbai, &cmd) != VK_SUCCESS) {
      throw std::runtime_error("vkAllocateCommandBuffers failed");
    }
    VkCommandBufferBeginInfo cbbi{};
    cbbi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    if (vkBeginCommandBuffer(cmd, &cbbi) != VK_SUCCESS) {
      throw std::runtime_error("vkBeginCommandBuffer failed");
    }
    chunks_.push_back({cmd, label});
    return cmd;
  };

  auto endChunk = [&](VkCommandBuffer cmd) {
    if (vkEndCommandBuffer(cmd) != VK_SUCCESS) {
      throw std::runtime_error("vkEndCommandBuffer failed");
    }
  };

  try {
    int bStart = 0;
    {
      // First chunk: optional reset + patch + first batch of blocks.
      int bEnd = std::min(bStart + bpc, cfg_.depth);
      VkCommandBuffer cmd = allocChunk("patch+blocks[0.." + std::to_string(bEnd - 1) + "]");
      if (useTs) {
        vkCmdResetQueryPool(cmd, queryPool_, 0, 16);
        vkCmdWriteTimestamp2(cmd, VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT, queryPool_, qIdx++);
      }
      recordPatch(cmd);
      if (useTs) {
        tsPatchEnd_ = qIdx++;
        vkCmdWriteTimestamp2(cmd, VK_PIPELINE_STAGE_2_BOTTOM_OF_PIPE_BIT, queryPool_, tsPatchEnd_);
      }
      for (int i = bStart; i < bEnd; i++) recordBlock(cmd, i);
      if (bEnd == cfg_.depth && useTs) {
        tsBlocksEnd_ = qIdx++;
        vkCmdWriteTimestamp2(cmd, VK_PIPELINE_STAGE_2_BOTTOM_OF_PIPE_BIT, queryPool_, tsBlocksEnd_);
      }
      endChunk(cmd);
      bStart = bEnd;
    }

    while (bStart < cfg_.depth) {
      int bEnd = std::min(bStart + bpc, cfg_.depth);
      VkCommandBuffer cmd = allocChunk("blocks[" + std::to_string(bStart) + ".." + std::to_string(bEnd - 1) + "]");
      for (int i = bStart; i < bEnd; i++) recordBlock(cmd, i);
      if (bEnd == cfg_.depth && useTs) {
        tsBlocksEnd_ = qIdx++;
        vkCmdWriteTimestamp2(cmd, VK_PIPELINE_STAGE_2_BOTTOM_OF_PIPE_BIT, queryPool_, tsBlocksEnd_);
      }
      endChunk(cmd);
      bStart = bEnd;
    }

    {
      VkCommandBuffer cmd = allocChunk("pool+head");
      recordPool(cmd);
      if (useTs) {
        tsPoolEnd_ = qIdx++;
        vkCmdWriteTimestamp2(cmd, VK_PIPELINE_STAGE_2_BOTTOM_OF_PIPE_BIT, queryPool_, tsPoolEnd_);
      }
      recordHead(cmd);
      if (useTs) {
        tsHeadEnd_ = qIdx++;
        vkCmdWriteTimestamp2(cmd, VK_PIPELINE_STAGE_2_BOTTOM_OF_PIPE_BIT, queryPool_, tsHeadEnd_);
      }
      endChunk(cmd);
    }
    tsCount_ = qIdx;
  } catch (const std::exception& e) {
    err = e.what();
    return false;
  }
  return true;
}

bool HarukaEngine::runGpuPreprocess(const uint8_t* rgba, int width, int height,
                                    HarukaRunStats& stats, std::string& err) {
  auto align256 = [](VkDeviceSize b) { return (b + 255) & ~VkDeviceSize(255); };
  const VkDeviceSize srcBytes = static_cast<VkDeviceSize>(width) * height * 4ull;
  if (preSrcArena_.capacity < srcBytes) {
    vk_.destroyArena(preSrcArena_);
    if (!vk_.createArena(srcBytes, true, false, preSrcArena_, err)) return false;
  }
  preSrcArena_.reset();
  VkSlice srcSlice = preSrcArena_.alloc(srcBytes, 256);

  auto tUp = Clock::now();
  std::memcpy(srcSlice.mapped, rgba, static_cast<size_t>(srcBytes));
  if (!preSrcArena_.hostCoherent) {
    VkMappedMemoryRange range{};
    range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
    range.memory = preSrcArena_.memory;
    range.offset = srcSlice.offset;
    range.size = align256(srcBytes);
    vkFlushMappedMemoryRanges(vk_.device, 1, &range);
  }
  stats.preprocessUploadMs = msSince(tUp);

  auto tGpu = Clock::now();
  auto passes = planBicubicResizePad(width, height, cfg_.imgSize);
  VkDeviceSize scratchNeed = 0;
  for (size_t i = 0; i < passes.size(); i++) {
    scratchNeed += align256(passes[i].coeffs.kk.size() * sizeof(int32_t));
    scratchNeed += align256(passes[i].coeffs.bounds.size() * sizeof(int32_t));
    if (i + 1 < passes.size()) {
      scratchNeed += align256(static_cast<VkDeviceSize>(passes[i].outW) * passes[i].outH * 4ull);
    }
  }
  if (preScratchArena_.capacity < scratchNeed) {
    vk_.destroyArena(preScratchArena_);
    if (!vk_.createArena(scratchNeed, true, false, preScratchArena_, err)) return false;
  }
  preScratchArena_.reset();

  VkCommandBuffer cmd = VK_NULL_HANDLE;
  if (!vk_.beginOneShot(cmd, err)) return false;

  VkDeviceAddress curSrc = srcSlice.addr;
  for (size_t i = 0; i < passes.size(); i++) {
    const auto& p = passes[i];
    const bool isFirst = (i == 0);
    const bool isLast = (i + 1 == passes.size());

    const size_t kkBytes = p.coeffs.kk.size() * sizeof(int32_t);
    const size_t bBytes = p.coeffs.bounds.size() * sizeof(int32_t);
    VkSlice kkSlice = preScratchArena_.alloc(kkBytes, 256);
    VkSlice bSlice = preScratchArena_.alloc(bBytes, 256);
    std::memcpy(kkSlice.mapped, p.coeffs.kk.data(), kkBytes);
    std::memcpy(bSlice.mapped, p.coeffs.bounds.data(), bBytes);

    VkDeviceAddress dstAddr = patchesSlice_.addr;
    if (!isLast) {
      VkDeviceSize midBytes = static_cast<VkDeviceSize>(p.outW) * p.outH * 4ull;
      dstAddr = preScratchArena_.alloc(midBytes, 256).addr;
    }

    VkPipeline pipe = bicubicPipe_[p.axis][isLast ? 1 : 0][isFirst ? 1 : 0];
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipe);
    BicubicPC pc{};
    pc.src = curSrc;
    pc.kk = kkSlice.addr;
    pc.bounds = bSlice.addr;
    pc.dst = dstAddr;
    pc.outW = static_cast<uint32_t>(p.outW);
    pc.outH = static_cast<uint32_t>(p.outH);
    pc.top = p.top;
    pc.left = p.left;
    pc.regH = p.regH;
    pc.regW = p.regW;
    pc.ksize = static_cast<uint32_t>(p.coeffs.ksize);
    pc.srcW = static_cast<uint32_t>(p.srcW);
    pc.row0 = static_cast<uint32_t>(p.row0);
    pc.patchSize = static_cast<uint32_t>(cfg_.patchSize);
    pc.grid = static_cast<uint32_t>(grid_);
    pc.kpad = static_cast<uint32_t>(kpad_);
    vkCmdPushConstants(cmd, bicubicLayout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);

    const uint32_t effW = isLast ? (pc.outW / 2u) : pc.outW;
    const uint32_t gx = (effW + 15u) / 16u;
    const uint32_t gy = (pc.outH + 15u) / 16u;
    vkCmdDispatch(cmd, gx, gy, 1);
    VkContext::computeBarrier(cmd);
    curSrc = dstAddr;
  }

  if (!preScratchArena_.hostCoherent) {
    VkMappedMemoryRange range{};
    range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
    range.memory = preScratchArena_.memory;
    range.offset = 0;
    range.size = align256(preScratchArena_.head);
    vkFlushMappedMemoryRanges(vk_.device, 1, &range);
  }
  bool ok = vk_.endAndWaitOneShot(cmd, err);
  stats.preprocessGpuMs = msSince(tGpu);
  return ok;
}

bool HarukaEngine::runRgba(const uint8_t* rgba, int width, int height,
                           std::vector<float>& outProbs, HarukaRunStats& stats, std::string& err) {
  auto tTotal = Clock::now();
  stats = HarukaRunStats{};

  auto t = Clock::now();
  if (opts_.useCpuPreprocess || (cfg_.patchSize % 2) != 0) {
    preprocessRgbaToPatches(rgba, width, height, cfg_.imgSize, cfg_.patchSize, kpad_,
                            reinterpret_cast<uint16_t*>(patchesSlice_.mapped));
    if (!ioArena_.hostCoherent) {
      VkMappedMemoryRange range{};
      range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
      range.memory = ioArena_.memory;
      range.offset = patchesSlice_.offset;
      range.size = (patchesSlice_.size + 255) & ~VkDeviceSize(255);
      vkFlushMappedMemoryRanges(vk_.device, 1, &range);
    }
  } else {
    if (!runGpuPreprocess(rgba, width, height, stats, err)) return false;
  }
  stats.preprocessMs = msSince(t);

  // Chunked submit with timeline wait per chunk so Compose/SurfaceFlinger can preempt cleanly.
  t = Clock::now();
  stats.chunkWallMs.reserve(chunks_.size());
  for (const auto& c : chunks_) {
    auto tc = Clock::now();
    uint64_t val = vk_.submitChunk(c.cmd, err);
    if (val == 0) return false;
    if (!vk_.waitTimeline(val, err)) return false;
    stats.chunkWallMs.push_back(msSince(tc));
  }
  stats.gpuSubmitWaitMs = msSince(t);

  t = Clock::now();
  if (!ioArena_.hostCoherent) {
    VkMappedMemoryRange range{};
    range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
    range.memory = ioArena_.memory;
    range.offset = probsSlice_.offset;
    range.size = (probsSlice_.size + 255) & ~VkDeviceSize(255);
    vkInvalidateMappedMemoryRanges(vk_.device, 1, &range);
  }
  outProbs.resize(cfg_.tags.size());
  std::memcpy(outProbs.data(), probsSlice_.mapped, cfg_.tags.size() * sizeof(float));
  stats.readbackMs = msSince(t);

  if (queryPool_ != VK_NULL_HANDLE && tsCount_ >= 5) {
    uint64_t ts[16] = {};
    if (vkGetQueryPoolResults(vk_.device, queryPool_, 0, tsCount_, sizeof(ts), ts, sizeof(uint64_t),
                              VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT) == VK_SUCCESS) {
      const double scaleMs = static_cast<double>(vk_.timestampPeriodNs) * 1e-6;
      stats.gpuPatchAndEarlyMs = (ts[tsPatchEnd_] - ts[0]) * scaleMs;
      stats.gpuBlocksMs = (ts[tsBlocksEnd_] - ts[tsPatchEnd_]) * scaleMs;
      stats.gpuPoolMs = (ts[tsPoolEnd_] - ts[tsBlocksEnd_]) * scaleMs;
      stats.gpuHeadMs = (ts[tsHeadEnd_] - ts[tsPoolEnd_]) * scaleMs;
      stats.gpuTotalMs = (ts[tsHeadEnd_] - ts[0]) * scaleMs;
    }
  }

  stats.totalMs = msSince(tTotal);
  return true;
}

} // namespace haruka
