#include "bicubic.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace haruka {

namespace {

BicubicCoeffs identityCoeffs(int n) {
  BicubicCoeffs c;
  c.ksize = 1;
  c.kk.assign(static_cast<size_t>(n), 1 << 22);
  c.bounds.assign(static_cast<size_t>(n) * 2, 0);
  for (int i = 0; i < n; i++) {
    c.bounds[i * 2] = i;
    c.bounds[i * 2 + 1] = 1;
  }
  return c;
}

inline void overWhite(uint8_t r, uint8_t g, uint8_t b, uint8_t a, int32_t& outR, int32_t& outG, int32_t& outB) {
  if (a == 0) {
    outR = outG = outB = 255;
    return;
  }
  if (a == 255) {
    outR = r;
    outG = g;
    outB = b;
    return;
  }
  const uint32_t inv = 255u - a;
  auto blend = [a, inv](uint32_t ch) -> int32_t {
    const uint32_t t = 128u * (ch * a + 255u * inv) + 16384u;
    return static_cast<int32_t>((((t >> 8u) + t) >> 8u) >> 7u);
  };
  outR = blend(r);
  outG = blend(g);
  outB = blend(b);
}

inline int32_t clamp255(int32_t v) {
  return v < 0 ? 0 : (v > 255 ? 255 : v);
}

const uint16_t* uint8ToHalfLut() {
  static uint16_t lut[256];
  static bool init = false;
  if (!init) {
    lut[0] = 0;
    for (int i = 1; i < 256; i++) {
      int msb = 31 - __builtin_clz(static_cast<unsigned>(i));
      uint32_t mant = static_cast<uint32_t>(i - (1 << msb)) << (10 - msb);
      lut[i] = static_cast<uint16_t>(((msb + 15) << 10) | mant);
    }
    init = true;
  }
  return lut;
}

} // namespace

// Exact port of Pillow's precompute_coeffs + normalize_coeffs_8bpc (BICUBIC a=-0.5)
// and foidfinder/packages/engine/src/webgpu/bicubic.ts.
BicubicCoeffs computeBicubicCoeffs(int inSize, int outSize) {
  const double scale = static_cast<double>(inSize) / static_cast<double>(outSize);
  const double filterscale = std::max(scale, 1.0);
  const double support = 2.0 * filterscale;
  const int ksize = static_cast<int>(std::ceil(support)) * 2 + 1;
  BicubicCoeffs c;
  c.ksize = ksize;
  c.kk.assign(static_cast<size_t>(outSize) * ksize, 0);
  c.bounds.assign(static_cast<size_t>(outSize) * 2, 0);
  std::vector<double> w(ksize, 0.0);

  for (int i = 0; i < outSize; i++) {
    const double center = (i + 0.5) * scale;
    const int xmin = std::max(static_cast<int>(std::trunc(center - support + 0.5)), 0);
    const int xmax = std::min(static_cast<int>(std::trunc(center + support + 0.5)), inSize) - xmin;
    double ww = 0.0;
    for (int t = 0; t < ksize; t++) {
      double v = 0.0;
      if (t < xmax) {
        const double x = std::abs((t + xmin - center + 0.5) * (1.0 / filterscale));
        if (x < 1.0) {
          v = (1.5 * x - 2.5) * x * x + 1.0;
        } else if (x < 2.0) {
          v = (((x - 5.0) * x + 8.0) * x - 4.0) * -0.5;
        }
      }
      w[t] = v;
      ww += v;
    }
    for (int t = 0; t < ksize; t++) {
      const double v = (ww != 0.0) ? (w[t] / ww) : w[t];
      const double scaled = v < 0.0 ? (-0.5 + v * static_cast<double>(1 << 22))
                                    : (0.5 + v * static_cast<double>(1 << 22));
      c.kk[static_cast<size_t>(i) * ksize + t] = static_cast<int32_t>(std::trunc(scaled));
    }
    c.bounds[i * 2] = xmin;
    c.bounds[i * 2 + 1] = xmax;
  }
  return c;
}

