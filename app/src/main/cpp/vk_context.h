#pragma once

#include <vulkan/vulkan.h>

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace haruka {

struct VkOptions {
  bool enableValidation = false;
  bool forceMainQueue = false;     // true = pick graphics+compute queue instead of dedicated compute
  bool lowGlobalPriority = false;  // true = request VK_QUEUE_GLOBAL_PRIORITY_LOW_KHR if available
  std::string pipelineCachePath;
};

struct VkSlice {
  VkBuffer buffer = VK_NULL_HANDLE;
  VkDeviceSize offset = 0;
  VkDeviceSize size = 0;
  VkDeviceAddress addr = 0;
  uint8_t* mapped = nullptr; // non-null if arena is host-visible
};

class VkArena {
 public:
  VkBuffer buffer = VK_NULL_HANDLE;
  VkDeviceMemory memory = VK_NULL_HANDLE;
  VkDeviceAddress baseAddr = 0;
  VkDeviceSize capacity = 0;
  VkDeviceSize head = 0;
  uint8_t* mapped = nullptr;
  bool hostCoherent = false;

  VkSlice alloc(VkDeviceSize bytes, VkDeviceSize align = 256);
  void reset() { head = 0; }
};

class VkContext {
 public:
  VkContext() = default;
  ~VkContext();
  VkContext(const VkContext&) = delete;
  VkContext& operator=(const VkContext&) = delete;

  bool init(const VkOptions& opts, std::string& err);
  void destroy();

  bool createArena(VkDeviceSize capacity, bool hostVisible, bool preferCached,
                   VkArena& out, std::string& err);
  void destroyArena(VkArena& arena);

  VkShaderModule createShaderModule(const uint32_t* words, size_t byteSize, std::string& err);
  VkPipelineLayout createPushConstLayout(uint32_t pushBytes, std::string& err);
  VkPipeline createComputePipeline(VkShaderModule mod, VkPipelineLayout layout,
                                   const VkSpecializationInfo* specInfo,
                                   bool forceSubgroup64, std::string& err);

  bool savePipelineCache(const std::string& path, std::string& err) const;

  // Immediate one-shot command buffer execution (used for weight loading & staging copies).
  bool beginOneShot(VkCommandBuffer& cmd, std::string& err);
  bool endAndWaitOneShot(VkCommandBuffer cmd, std::string& err);

  // Timeline-semaphore chunked submit / wait.
  uint64_t submitChunk(VkCommandBuffer cmd, std::string& err);
  bool waitTimeline(uint64_t value, std::string& err);

  // Static barrier helpers (Synchronization2).
  static void computeBarrier(VkCommandBuffer cmd);
  static void transferToComputeBarrier(VkCommandBuffer cmd);
  static void computeToTransferBarrier(VkCommandBuffer cmd);
  static void computeToHostBarrier(VkCommandBuffer cmd);

  // Upload bytes into an arena slice (uses staging buffer automatically if arena is device-only).
  bool uploadInto(VkArena& dstArena, const void* data, size_t bytes, VkSlice& outSlice,
                  std::string& err, VkDeviceSize align = 256);

  // Create a temporary host-visible buffer for streaming plane uploads; caller frees via destroyArena.
  bool createTempUploadBuffer(const void* data, size_t bytes, VkArena& outArena, VkSlice& outSlice,
                              std::string& err);

  VkInstance instance = VK_NULL_HANDLE;
  VkPhysicalDevice physicalDevice = VK_NULL_HANDLE;
  VkDevice device = VK_NULL_HANDLE;
  VkQueue queue = VK_NULL_HANDLE;
  uint32_t queueFamilyIndex = 0;
  bool usingDedicatedComputeQueue = false;
  bool usingLowPriority = false;
  VkCommandPool cmdPool = VK_NULL_HANDLE;
  VkSemaphore timeline = VK_NULL_HANDLE;
  uint64_t timelineValue = 0;
  VkPipelineCache pipelineCache = VK_NULL_HANDLE;
  bool pipelineCacheLoaded = false;

  std::string deviceName;
  std::string driverName;
  std::string driverInfo;
  uint32_t apiVersion = 0;
  uint32_t subgroupSize = 64;
  uint32_t minSubgroupSize = 64;
  uint32_t maxSubgroupSize = 64;
  bool canForceSubgroup64 = false;
  uint32_t maxComputeSharedMemory = 0;
  uint64_t maxStorageBufferRange = 0;
  uint32_t maxPushConstantsSize = 0;
  float timestampPeriodNs = 1.0f;
  bool timestampsSupported = false;

 private:
  uint32_t findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags required,
                          VkMemoryPropertyFlags preferred, bool* outCoherent = nullptr) const;
  VkPhysicalDeviceMemoryProperties memProps_{};
  VkDebugUtilsMessengerEXT debugMessenger_ = VK_NULL_HANDLE;
};

} // namespace haruka
