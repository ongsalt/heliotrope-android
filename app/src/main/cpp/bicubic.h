#pragma once

#include <cstdint>
#include <vector>

namespace haruka {

struct BicubicCoeffs {
  std::vector<int32_t> kk;     // [out, ksize] fixed-point (22 fraction bits)
  std::vector<int32_t> bounds; // [out, 2] (first tap, tap count)
  int ksize = 0;
};

struct ResamplePass {
  int axis = 0; // 0 = horizontal, 1 = vertical
  BicubicCoeffs coeffs;
  int outW = 0;
  int outH = 0;
  int top = 0;
  int left = 0;
  int regH = 0;
  int regW = 0;
  int srcW = 0;
  int row0 = 0;
};

// Pillow's precompute_coeffs + normalize_coeffs_8bpc for BICUBIC (a=-0.5).
BicubicCoeffs computeBicubicCoeffs(int inSize, int outSize);

// Plans 1 or 2 separable Pillow-exact bicubic letterbox passes onto imgSize x imgSize.
std::vector<ResamplePass> planBicubicResizePad(int srcW, int srcH, int imgSize);

// CPU Pillow-exact alpha-over-white + letterboxed BICUBIC resize of unpremultiplied RGBA8
// directly into packed FP16 patches buffer [grid*grid, kpad] (values 0..255, zero-padded tail).
void preprocessRgbaToPatches(const uint8_t* rgba, int srcW, int srcH,
                             int imgSize, int patchSize, int kpad,
                             uint16_t* outPatches);

} // namespace haruka
