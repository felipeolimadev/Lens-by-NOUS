#pragma once

#include <cstddef>
#include <vector>

namespace nous::hdrplus {

struct PlaneFrame {
    int width{};
    int height{};
    std::vector<float> samples;
};

struct Alignment {
    float dx{};
    float dy{};
    float residual{};
    float weight{1.0F};
    bool rejected{};
};

std::vector<Alignment> estimate_alignments(const std::vector<PlaneFrame>& frames,
                                           float noise_sigma);

std::vector<float> merge_plane_wiener(const std::vector<PlaneFrame>& frames,
                                      float noise_sigma,
                                      int tile_size = 16);

std::vector<float> merge_plane_temporal_median(const std::vector<PlaneFrame>& frames);

}  // namespace nous::hdrplus
