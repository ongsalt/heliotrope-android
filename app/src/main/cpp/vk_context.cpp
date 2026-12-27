#include "vk_context.h"

#include <cstdio>
#include <cstring>
#include <fstream>
#include <stdexcept>

namespace haruka {

namespace {

VkDeviceSize alignUp(VkDeviceSize v, VkDeviceSize a) {
  return (v + a - 1) & ~(a - 1);
}

VKAPI_ATTR VkBool32 VKAPI_CALL debugCallback(
    VkDebugUtilsMessageSeverityFlagBitsEXT severity,
    VkDebugUtilsMessageTypeFlagsEXT /*type*/,
    const VkDebugUtilsMessengerCallbackDataEXT* data,
    void* /*user*/) {
  if (severity >= VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT) {
    std::fprintf(stderr, "[VULKAN %s] %s\n",
                 severity >= VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT ? "ERROR" : "WARN",
                 data->pMessage);
  }
  return VK_FALSE;
}

bool hasExtension(const std::vector<VkExtensionProperties>& exts, const char* name) {
  for (const auto& e : exts) {
    if (std::strcmp(e.extensionName, name) == 0) return true;
  }
  return false;
}

bool hasLayer(const std::vector<VkLayerProperties>& layers, const char* name) {
  for (const auto& l : layers) {
    if (std::strcmp(l.layerName, name) == 0) return true;
  }
  return false;
}

} // namespace

VkSlice VkArena::alloc(VkDeviceSize bytes, VkDeviceSize align) {
  VkDeviceSize off = alignUp(head, align);
  if (off + bytes > capacity) {
    throw std::runtime_error("VkArena overflow: need " + std::to_string(off + bytes) +
                             " bytes, capacity " + std::to_string(capacity));
  }
  head = off + bytes;
  VkSlice s;
  s.buffer = buffer;
  s.offset = off;
  s.size = bytes;
  s.addr = baseAddr + off;
  s.mapped = mapped ? (mapped + off) : nullptr;
  return s;
}

VkContext::~VkContext() {
  destroy();
}

void VkContext::destroy() {
  if (device != VK_NULL_HANDLE) {
    vkDeviceWaitIdle(device);
    if (pipelineCache != VK_NULL_HANDLE) {
      vkDestroyPipelineCache(device, pipelineCache, nullptr);
      pipelineCache = VK_NULL_HANDLE;
    }
    if (timeline != VK_NULL_HANDLE) {
      vkDestroySemaphore(device, timeline, nullptr);
      timeline = VK_NULL_HANDLE;
    }
    if (cmdPool != VK_NULL_HANDLE) {
      vkDestroyCommandPool(device, cmdPool, nullptr);
      cmdPool = VK_NULL_HANDLE;
    }
    vkDestroyDevice(device, nullptr);
    device = VK_NULL_HANDLE;
  }
  if (debugMessenger_ != VK_NULL_HANDLE && instance != VK_NULL_HANDLE) {
    auto fn = reinterpret_cast<PFN_vkDestroyDebugUtilsMessengerEXT>(
        vkGetInstanceProcAddr(instance, "vkDestroyDebugUtilsMessengerEXT"));
    if (fn) fn(instance, debugMessenger_, nullptr);
    debugMessenger_ = VK_NULL_HANDLE;
  }
  if (instance != VK_NULL_HANDLE) {
    vkDestroyInstance(instance, nullptr);
    instance = VK_NULL_HANDLE;
  }
}

bool VkContext::init(const VkOptions& opts, std::string& err) {
  uint32_t layerCount = 0;
  vkEnumerateInstanceLayerProperties(&layerCount, nullptr);
  std::vector<VkLayerProperties> availLayers(layerCount);
  vkEnumerateInstanceLayerProperties(&layerCount, availLayers.data());

  uint32_t extCount = 0;
  vkEnumerateInstanceExtensionProperties(nullptr, &extCount, nullptr);
  std::vector<VkExtensionProperties> availInstExts(extCount);
  vkEnumerateInstanceExtensionProperties(nullptr, &extCount, availInstExts.data());

  std::vector<const char*> instLayers;
  std::vector<const char*> instExts;
  bool useDebugUtils = false;
  if (opts.enableValidation && hasLayer(availLayers, "VK_LAYER_KHRONOS_validation")) {
    instLayers.push_back("VK_LAYER_KHRONOS_validation");
    if (hasExtension(availInstExts, VK_EXT_DEBUG_UTILS_EXTENSION_NAME)) {
      instExts.push_back(VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
      useDebugUtils = true;
    }
  } else if (opts.enableValidation) {
    std::fprintf(stderr, "[WARN] VK_LAYER_KHRONOS_validation not available on device\n");
  }

  VkApplicationInfo appInfo{};
  appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
  appInfo.pApplicationName = "haruka-vulkan";
  appInfo.apiVersion = VK_API_VERSION_1_3;

  VkInstanceCreateInfo ici{};
  ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
  ici.pApplicationInfo = &appInfo;
  ici.enabledLayerCount = static_cast<uint32_t>(instLayers.size());
  ici.ppEnabledLayerNames = instLayers.data();
  ici.enabledExtensionCount = static_cast<uint32_t>(instExts.size());
  ici.ppEnabledExtensionNames = instExts.data();

  VkResult res = vkCreateInstance(&ici, nullptr, &instance);
  if (res != VK_SUCCESS) {
    err = "vkCreateInstance failed: " + std::to_string(res);
    return false;
  }

  if (useDebugUtils) {
    auto fn = reinterpret_cast<PFN_vkCreateDebugUtilsMessengerEXT>(
        vkGetInstanceProcAddr(instance, "vkCreateDebugUtilsMessengerEXT"));
    if (fn) {
      VkDebugUtilsMessengerCreateInfoEXT dci{};
      dci.sType = VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT;
      dci.messageSeverity = VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT |
                            VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT;
      dci.messageType = VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT |
                        VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT |
                        VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT;
      dci.pfnUserCallback = debugCallback;
      fn(instance, &dci, nullptr, &debugMessenger_);
    }
  }

  uint32_t gpuCount = 0;
  res = vkEnumeratePhysicalDevices(instance, &gpuCount, nullptr);
  if (res != VK_SUCCESS || gpuCount == 0) {
    err = "no Vulkan physical devices found";
    return false;
  }
  std::vector<VkPhysicalDevice> gpus(gpuCount);
  vkEnumeratePhysicalDevices(instance, &gpuCount, gpus.data());
  physicalDevice = gpus[0];

  VkPhysicalDeviceSubgroupSizeControlProperties sgCtrlProps{};
  sgCtrlProps.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_SIZE_CONTROL_PROPERTIES;
  VkPhysicalDeviceSubgroupProperties sgProps{};
  sgProps.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES;
  sgProps.pNext = &sgCtrlProps;
  VkPhysicalDeviceDriverProperties drvProps{};
  drvProps.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
  drvProps.pNext = &sgProps;
  VkPhysicalDeviceProperties2 props2{};
  props2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
  props2.pNext = &drvProps;
  vkGetPhysicalDeviceProperties2(physicalDevice, &props2);

  deviceName = props2.properties.deviceName;
  driverName = drvProps.driverName;
  driverInfo = drvProps.driverInfo;
  apiVersion = props2.properties.apiVersion;
  subgroupSize = sgProps.subgroupSize;
  minSubgroupSize = sgCtrlProps.minSubgroupSize;
  maxSubgroupSize = sgCtrlProps.maxSubgroupSize;
  maxComputeSharedMemory = props2.properties.limits.maxComputeSharedMemorySize;
  maxStorageBufferRange = props2.properties.limits.maxStorageBufferRange;
  maxPushConstantsSize = props2.properties.limits.maxPushConstantsSize;
  timestampPeriodNs = props2.properties.limits.timestampPeriod;
  canForceSubgroup64 =
      (sgCtrlProps.requiredSubgroupSizeStages & VK_SHADER_STAGE_COMPUTE_BIT) != 0 &&
      minSubgroupSize <= 64 && maxSubgroupSize >= 64;
  if (canForceSubgroup64) {
    subgroupSize = 64;
  }

  vkGetPhysicalDeviceMemoryProperties(physicalDevice, &memProps_);

  // Select queue family (prefer dedicated compute queue without graphics bit).
  uint32_t qfCount = 0;
  vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, &qfCount, nullptr);
  std::vector<VkQueueFamilyProperties> qfs(qfCount);
  vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, &qfCount, qfs.data());