std::vector<ResamplePass> planBicubicResizePad(int srcW, int srcH, int imgSize) {
  if (srcW == imgSize && srcH == imgSize) {
    ResamplePass p;
    p.axis = 0;
    p.coeffs = identityCoeffs(imgSize);
    p.outW = imgSize;
    p.outH = imgSize;
    p.top = 0;
    p.left = 0;
    p.regH = imgSize;
    p.regW = imgSize;
    p.srcW = srcW;
    p.row0 = 0;
    return {std::move(p)};
  }

  const double r = std::min(static_cast<double>(imgSize) / srcW, static_cast<double>(imgSize) / srcH);
  const int nw = std::max(1, static_cast<int>(std::trunc(srcW * r)));
  const int nh = std::max(1, static_cast<int>(std::trunc(srcH * r)));
  const int top = (imgSize - nh) / 2;
  const int left = (imgSize - nw) / 2;
  BicubicCoeffs ch = computeBicubicCoeffs(srcW, nw);
  BicubicCoeffs cv = computeBicubicCoeffs(srcH, nh);

  if (srcH - nh > 0 && srcH - nh > (srcW - nw) * 2) {
    ResamplePass p0{1, std::move(cv), srcW, nh, 0, 0, nh, srcW, srcW, 0};
    ResamplePass p1{0, std::move(ch), imgSize, imgSize, top, left, nh, nw, srcW, 0};
    return {std::move(p0), std::move(p1)};
  }

  const int row0 = cv.bounds[0];
  const int last = (nh - 1) * 2;
  const int rows = cv.bounds[last] + cv.bounds[last + 1] - row0;
  for (int i = 0; i < nh; i++) {
    cv.bounds[i * 2] -= row0;
  }
  ResamplePass p0{0, std::move(ch), nw, rows, 0, 0, rows, nw, srcW, row0};
  ResamplePass p1{1, std::move(cv), imgSize, imgSize, top, left, nh, nw, nw, 0};
  return {std::move(p0), std::move(p1)};
}

