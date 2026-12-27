#pragma once

#include "vk_context.h"

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace haruka {

struct HarukaConfig {
  std::string name;
  int imgSize = 448;
  int patchSize = 14;
  int dim = 768;
  int heads = 12;
  int depth = 12;
  int mlpHidden = 2048;
  int poolHeads = 12;
  int coarseQueries = 6;
  int leafQueries = 18;
  int leafDim = 64;
  int ropeRefGrid = 32;

  std::vector<std::string> tags;
  std::vector<int> categories;
  std::unordered_map<std::string, double> thresholds;

  struct QuantLayer {
    int rows = 0;
    int cols = 0;
    int planes = 0;
  };
  std::unordered_map<std::string, QuantLayer> quantLayers;
};

struct HarukaLoadStats {
  double initVkMs = 0.0;
  double parseConfigMs = 0.0;
  double createPipelinesMs = 0.0;
  double gunzipMs = 0.0;
  double uploadAndDequantMs = 0.0;
  double totalLoadMs = 0.0;
  bool pipelineCacheHit = false;
  uint64_t weightsArenaBytes = 0;
  uint64_t activationsArenaBytes = 0;
  uint64_t ioArenaBytes = 0;
};

struct HarukaRunStats {
  double preprocessMs = 0.0;
  double preprocessUploadMs = 0.0;
  double preprocessGpuMs = 0.0;
  double gpuSubmitWaitMs = 0.0;
  double readbackMs = 0.0;
  double totalMs = 0.0;
  // Optional GPU timestamps (populated when enableProfiling = true and supported).
  double gpuPatchAndEarlyMs = 0.0;
  double gpuBlocksMs = 0.0;
  double gpuPoolMs = 0.0;
  double gpuHeadMs = 0.0;
  double gpuTotalMs = 0.0;
  std::vector<double> chunkWallMs;
};

struct HarukaOptions {
  VkOptions vk;
  int blocksPerChunk = 2;
  bool enableProfiling = false;
  bool useCpuPreprocess = false;
};

class HarukaEngine {
 public:
  HarukaEngine() = default;
  ~HarukaEngine();
  HarukaEngine(const HarukaEngine&) = delete;
  HarukaEngine& operator=(const HarukaEngine&) = delete;

  bool load(const std::string& modelDir, const HarukaOptions& opts,
            HarukaLoadStats& stats, std::string& err);
  bool runRgba(const uint8_t* rgba, int width, int height,
               std::vector<float>& outProbs, HarukaRunStats& stats, std::string& err);
  void destroy();

  const HarukaConfig& config() const { return cfg_; }
  const VkContext& vk() const { return vk_; }

 private:
  struct BlockWeights {
    VkDeviceAddress norm1W = 0, norm1B = 0;
    VkDeviceAddress qkvW = 0, qkvB = 0;
    VkDeviceAddress projW = 0, projB = 0;
    VkDeviceAddress norm2W = 0, norm2B = 0;
    VkDeviceAddress fc1W = 0, fc1B = 0;
    VkDeviceAddress mlpNormW = 0, mlpNormB = 0;
    VkDeviceAddress fc2W = 0, fc2B = 0;
  };

  struct Chunk {
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    std::string label;
  };

  bool createPipelines(std::string& err);
  bool loadConfig(const std::string& path, std::string& err);
  bool runGpuPreprocess(const uint8_t* rgba, int width, int height,
                        HarukaRunStats& stats, std::string& err);
  bool recordGraph(std::string& err);
  void recordPatch(VkCommandBuffer cmd);
  void recordBlock(VkCommandBuffer cmd, int i);
  void recordPool(VkCommandBuffer cmd);
  void recordHead(VkCommandBuffer cmd);
  void resetQueryPool();

  VkContext vk_;
  HarukaConfig cfg_;
  HarukaOptions opts_;
  int grid_ = 0;
  int N_ = 0;
  int kpad_ = 0;
  int headCols_ = 0;

  VkArena weightsArena_;
  VkArena actArena_;
  VkArena ioArena_;
  VkArena preSrcArena_;
  VkArena preScratchArena_;

  // Static weight addresses.
  VkDeviceAddress clsAddr_ = 0;
  VkDeviceAddress patchWT_ = 0, patchB_ = 0;
  VkDeviceAddress ropeAddr_ = 0;
  std::vector<BlockWeights> blocks_;
  VkDeviceAddress normW_ = 0, normB_ = 0;
  VkDeviceAddress poolNormW_ = 0, poolNormB_ = 0;
  VkDeviceAddress poolKvW_ = 0, poolKvB_ = 0;
  VkDeviceAddress poolQCoarse_ = 0, poolQCoarseB_ = 0;
  VkDeviceAddress poolQChild_ = 0, poolQChildB_ = 0;
  VkDeviceAddress poolLeafW_ = 0, poolLeafB_ = 0;
  VkDeviceAddress poolNormAllW_ = 0, poolNormAllB_ = 0;
  VkDeviceAddress headW_ = 0, headB_ = 0;

  // Activation addresses.
  VkSlice patchesSlice_;
  VkSlice residSlice_;
  VkSlice probsSlice_;
  VkDeviceAddress xn_ = 0, qkvh_ = 0, att_ = 0, gx_ = 0, hm_ = 0;
  VkDeviceAddress xf_ = 0, kv_ = 0, attn1_ = 0, z1_ = 0, mass1_ = 0;
  VkDeviceAddress parent_ = 0, qleaf_ = 0, attn2_ = 0, z2_ = 0, mass2_ = 0, leaf_ = 0;

  // Pipelines & layouts.
  std::vector<VkShaderModule> modules_;
  VkPipelineLayout dequantLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout matmulLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout attnLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout lnLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout swigluLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout slotLogitsLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout slotGatherLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout poolMidLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout poolTailLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout headLayout_ = VK_NULL_HANDLE;
  VkPipelineLayout bicubicLayout_ = VK_NULL_HANDLE;

  VkPipeline dequantPipe_[2][4]{}; // [transpose][planes - 1]
  VkPipeline matmulPipe_[4]{};     // epilogue 0..3
  VkPipeline attnPipe_ = VK_NULL_HANDLE;
  VkPipeline lnPipe_[2]{};         // mode 0 (f16), 1 (f32)
  VkPipeline swigluPipe_ = VK_NULL_HANDLE;
  VkPipeline slotLogitsPipe_ = VK_NULL_HANDLE;
  VkPipeline slotGatherPipe_ = VK_NULL_HANDLE;
  VkPipeline poolMidPipe_ = VK_NULL_HANDLE;
  VkPipeline poolTailPipe_ = VK_NULL_HANDLE;
  VkPipeline headPipe_ = VK_NULL_HANDLE;
  VkPipeline bicubicPipe_[2][2][2]{}; // [axis][toPatches][fromRgba]

  std::vector<Chunk> chunks_;
  VkQueryPool queryPool_ = VK_NULL_HANDLE;
  uint32_t tsCount_ = 0;
  uint32_t tsPatchEnd_ = 0;
  uint32_t tsBlocksEnd_ = 0;
  uint32_t tsPoolEnd_ = 0;
  uint32_t tsHeadEnd_ = 0;
};

} // namespace haruka
