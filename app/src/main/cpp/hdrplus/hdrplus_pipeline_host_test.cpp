#include "hdrplus_pipeline.h"

#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstddef>
#include <vector>

namespace {

float scene(float x, float y) {
    const float gradient = 0.35F + 0.25F * std::sin(x * 0.11F) + 0.20F * std::cos(y * 0.07F);
    const float detail = ((static_cast<int>(x) + static_cast<int>(y)) & 1) == 0 ? 0.08F : -0.08F;
    return std::clamp(gradient + detail, 0.0F, 0.98F);
}

nous::hdrplus::PlaneFrame shifted_frame(int width, int height, float dx, float dy,
                                        bool localized_motion, int frame_index) {
    nous::hdrplus::PlaneFrame frame{width, height, std::vector<float>(width * height)};
    for (int y = 0; y < height; ++y) {
        for (int x = 0; x < width; ++x) {
            const float source_x = std::clamp(x - dx, 0.0F, static_cast<float>(width - 1));
            const float source_y = std::clamp(y - dy, 0.0F, static_cast<float>(height - 1));
            const float noise = 0.004F * std::sin((x + 3 * y + frame_index) * 0.37F);
            float value = scene(source_x, source_y) + noise;
            if (localized_motion && x >= 24 && x < 40 && y >= 20 && y < 44) value = 0.98F;
            frame.samples[static_cast<std::size_t>(y * width + x)] = std::clamp(value, 0.0F, 1.0F);
        }
    }
    return frame;
}

}  // namespace

int main() {
    constexpr int width = 64;
    constexpr int height = 64;
    const std::vector<nous::hdrplus::PlaneFrame> frames{
        shifted_frame(width, height, 0.0F, 0.0F, false, 0),
        shifted_frame(width, height, 0.65F, -0.40F, false, 1),
        shifted_frame(width, height, -0.75F, 0.50F, false, 2),
        shifted_frame(width, height, 0.35F, 0.25F, true, 3),
    };
    const auto alignments = nous::hdrplus::estimate_alignments(frames, 0.02F);
    assert(alignments.size() == frames.size());
    assert(std::hypot(alignments[1].dx - 0.65F, alignments[1].dy + 0.40F) < 0.8F);
    assert(std::hypot(alignments[2].dx + 0.75F, alignments[2].dy - 0.50F) < 0.8F);
    assert(alignments[3].rejected || alignments[3].weight < 0.5F);

    const auto fused = nous::hdrplus::merge_plane_wiener(frames, 0.02F);
    assert(fused.size() == frames.front().samples.size());
    float detail_energy = 0.0F;
    float highlight_max = 0.0F;
    float static_error = 0.0F;
    int static_count = 0;
    for (int y = 0; y < height; ++y) {
        for (int x = 0; x < width; ++x) {
            const auto index = static_cast<std::size_t>(y * width + x);
            highlight_max = std::max(highlight_max, fused[index]);
            if (x > 2 && y > 2 && x + 2 < width && y + 2 < height) {
                detail_energy += std::abs(fused[index] - fused[index - 1]);
            }
            if (!(x >= 24 && x < 40 && y >= 20 && y < 44)) {
                static_error += std::abs(fused[index] - frames.front().samples[index]);
                ++static_count;
            }
        }
    }
    assert(highlight_max <= 1.0F);
    assert(highlight_max > 0.80F);
    assert(detail_energy / static_cast<float>(width * height) > 0.01F);
    assert(static_error / static_cast<float>(static_count) < 0.15F);
    return 0;
}