void preprocessRgbaToPatches(const uint8_t* rgba, int srcW, int srcH,
                             int imgSize, int patchSize, int kpad,
                             uint16_t* outPatches) {
  const int grid = imgSize / patchSize;
  const int numPatches = grid * grid;
  const uint16_t* lut = uint8ToHalfLut();
  const uint16_t half255 = lut[255];

  std::memset(outPatches, 0, static_cast<size_t>(numPatches) * kpad * sizeof(uint16_t));

  auto putPixel = [&](int x, int y, uint8_t r, uint8_t g, uint8_t b) {
    const int row = (y / patchSize) * grid + (x / patchSize);
    const int col = ((y % patchSize) * patchSize + (x % patchSize)) * 3;
    const size_t o = static_cast<size_t>(row) * kpad + col;
    outPatches[o] = lut[r];
    outPatches[o + 1] = lut[g];
    outPatches[o + 2] = lut[b];
  };

  if (srcW == imgSize && srcH == imgSize) {
    for (int y = 0; y < imgSize; y++) {
      const uint8_t* srcRow = rgba + static_cast<size_t>(y) * srcW * 4;
      for (int x = 0; x < imgSize; x++) {
        int32_t r, g, b;
        overWhite(srcRow[x * 4], srcRow[x * 4 + 1], srcRow[x * 4 + 2], srcRow[x * 4 + 3], r, g, b);
        putPixel(x, y, static_cast<uint8_t>(r), static_cast<uint8_t>(g), static_cast<uint8_t>(b));
      }
    }
    return;
  }

  for (int y = 0; y < imgSize; y++) {
    for (int x = 0; x < imgSize; x++) {
      const int row = (y / patchSize) * grid + (x / patchSize);
      const int col = ((y % patchSize) * patchSize + (x % patchSize)) * 3;
      const size_t o = static_cast<size_t>(row) * kpad + col;
      outPatches[o] = half255;
      outPatches[o + 1] = half255;
      outPatches[o + 2] = half255;
    }
  }

  auto passes = planBicubicResizePad(srcW, srcH, imgSize);
  const auto& p0 = passes[0];
  const auto& p1 = passes[1];
  std::vector<uint8_t> mid(static_cast<size_t>(p0.outH) * p0.outW * 3);

  if (p0.axis == 1) {
    for (int y = 0; y < p0.outH; y++) {
      const int first = p0.coeffs.bounds[y * 2];
      const int taps = p0.coeffs.bounds[y * 2 + 1];
      const int32_t* krow = &p0.coeffs.kk[static_cast<size_t>(y) * p0.coeffs.ksize];
      uint8_t* dstRow = &mid[static_cast<size_t>(y) * p0.outW * 3];
      for (int x = 0; x < p0.outW; x++) {
        int32_t sr = 1 << 21, sg = 1 << 21, sb = 1 << 21;
        for (int t = 0; t < taps; t++) {
          const uint8_t* p = rgba + (static_cast<size_t>(first + t) * srcW + x) * 4;
          int32_t r, g, b;
          overWhite(p[0], p[1], p[2], p[3], r, g, b);
          const int32_t k = krow[t];
          sr += r * k;
          sg += g * k;
          sb += b * k;
        }
        dstRow[x * 3] = static_cast<uint8_t>(clamp255(sr >> 22));
        dstRow[x * 3 + 1] = static_cast<uint8_t>(clamp255(sg >> 22));
        dstRow[x * 3 + 2] = static_cast<uint8_t>(clamp255(sb >> 22));
      }
    }
    for (int y = 0; y < p1.regH; y++) {
      const uint8_t* srcRow = &mid[static_cast<size_t>(y) * p1.srcW * 3];
      for (int x = 0; x < p1.regW; x++) {
        const int first = p1.coeffs.bounds[x * 2];
        const int taps = p1.coeffs.bounds[x * 2 + 1];
        const int32_t* krow = &p1.coeffs.kk[static_cast<size_t>(x) * p1.coeffs.ksize];
        int32_t sr = 1 << 21, sg = 1 << 21, sb = 1 << 21;
        for (int t = 0; t < taps; t++) {
          const uint8_t* p = srcRow + (first + t) * 3;
          const int32_t k = krow[t];
          sr += p[0] * k;
          sg += p[1] * k;
          sb += p[2] * k;
        }
        putPixel(p1.left + x, p1.top + y,
                 static_cast<uint8_t>(clamp255(sr >> 22)),
                 static_cast<uint8_t>(clamp255(sg >> 22)),
                 static_cast<uint8_t>(clamp255(sb >> 22)));
      }
    }
  } else {
    for (int ry = 0; ry < p0.outH; ry++) {
      const uint8_t* srcRow = rgba + static_cast<size_t>(p0.row0 + ry) * srcW * 4;
      uint8_t* dstRow = &mid[static_cast<size_t>(ry) * p0.outW * 3];
      for (int x = 0; x < p0.outW; x++) {
        const int first = p0.coeffs.bounds[x * 2];
        const int taps = p0.coeffs.bounds[x * 2 + 1];
        const int32_t* krow = &p0.coeffs.kk[static_cast<size_t>(x) * p0.coeffs.ksize];
        int32_t sr = 1 << 21, sg = 1 << 21, sb = 1 << 21;
        for (int t = 0; t < taps; t++) {
          const uint8_t* p = srcRow + (first + t) * 4;
          int32_t r, g, b;
          overWhite(p[0], p[1], p[2], p[3], r, g, b);
          const int32_t k = krow[t];
          sr += r * k;
          sg += g * k;
          sb += b * k;
        }
        dstRow[x * 3] = static_cast<uint8_t>(clamp255(sr >> 22));
        dstRow[x * 3 + 1] = static_cast<uint8_t>(clamp255(sg >> 22));
        dstRow[x * 3 + 2] = static_cast<uint8_t>(clamp255(sb >> 22));
      }
    }
    for (int y = 0; y < p1.regH; y++) {
      const int first = p1.coeffs.bounds[y * 2];
      const int taps = p1.coeffs.bounds[y * 2 + 1];
      const int32_t* krow = &p1.coeffs.kk[static_cast<size_t>(y) * p1.coeffs.ksize];
      for (int x = 0; x < p1.regW; x++) {
        int32_t sr = 1 << 21, sg = 1 << 21, sb = 1 << 21;
        for (int t = 0; t < taps; t++) {
          const uint8_t* p = &mid[(static_cast<size_t>(first + t) * p1.srcW + x) * 3];
          const int32_t k = krow[t];
          sr += p[0] * k;
          sg += p[1] * k;
          sb += p[2] * k;
        }
        putPixel(p1.left + x, p1.top + y,
                 static_cast<uint8_t>(clamp255(sr >> 22)),
                 static_cast<uint8_t>(clamp255(sg >> 22)),
                 static_cast<uint8_t>(clamp255(sb >> 22)));
      }
    }
  }
}

} // namespace haruka