  int bestDedicated = -1;
  int bestAny = -1;
  for (uint32_t i = 0; i < qfCount; i++) {
    if ((qfs[i].queueFlags & VK_QUEUE_COMPUTE_BIT) != 0) {
      if (bestAny < 0) bestAny = static_cast<int>(i);
      if ((qfs[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) == 0 && bestDedicated < 0) {
        bestDedicated = static_cast<int>(i);
      }
    }
  }
  if (bestAny < 0) {
    err = "no compute queue family available";
    return false;
  }
  if (!opts.forceMainQueue && bestDedicated >= 0) {
    queueFamilyIndex = static_cast<uint32_t>(bestDedicated);
    usingDedicatedComputeQueue = true;
  } else {
    queueFamilyIndex = static_cast<uint32_t>(bestAny);
    usingDedicatedComputeQueue = false;
  }
  timestampsSupported = qfs[queueFamilyIndex].timestampValidBits > 0;

  // Device extensions.
  uint32_t devExtCount = 0;
  vkEnumerateDeviceExtensionProperties(physicalDevice, nullptr, &devExtCount, nullptr);
  std::vector<VkExtensionProperties> availDevExts(devExtCount);
  vkEnumerateDeviceExtensionProperties(physicalDevice, nullptr, &devExtCount, availDevExts.data());

  std::vector<const char*> devExts;
  bool enableGlobalPriority = false;
  if (opts.lowGlobalPriority && hasExtension(availDevExts, VK_KHR_GLOBAL_PRIORITY_EXTENSION_NAME)) {
    devExts.push_back(VK_KHR_GLOBAL_PRIORITY_EXTENSION_NAME);
    enableGlobalPriority = true;
  }

  VkDeviceQueueGlobalPriorityCreateInfoKHR prioInfo{};
  prioInfo.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_GLOBAL_PRIORITY_CREATE_INFO_KHR;
  prioInfo.globalPriority = VK_QUEUE_GLOBAL_PRIORITY_LOW_KHR;

  float queuePriority = 1.0f;
  VkDeviceQueueCreateInfo qci{};
  qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
  qci.queueFamilyIndex = queueFamilyIndex;
  qci.queueCount = 1;
  qci.pQueuePriorities = &queuePriority;
  if (enableGlobalPriority) {
    qci.pNext = &prioInfo;
    usingLowPriority = true;
  }

  VkPhysicalDeviceVulkan13Features feat13{};
  feat13.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
  feat13.synchronization2 = VK_TRUE;
  feat13.maintenance4 = VK_TRUE;
  feat13.subgroupSizeControl = VK_TRUE;

  VkPhysicalDeviceVulkan12Features feat12{};
  feat12.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
  feat12.pNext = &feat13;
  feat12.bufferDeviceAddress = VK_TRUE;
  feat12.timelineSemaphore = VK_TRUE;
  feat12.scalarBlockLayout = VK_TRUE;
  feat12.shaderFloat16 = VK_TRUE;

  VkPhysicalDeviceFeatures2 feat2{};
  feat2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
  feat2.pNext = &feat12;

  VkDeviceCreateInfo dci{};
  dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
  dci.pNext = &feat2;
  dci.queueCreateInfoCount = 1;
  dci.pQueueCreateInfos = &qci;
  dci.enabledExtensionCount = static_cast<uint32_t>(devExts.size());
  dci.ppEnabledExtensionNames = devExts.data();

  res = vkCreateDevice(physicalDevice, &dci, nullptr, &device);
  if (res != VK_SUCCESS && enableGlobalPriority) {
    // Fallback without global priority if driver rejects LOW priority.
    qci.pNext = nullptr;
    devExts.clear();
    dci.enabledExtensionCount = 0;
    dci.ppEnabledExtensionNames = nullptr;
    usingLowPriority = false;
    res = vkCreateDevice(physicalDevice, &dci, nullptr, &device);
  }
  if (res != VK_SUCCESS) {
    err = "vkCreateDevice failed: " + std::to_string(res);
    return false;
  }

  vkGetDeviceQueue(device, queueFamilyIndex, 0, &queue);

  VkCommandPoolCreateInfo cpci{};
  cpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
  cpci.queueFamilyIndex = queueFamilyIndex;
  cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT | VK_COMMAND_POOL_CREATE_TRANSIENT_BIT;
  res = vkCreateCommandPool(device, &cpci, nullptr, &cmdPool);
  if (res != VK_SUCCESS) {
    err = "vkCreateCommandPool failed: " + std::to_string(res);
    return false;
  }

  VkSemaphoreTypeCreateInfo stci{};
  stci.sType = VK_STRUCTURE_TYPE_SEMAPHORE_TYPE_CREATE_INFO;
  stci.semaphoreType = VK_SEMAPHORE_TYPE_TIMELINE;
  stci.initialValue = 0;
  VkSemaphoreCreateInfo sci{};
  sci.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO;
  sci.pNext = &stci;
  res = vkCreateSemaphore(device, &sci, nullptr, &timeline);
  if (res != VK_SUCCESS) {
    err = "vkCreateSemaphore (timeline) failed: " + std::to_string(res);
    return false;
  }

  // Load persisted pipeline cache if available.
  std::vector<uint8_t> cacheData;
  if (!opts.pipelineCachePath.empty()) {
    std::ifstream ifs(opts.pipelineCachePath, std::ios::binary | std::ios::ate);
    if (ifs) {
      std::streamsize sz = ifs.tellg();
      if (sz > 0) {
        cacheData.resize(static_cast<size_t>(sz));
        ifs.seekg(0);
        ifs.read(reinterpret_cast<char*>(cacheData.data()), sz);
        pipelineCacheLoaded = true;
      }
    }
  }
  VkPipelineCacheCreateInfo pcci{};
  pcci.sType = VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO;
  pcci.initialDataSize = cacheData.size();
  pcci.pInitialData = cacheData.empty() ? nullptr : cacheData.data();
  res = vkCreatePipelineCache(device, &pcci, nullptr, &pipelineCache);
  if (res != VK_SUCCESS) {
    pcci.initialDataSize = 0;
    pcci.pInitialData = nullptr;
    pipelineCacheLoaded = false;
    res = vkCreatePipelineCache(device, &pcci, nullptr, &pipelineCache);
    if (res != VK_SUCCESS) {
      err = "vkCreatePipelineCache failed: " + std::to_string(res);
      return false;
    }
  }
  return true;
}

uint32_t VkContext::findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags required,
                                   VkMemoryPropertyFlags preferred, bool* outCoherent) const {
  uint32_t fallback = UINT32_MAX;
  for (uint32_t i = 0; i < memProps_.memoryTypeCount; i++) {
    if ((typeBits & (1u << i)) == 0) continue;
    auto flags = memProps_.memoryTypes[i].propertyFlags;
    if ((flags & required) != required) continue;
    if ((flags & preferred) == preferred) {
      if (outCoherent) *outCoherent = (flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
      return i;
    }
    if (fallback == UINT32_MAX) {
      fallback = i;
      if (outCoherent) *outCoherent = (flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
    }
  }
  return fallback;
}

bool VkContext::createArena(VkDeviceSize capacity, bool hostVisible, bool preferCached,
                            VkArena& out, std::string& err) {
  out = VkArena{};
  out.capacity = alignUp(capacity, 256);

  VkBufferCreateInfo bci{};
  bci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
  bci.size = out.capacity;
  bci.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT |
              VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT |
              VK_BUFFER_USAGE_TRANSFER_SRC_BIT |
              VK_BUFFER_USAGE_TRANSFER_DST_BIT;
  bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;

  VkResult res = vkCreateBuffer(device, &bci, nullptr, &out.buffer);
  if (res != VK_SUCCESS) {
    err = "vkCreateBuffer failed: " + std::to_string(res);
    return false;
  }

  VkMemoryRequirements mr{};
  vkGetBufferMemoryRequirements(device, out.buffer, &mr);

  VkMemoryPropertyFlags req = hostVisible
      ? (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)
      : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
  VkMemoryPropertyFlags pref = hostVisible
      ? (VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
         VK_MEMORY_PROPERTY_HOST_COHERENT_BIT |
         (preferCached ? VK_MEMORY_PROPERTY_HOST_CACHED_BIT : 0u))
      : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;

  uint32_t memType = findMemoryType(mr.memoryTypeBits, req, pref, &out.hostCoherent);
  if (memType == UINT32_MAX && hostVisible) {
    memType = findMemoryType(mr.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
                             VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, &out.hostCoherent);
  }
  if (memType == UINT32_MAX) {
    err = "no suitable Vulkan memory type for arena";
    vkDestroyBuffer(device, out.buffer, nullptr);
    out.buffer = VK_NULL_HANDLE;
    return false;
  }

  VkMemoryAllocateFlagsInfo afi{};
  afi.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_FLAGS_INFO;
  afi.flags = VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT;

  VkMemoryAllocateInfo mai{};
  mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
  mai.pNext = &afi;
  mai.allocationSize = mr.size;
  mai.memoryTypeIndex = memType;

  res = vkAllocateMemory(device, &mai, nullptr, &out.memory);
  if (res != VK_SUCCESS) {
    err = "vkAllocateMemory failed (" + std::to_string(mr.size) + " B): " + std::to_string(res);
    vkDestroyBuffer(device, out.buffer, nullptr);
    out.buffer = VK_NULL_HANDLE;
    return false;
  }

  res = vkBindBufferMemory(device, out.buffer, out.memory, 0);
  if (res != VK_SUCCESS) {
    err = "vkBindBufferMemory failed: " + std::to_string(res);
    destroyArena(out);
    return false;
  }

  VkBufferDeviceAddressInfo bdai{};
  bdai.sType = VK_STRUCTURE_TYPE_BUFFER_DEVICE_ADDRESS_INFO;
  bdai.buffer = out.buffer;
  out.baseAddr = vkGetBufferDeviceAddress(device, &bdai);

  if (hostVisible) {
    void* ptr = nullptr;
    res = vkMapMemory(device, out.memory, 0, VK_WHOLE_SIZE, 0, &ptr);
    if (res != VK_SUCCESS) {
      err = "vkMapMemory failed: " + std::to_string(res);
      destroyArena(out);
      return false;
    }
    out.mapped = static_cast<uint8_t*>(ptr);
  }
  return true;
}

void VkContext::destroyArena(VkArena& arena) {
  if (arena.mapped && arena.memory != VK_NULL_HANDLE) {
    vkUnmapMemory(device, arena.memory);
    arena.mapped = nullptr;
  }
  if (arena.buffer != VK_NULL_HANDLE) {
    vkDestroyBuffer(device, arena.buffer, nullptr);
    arena.buffer = VK_NULL_HANDLE;
  }
  if (arena.memory != VK_NULL_HANDLE) {
    vkFreeMemory(device, arena.memory, nullptr);
    arena.memory = VK_NULL_HANDLE;
  }
  arena.baseAddr = 0;
  arena.capacity = 0;
  arena.head = 0;
}

VkShaderModule VkContext::createShaderModule(const uint32_t* words, size_t byteSize, std::string& err) {
  VkShaderModuleCreateInfo smci{};
  smci.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
  smci.codeSize = byteSize;
  smci.pCode = words;
  VkShaderModule mod = VK_NULL_HANDLE;
  VkResult res = vkCreateShaderModule(device, &smci, nullptr, &mod);
  if (res != VK_SUCCESS) {
    err = "vkCreateShaderModule failed: " + std::to_string(res);
    return VK_NULL_HANDLE;
  }
  return mod;
}

VkPipelineLayout VkContext::createPushConstLayout(uint32_t pushBytes, std::string& err) {
  VkPushConstantRange pcr{};
  pcr.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
  pcr.offset = 0;
  pcr.size = pushBytes;
  VkPipelineLayoutCreateInfo plci{};
  plci.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
  plci.pushConstantRangeCount = pushBytes > 0 ? 1 : 0;
  plci.pPushConstantRanges = pushBytes > 0 ? &pcr : nullptr;
  VkPipelineLayout layout = VK_NULL_HANDLE;
  VkResult res = vkCreatePipelineLayout(device, &plci, nullptr, &layout);
  if (res != VK_SUCCESS) {
    err = "vkCreatePipelineLayout failed: " + std::to_string(res);
    return VK_NULL_HANDLE;
  }
  return layout;
}

VkPipeline VkContext::createComputePipeline(VkShaderModule mod, VkPipelineLayout layout,
                                            const VkSpecializationInfo* specInfo,
                                            bool forceSubgroup64, std::string& err) {
  VkPipelineShaderStageRequiredSubgroupSizeCreateInfo reqSg{};
  reqSg.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_REQUIRED_SUBGROUP_SIZE_CREATE_INFO;
  reqSg.requiredSubgroupSize = 64;

  VkPipelineShaderStageCreateInfo stage{};
  stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
  stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
  stage.module = mod;
  stage.pName = "main";
  stage.pSpecializationInfo = specInfo;
  if (forceSubgroup64 && canForceSubgroup64) {
    stage.pNext = &reqSg;
  }

  VkComputePipelineCreateInfo cpci{};
  cpci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
  cpci.stage = stage;
  cpci.layout = layout;

  VkPipeline pipe = VK_NULL_HANDLE;
  VkResult res = vkCreateComputePipelines(device, pipelineCache, 1, &cpci, nullptr, &pipe);
  if (res != VK_SUCCESS) {
    err = "vkCreateComputePipelines failed: " + std::to_string(res);
    return VK_NULL_HANDLE;
  }
  return pipe;
}

bool VkContext::savePipelineCache(const std::string& path, std::string& err) const {
  if (path.empty() || pipelineCache == VK_NULL_HANDLE) return true;
  size_t sz = 0;
  VkResult res = vkGetPipelineCacheData(device, pipelineCache, &sz, nullptr);
  if (res != VK_SUCCESS || sz == 0) return true;
  std::vector<uint8_t> data(sz);
  res = vkGetPipelineCacheData(device, pipelineCache, &sz, data.data());
  if (res != VK_SUCCESS) {
    err = "vkGetPipelineCacheData failed: " + std::to_string(res);
    return false;
  }
  std::ofstream ofs(path, std::ios::binary | std::ios::trunc);
  if (!ofs) {
    err = "failed to write pipeline cache: " + path;
    return false;
  }
  ofs.write(reinterpret_cast<const char*>(data.data()), static_cast<std::streamsize>(sz));
  return true;
}

bool VkContext::beginOneShot(VkCommandBuffer& cmd, std::string& err) {
  VkCommandBufferAllocateInfo cbai{};
  cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
  cbai.commandPool = cmdPool;
  cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
  cbai.commandBufferCount = 1;
  VkResult res = vkAllocateCommandBuffers(device, &cbai, &cmd);
  if (res != VK_SUCCESS) {
    err = "vkAllocateCommandBuffers failed: " + std::to_string(res);
    return false;
  }
  VkCommandBufferBeginInfo cbbi{};
  cbbi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
  cbbi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
  res = vkBeginCommandBuffer(cmd, &cbbi);
  if (res != VK_SUCCESS) {
    err = "vkBeginCommandBuffer failed: " + std::to_string(res);
    vkFreeCommandBuffers(device, cmdPool, 1, &cmd);
    cmd = VK_NULL_HANDLE;
    return false;
  }
  return true;
}

bool VkContext::endAndWaitOneShot(VkCommandBuffer cmd, std::string& err) {
  VkResult res = vkEndCommandBuffer(cmd);
  if (res != VK_SUCCESS) {
    err = "vkEndCommandBuffer failed: " + std::to_string(res);
    vkFreeCommandBuffers(device, cmdPool, 1, &cmd);
    return false;
  }
  uint64_t val = submitChunk(cmd, err);
  if (val == 0) {
    vkFreeCommandBuffers(device, cmdPool, 1, &cmd);
    return false;
  }
  bool ok = waitTimeline(val, err);
  vkFreeCommandBuffers(device, cmdPool, 1, &cmd);
  return ok;
}

uint64_t VkContext::submitChunk(VkCommandBuffer cmd, std::string& err) {
  uint64_t sigVal = ++timelineValue;
  VkCommandBufferSubmitInfo cbsi{};
  cbsi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_SUBMIT_INFO;
  cbsi.commandBuffer = cmd;

  VkSemaphoreSubmitInfo ssi{};
  ssi.sType = VK_STRUCTURE_TYPE_SEMAPHORE_SUBMIT_INFO;
  ssi.semaphore = timeline;
  ssi.value = sigVal;
  ssi.stageMask = VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;

  VkSubmitInfo2 si{};
  si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO_2;
  si.commandBufferInfoCount = 1;
  si.pCommandBufferInfos = &cbsi;
  si.signalSemaphoreInfoCount = 1;
  si.pSignalSemaphoreInfos = &ssi;

  VkResult res = vkQueueSubmit2(queue, 1, &si, VK_NULL_HANDLE);
  if (res != VK_SUCCESS) {
    err = "vkQueueSubmit2 failed: " + std::to_string(res);
    return 0;
  }
  return sigVal;
}

bool VkContext::waitTimeline(uint64_t value, std::string& err) {
  VkSemaphoreWaitInfo swi{};
  swi.sType = VK_STRUCTURE_TYPE_SEMAPHORE_WAIT_INFO;
  swi.semaphoreCount = 1;
  swi.pSemaphores = &timeline;
  swi.pValues = &value;
  VkResult res = vkWaitSemaphores(device, &swi, UINT64_MAX);
  if (res != VK_SUCCESS) {
    err = "vkWaitSemaphores failed: " + std::to_string(res);
    return false;
  }
  return true;
}

void VkContext::computeBarrier(VkCommandBuffer cmd) {
  VkMemoryBarrier2 mb{};
  mb.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER_2;
  mb.srcStageMask = VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
  mb.srcAccessMask = VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT;
  mb.dstStageMask = VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
  mb.dstAccessMask = VK_ACCESS_2_SHADER_STORAGE_READ_BIT | VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT;
  VkDependencyInfo di{};
  di.sType = VK_STRUCTURE_TYPE_DEPENDENCY_INFO;
  di.memoryBarrierCount = 1;
  di.pMemoryBarriers = &mb;
  vkCmdPipelineBarrier2(cmd, &di);
}

void VkContext::transferToComputeBarrier(VkCommandBuffer cmd) {
  VkMemoryBarrier2 mb{};
  mb.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER_2;
  mb.srcStageMask = VK_PIPELINE_STAGE_2_TRANSFER_BIT;
  mb.srcAccessMask = VK_ACCESS_2_TRANSFER_WRITE_BIT;
  mb.dstStageMask = VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
  mb.dstAccessMask = VK_ACCESS_2_SHADER_STORAGE_READ_BIT | VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT;
  VkDependencyInfo di{};
  di.sType = VK_STRUCTURE_TYPE_DEPENDENCY_INFO;
  di.memoryBarrierCount = 1;
  di.pMemoryBarriers = &mb;
  vkCmdPipelineBarrier2(cmd, &di);
}

void VkContext::computeToTransferBarrier(VkCommandBuffer cmd) {
  VkMemoryBarrier2 mb{};
  mb.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER_2;
  mb.srcStageMask = VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
  mb.srcAccessMask = VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT;
  mb.dstStageMask = VK_PIPELINE_STAGE_2_TRANSFER_BIT;
  mb.dstAccessMask = VK_ACCESS_2_TRANSFER_READ_BIT;
  VkDependencyInfo di{};
  di.sType = VK_STRUCTURE_TYPE_DEPENDENCY_INFO;
  di.memoryBarrierCount = 1;
  di.pMemoryBarriers = &mb;
  vkCmdPipelineBarrier2(cmd, &di);
}

void VkContext::computeToHostBarrier(VkCommandBuffer cmd) {
  VkMemoryBarrier2 mb{};
  mb.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER_2;
  mb.srcStageMask = VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
  mb.srcAccessMask = VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT;
  mb.dstStageMask = VK_PIPELINE_STAGE_2_HOST_BIT;
  mb.dstAccessMask = VK_ACCESS_2_HOST_READ_BIT;
  VkDependencyInfo di{};
  di.sType = VK_STRUCTURE_TYPE_DEPENDENCY_INFO;
  di.memoryBarrierCount = 1;
  di.pMemoryBarriers = &mb;
  vkCmdPipelineBarrier2(cmd, &di);
}

bool VkContext::createTempUploadBuffer(const void* data, size_t bytes, VkArena& outArena,
                                       VkSlice& outSlice, std::string& err) {
  VkDeviceSize cap = std::max<VkDeviceSize>(256, alignUp(bytes, 4));
  if (!createArena(cap, true, false, outArena, err)) return false;
  outSlice = outArena.alloc(cap, 256);
  std::memcpy(outSlice.mapped, data, bytes);
  if (cap > bytes) std::memset(outSlice.mapped + bytes, 0, cap - bytes);
  return true;
}

bool VkContext::uploadInto(VkArena& dstArena, const void* data, size_t bytes, VkSlice& outSlice,
                           std::string& err, VkDeviceSize align) {
  VkDeviceSize padded = alignUp(std::max<size_t>(4, bytes), 4);
  outSlice = dstArena.alloc(padded, align);
  if (dstArena.mapped) {
    std::memcpy(outSlice.mapped, data, bytes);
    if (padded > bytes) std::memset(outSlice.mapped + bytes, 0, padded - bytes);
    return true;
  }
  VkArena staging;
  VkSlice sSlice;
  if (!createTempUploadBuffer(data, bytes, staging, sSlice, err)) return false;
  VkCommandBuffer cmd = VK_NULL_HANDLE;
  bool ok = beginOneShot(cmd, err);
  if (ok) {
    VkBufferCopy region{};
    region.srcOffset = sSlice.offset;
    region.dstOffset = outSlice.offset;
    region.size = padded;
    vkCmdCopyBuffer(cmd, staging.buffer, dstArena.buffer, 1, &region);
    ok = endAndWaitOneShot(cmd, err);
  }
  destroyArena(staging);
  return ok;
}

} // namespace haruka
