#include "hdrplus_pipeline.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <limits>
#include <numeric>

namespace nous::hdrplus {
namespace {

constexpr float kPi{3.14159265358979323846F};
constexpr int kPyramidLevels{4};
constexpr int kPyramidMaxSide{128};
constexpr int kTileStride{8};
constexpr float kMotionRejectFloor{0.08F};
constexpr float kMaxGlobalShift{32.0F};

using Complex = std::complex<float>;

bool valid_frame(const PlaneFrame& frame) {
    return frame.width > 0 && frame.height > 0 &&
           frame.samples.size() == static_cast<std::size_t>(frame.width * frame.height);
}

float sample_bilinear(const PlaneFrame& frame, float x, float y) {
    if (!valid_frame(frame)) return 0.0F;
    const float clamped_x = std::clamp(x, 0.0F, static_cast<float>(frame.width - 1));
    const float clamped_y = std::clamp(y, 0.0F, static_cast<float>(frame.height - 1));
    const int x0 = static_cast<int>(std::floor(clamped_x));
    const int y0 = static_cast<int>(std::floor(clamped_y));
    const int x1 = std::min(x0 + 1, frame.width - 1);
    const int y1 = std::min(y0 + 1, frame.height - 1);
    const float tx = clamped_x - static_cast<float>(x0);
    const float ty = clamped_y - static_cast<float>(y0);
    const auto at = [&frame](int px, int py) {
        return frame.samples[static_cast<std::size_t>(py * frame.width + px)];
    };
    const float top = at(x0, y0) + tx * (at(x1, y0) - at(x0, y0));
    const float bottom = at(x0, y1) + tx * (at(x1, y1) - at(x0, y1));
    return top + ty * (bottom - top);
}

struct PyramidLevel {
    int width{};
    int height{};
    std::vector<float> values;
};

std::vector<PyramidLevel> build_pyramid(const PlaneFrame& frame) {
    const int target_side = std::min(kPyramidMaxSide, std::max(frame.width, frame.height));
    const int target_width = std::max(8, std::min(frame.width, target_side));
    const int target_height = std::max(8, std::min(frame.height,
                                                    target_side * frame.height / frame.width));
    std::vector<PyramidLevel> pyramid;
    pyramid.reserve(kPyramidLevels);
    int level_width = std::max(4, target_width >> (kPyramidLevels - 1));
    int level_height = std::max(4, target_height >> (kPyramidLevels - 1));
    for (int level = 0; level < kPyramidLevels; ++level) {
        PyramidLevel current;
        current.width = std::max(4, std::min(target_width, level_width));
        current.height = std::max(4, std::min(target_height, level_height));
        current.values.resize(static_cast<std::size_t>(current.width * current.height));
        for (int y = 0; y < current.height; ++y) {
            for (int x = 0; x < current.width; ++x) {
                const float source_x = (static_cast<float>(x) + 0.5F) * frame.width /
                                       current.width - 0.5F;
                const float source_y = (static_cast<float>(y) + 0.5F) * frame.height /
                                       current.height - 0.5F;
                current.values[static_cast<std::size_t>(y * current.width + x)] =
                    sample_bilinear(frame, source_x, source_y);
            }
        }
        pyramid.push_back(std::move(current));
        level_width = std::min(target_width, level_width * 2);
        level_height = std::min(target_height, level_height * 2);
    }
    return pyramid;
}

float sample_level(const PyramidLevel& level, float x, float y) {
    const float clamped_x = std::clamp(x, 0.0F, static_cast<float>(level.width - 1));
    const float clamped_y = std::clamp(y, 0.0F, static_cast<float>(level.height - 1));
    const int x0 = static_cast<int>(std::floor(clamped_x));
    const int y0 = static_cast<int>(std::floor(clamped_y));
    const int x1 = std::min(x0 + 1, level.width - 1);
    const int y1 = std::min(y0 + 1, level.height - 1);
    const float tx = clamped_x - static_cast<float>(x0);
    const float ty = clamped_y - static_cast<float>(y0);
    const auto at = [&level](int px, int py) {
        return level.values[static_cast<std::size_t>(py * level.width + px)];
    };
    const float top = at(x0, y0) + tx * (at(x1, y0) - at(x0, y0));
    const float bottom = at(x0, y1) + tx * (at(x1, y1) - at(x0, y1));
    return top + ty * (bottom - top);
}

float pyramid_score(const PyramidLevel& anchor, const PyramidLevel& candidate,
                    float dx, float dy) {
    const int step = std::max(1, std::min(anchor.width, anchor.height) / 32);
    double error = 0.0;
    int count = 0;
    for (int y = 1; y + 1 < anchor.height; y += step) {
        for (int x = 1; x + 1 < anchor.width; x += step) {
            const float delta = sample_level(candidate, x + dx, y + dy) -
                                anchor.values[static_cast<std::size_t>(y * anchor.width + x)];
            error += static_cast<double>(delta * delta);
            ++count;
        }
    }
    return count == 0 ? std::numeric_limits<float>::max() :
                        static_cast<float>(error / static_cast<double>(count));
}

float full_resolution_score(const PlaneFrame& anchor, const PlaneFrame& candidate,
                            float dx, float dy) {
    const int step = std::max(1, std::min(anchor.width, anchor.height) / 96);
    double error = 0.0;
    int count = 0;
    for (int y = 2; y + 2 < anchor.height; y += step) {
        for (int x = 2; x + 2 < anchor.width; x += step) {
            const float delta = sample_bilinear(candidate, x + dx, y + dy) -
                                anchor.samples[static_cast<std::size_t>(y * anchor.width + x)];
            error += static_cast<double>(delta * delta);
            ++count;
        }
    }
    return count == 0 ? std::numeric_limits<float>::max() :
                        static_cast<float>(error / static_cast<double>(count));
}

Alignment estimate_one(const PlaneFrame& anchor, const PlaneFrame& candidate,
                       float noise_sigma) {
    const auto anchor_pyramid = build_pyramid(anchor);
    const auto candidate_pyramid = build_pyramid(candidate);
    float dx = 0.0F;
    float dy = 0.0F;
    for (int level = 0; level < kPyramidLevels; ++level) {
        const auto& anchor_level = anchor_pyramid[static_cast<std::size_t>(level)];
        const auto& candidate_level = candidate_pyramid[static_cast<std::size_t>(level)];
        const float scale_x = static_cast<float>(anchor.width) / anchor_level.width;
        const float scale_y = static_cast<float>(anchor.height) / anchor_level.height;
        const float level_dx = dx / scale_x;
        const float level_dy = dy / scale_y;
        float best_score = std::numeric_limits<float>::max();
        float best_dx = level_dx;
        float best_dy = level_dy;
        for (int oy = -2; oy <= 2; ++oy) {
            for (int ox = -2; ox <= 2; ++ox) {
                const float test_dx = level_dx + static_cast<float>(ox);
                const float test_dy = level_dy + static_cast<float>(oy);
                const float score = pyramid_score(anchor_level, candidate_level, test_dx, test_dy);
                if (score < best_score) {
                    best_score = score;
                    best_dx = test_dx;
                    best_dy = test_dy;
                }
            }
        }
        dx = best_dx * scale_x;
        dy = best_dy * scale_y;
    }

    float best_score = full_resolution_score(anchor, candidate, dx, dy);
    float best_dx = dx;
    float best_dy = dy;
    for (int iy = -4; iy <= 4; ++iy) {
        for (int ix = -4; ix <= 4; ++ix) {
            const float test_dx = dx + static_cast<float>(ix) * 0.25F;
            const float test_dy = dy + static_cast<float>(iy) * 0.25F;
            const float score = full_resolution_score(anchor, candidate, test_dx, test_dy);
            if (score < best_score) {
                best_score = score;
                best_dx = test_dx;
                best_dy = test_dy;
            }
        }
    }
    const float residual = std::sqrt(std::max(0.0F, best_score));
    const float motion_limit = std::max(kMotionRejectFloor, noise_sigma * 5.0F);
    const bool rejected = residual > motion_limit ||
                          std::hypot(best_dx, best_dy) > kMaxGlobalShift;
    const float weight = rejected ? 0.0F :
        std::exp(-residual / std::max(0.005F, noise_sigma));
    return Alignment{best_dx, best_dy, residual, weight, rejected};
}

float hann(int index, int size) {
    if (size <= 1) return 1.0F;
    return 0.5F * (1.0F - std::cos(2.0F * kPi * index / (size - 1)));
}

void dft_2d(const std::array<float, 256>& input, std::array<Complex, 256>& output,
            int tile_size) {
    const float direction = -1.0F;
    std::array<Complex, 256> row_stage{};
    for (int y = 0; y < tile_size; ++y) {
        for (int u = 0; u < tile_size; ++u) {
            Complex sum{};
            for (int x = 0; x < tile_size; ++x) {
                const float angle = direction * 2.0F * kPi * u * x / tile_size;
                sum += input[static_cast<std::size_t>(y * tile_size + x)] *
                       Complex{std::cos(angle), std::sin(angle)};
            }
            row_stage[static_cast<std::size_t>(y * tile_size + u)] = sum;
        }
    }
    for (int v = 0; v < tile_size; ++v) {
        for (int u = 0; u < tile_size; ++u) {
            Complex sum{};
            for (int y = 0; y < tile_size; ++y) {
                const float angle = direction * 2.0F * kPi * v * y / tile_size;
                sum += row_stage[static_cast<std::size_t>(y * tile_size + u)] *
                       Complex{std::cos(angle), std::sin(angle)};
            }
            output[static_cast<std::size_t>(v * tile_size + u)] = sum;
        }
    }
}

void idft_2d(const std::array<Complex, 256>& input, std::array<float, 256>& output,
             int tile_size) {
    const float direction = 1.0F;
    std::array<Complex, 256> row_stage{};
    for (int y = 0; y < tile_size; ++y) {
        for (int u = 0; u < tile_size; ++u) {
            Complex sum{};
            for (int x = 0; x < tile_size; ++x) {
                const float angle = direction * 2.0F * kPi * u * x / tile_size;
                sum += input[static_cast<std::size_t>(y * tile_size + x)] *
                       Complex{std::cos(angle), std::sin(angle)};
            }
            row_stage[static_cast<std::size_t>(y * tile_size + u)] = sum;
        }
    }
    for (int v = 0; v < tile_size; ++v) {
        for (int u = 0; u < tile_size; ++u) {
            Complex sum{};
            for (int y = 0; y < tile_size; ++y) {
                const float angle = direction * 2.0F * kPi * v * y / tile_size;
                sum += row_stage[static_cast<std::size_t>(y * tile_size + u)] *
                       Complex{std::cos(angle), std::sin(angle)};
            }
            output[static_cast<std::size_t>(v * tile_size + u)] =
                (sum / static_cast<float>(tile_size * tile_size)).real();
        }
    }
}

float aligned_value(const PlaneFrame& frame, const Alignment& alignment, int x, int y) {
    return sample_bilinear(frame, static_cast<float>(x) + alignment.dx,
                           static_cast<float>(y) + alignment.dy);
}

}  // namespace

std::vector<Alignment> estimate_alignments(const std::vector<PlaneFrame>& frames,
                                           float noise_sigma) {
    if (frames.empty() || !valid_frame(frames.front())) return {};
    std::vector<Alignment> alignments(frames.size());
    for (std::size_t i = 1; i < frames.size(); ++i) {
        alignments[i] = estimate_one(frames.front(), frames[i], noise_sigma);
    }
    return alignments;
}

std::vector<float> merge_plane_temporal_median(const std::vector<PlaneFrame>& frames) {
    if (frames.empty() || !valid_frame(frames.front())) return {};
    const auto& anchor = frames.front();
    std::vector<float> result(anchor.samples.size());
    std::vector<float> values(frames.size());
    for (std::size_t i = 0; i < result.size(); ++i) {
        for (std::size_t frame = 0; frame < frames.size(); ++frame) {
            values[frame] = frames[frame].samples[i];
        }
        std::sort(values.begin(), values.end());
        result[i] = values[values.size() / 2];
    }
    return result;
}

std::vector<float> merge_plane_wiener(const std::vector<PlaneFrame>& frames,
                                      float noise_sigma, int tile_size) {
    if (frames.empty() || !valid_frame(frames.front()) || tile_size != 16) {
        return merge_plane_temporal_median(frames);
    }
    const auto& anchor = frames.front();
    for (const auto& frame : frames) {
        if (!valid_frame(frame) || frame.width != anchor.width || frame.height != anchor.height) {
            return merge_plane_temporal_median(frames);
        }
    }
    const auto alignments = estimate_alignments(frames, noise_sigma);
    std::vector<float> result(anchor.samples.size(), 0.0F);
    std::vector<float> normalization(anchor.samples.size(), 0.0F);
    std::array<float, 256> tile{};
    std::array<Complex, 256> spectrum{};
    std::array<Complex, 256> fused_spectrum{};
    for (int top = 0; top < anchor.height; top += kTileStride) {
        for (int left = 0; left < anchor.width; left += kTileStride) {
            std::vector<std::array<Complex, 256>> frame_spectra;
            std::vector<float> frame_weights;
            frame_spectra.reserve(frames.size());
            frame_weights.reserve(frames.size());
            for (std::size_t frame_index = 0; frame_index < frames.size(); ++frame_index) {
                const auto& alignment = alignments[frame_index];
                if (frame_index != 0U && alignment.rejected) continue;
                double residual = 0.0;
                int sample_count = 0;
                for (int y = 0; y < tile_size; ++y) {
                    for (int x = 0; x < tile_size; ++x) {
                        const int px = std::min(anchor.width - 1, left + x);
                        const int py = std::min(anchor.height - 1, top + y);
                        const float value = aligned_value(frames[frame_index], alignment, px, py);
                        const float anchor_value = anchor.samples[static_cast<std::size_t>(py * anchor.width + px)];
                        residual += std::abs(static_cast<double>(value - anchor_value));
                        ++sample_count;
                        const float window = hann(x, tile_size) * hann(y, tile_size);
                        tile[static_cast<std::size_t>(y * tile_size + x)] = value * window;
                    }
                }
                const float local_residual = static_cast<float>(residual / std::max(1, sample_count));
                const float local_limit = std::max(kMotionRejectFloor, noise_sigma * 5.0F);
                const float weight = frame_index == 0U ? 1.0F :
                    (local_residual > local_limit ? 0.0F :
                     alignments[frame_index].weight * std::exp(-local_residual / std::max(0.005F, noise_sigma)));
                if (weight <= 0.0001F) continue;
                dft_2d(tile, spectrum, tile_size);
                frame_spectra.push_back(spectrum);
                frame_weights.push_back(weight);
            }
            fused_spectrum.fill(Complex{});
            for (int v = 0; v < tile_size; ++v) {
                for (int u = 0; u < tile_size; ++u) {
                    const std::size_t frequency = static_cast<std::size_t>(v * tile_size + u);
                    Complex mean{};
                    float total_weight = 0.0F;
                    for (std::size_t frame = 0; frame < frame_spectra.size(); ++frame) {
                        mean += frame_spectra[frame][frequency] * frame_weights[frame];
                        total_weight += frame_weights[frame];
                    }
                    if (total_weight <= 0.0F) continue;
                    mean /= total_weight;
                    float signal_power = std::norm(mean);
                    for (std::size_t frame = 0; frame < frame_spectra.size(); ++frame) {
                        signal_power += std::norm(frame_spectra[frame][frequency] - mean) * frame_weights[frame];
                    }
                    signal_power /= total_weight;
                    const float noise_power = std::max(1.0e-6F, noise_sigma * noise_sigma *
                                                       static_cast<float>(tile_size * tile_size));
                    const float wiener = signal_power / (signal_power + noise_power);
                    fused_spectrum[frequency] = mean * wiener;
                }
            }
            std::array<float, 256> fused_spatial{};
            idft_2d(fused_spectrum, fused_spatial, tile_size);
            for (int y = 0; y < tile_size; ++y) {
                for (int x = 0; x < tile_size; ++x) {
                    const int px = std::min(anchor.width - 1, left + x);
                    const int py = std::min(anchor.height - 1, top + y);
                    const std::size_t index = static_cast<std::size_t>(py * anchor.width + px);
                    const float window = hann(x, tile_size) * hann(y, tile_size);
                    result[index] += fused_spatial[static_cast<std::size_t>(y * tile_size + x)] * window;
                    normalization[index] += window * window;
                }
            }
        }
    }
    for (std::size_t i = 0; i < result.size(); ++i) {
        result[i] = normalization[i] > 1.0e-5F ? result[i] / normalization[i] : anchor.samples[i];
        result[i] = std::clamp(result[i], 0.0F, 1.0F);
    }
    return result;
}

}  // namespace nous::hdrplus
