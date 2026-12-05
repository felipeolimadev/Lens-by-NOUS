#include <jni.h>

#include "hdrplus_pipeline.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <vector>

namespace {

constexpr std::size_t kMaxWienerWorkingBytes = 192U * 1024U * 1024U;

int read_u16(const jbyte* data, int row, int column, int row_stride, int pixel_stride) {
    const auto offset = static_cast<std::size_t>(row) * static_cast<std::size_t>(row_stride) +
                        static_cast<std::size_t>(column) * static_cast<std::size_t>(pixel_stride);
    const auto low = static_cast<std::uint8_t>(data[offset]);
    const auto high = static_cast<std::uint8_t>(data[offset + 1]);
    return static_cast<int>(low | (static_cast<std::uint16_t>(high) << 8));
}

int normalized_sample(const jbyte* data, int row, int column, int row_stride, int pixel_stride,
                      const jint* black_levels, int white_level) {
    const int black = black_levels[(row & 1) * 2 + (column & 1)];
    const int value = std::max(0, read_u16(data, row, column, row_stride, pixel_stride) - black);
    const int range = std::max(1, white_level - black);
    return static_cast<int>(static_cast<std::int64_t>(value) * 65535 / range);
}

std::array<std::array<int, 2>, 4> cfa_positions(int cfa) {
    switch (cfa) {
        case 0: return {{{0, 0}, {0, 1}, {1, 0}, {1, 1}}};
        case 1: return {{{0, 1}, {0, 0}, {1, 1}, {1, 0}}};
        case 2: return {{{1, 0}, {1, 1}, {0, 0}, {0, 1}}};
        case 3: return {{{1, 1}, {1, 0}, {0, 1}, {0, 0}}};
        default: return {{{-1, -1}, {-1, -1}, {-1, -1}, {-1, -1}}};
    }
}

}  // namespace

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_nous_camera_engine_raw_HdrPlusBurstMerger_nativeMerge(
    JNIEnv* env, jobject /* receiver */, jint width, jint height, jint row_stride, jint pixel_stride,
    jint cfa, jintArray black_levels_array, jint white_level, jobjectArray frame_array,
    jintArray frame_order_array) {
    if (width <= 1 || height <= 1 || (width & 1) != 0 || (height & 1) != 0 ||
        pixel_stride < 2 || row_stride < width * pixel_stride) {
        return nullptr;
    }
    const auto frame_count = env->GetArrayLength(frame_array);
    if (frame_count < 3 || white_level <= 0 || env->GetArrayLength(black_levels_array) != 4 ||
        env->GetArrayLength(frame_order_array) != frame_count || frame_count > 10) {
        return nullptr;
    }
    const auto positions = cfa_positions(cfa);
    if (positions[0][0] < 0) return nullptr;

    jint black_levels[4]{};
    jint frame_order[10]{};
    env->GetIntArrayRegion(black_levels_array, 0, 4, black_levels);
    env->GetIntArrayRegion(frame_order_array, 0, frame_count, frame_order);
    for (jsize i = 0; i < frame_count; ++i) {
        if (frame_order[i] < 0 || frame_order[i] >= frame_count) return nullptr;
    }

    std::vector<jbyteArray> arrays(static_cast<std::size_t>(frame_count));
    std::vector<jbyte*> buffers(static_cast<std::size_t>(frame_count), nullptr);
    const auto release_buffers = [&] {
        for (jsize i = 0; i < frame_count; ++i) {
            auto& array = arrays[static_cast<std::size_t>(i)];
            auto& buffer = buffers[static_cast<std::size_t>(i)];
            if (buffer != nullptr) env->ReleaseByteArrayElements(array, buffer, JNI_ABORT);
            if (array != nullptr) env->DeleteLocalRef(array);
        }
    };

    for (jsize i = 0; i < frame_count; ++i) {
        arrays[static_cast<std::size_t>(i)] =
            static_cast<jbyteArray>(env->GetObjectArrayElement(frame_array, i));
        const auto required = static_cast<jlong>(height - 1) * row_stride +
                              static_cast<jlong>(width - 1) * pixel_stride + 2;
        if (arrays[static_cast<std::size_t>(i)] == nullptr ||
            env->GetArrayLength(arrays[static_cast<std::size_t>(i)]) < required) {
            release_buffers();
            return nullptr;
        }
        buffers[static_cast<std::size_t>(i)] =
            env->GetByteArrayElements(arrays[static_cast<std::size_t>(i)], nullptr);
        if (buffers[static_cast<std::size_t>(i)] == nullptr) {
            release_buffers();
            return nullptr;
        }
    }

    const int plane_width = width / 2;
    const int plane_height = height / 2;
    const int plane_size = plane_width * plane_height;
    const jsize sample_count = width * height;
    jshortArray output = env->NewShortArray(sample_count);
    if (output == nullptr) {
        release_buffers();
        return nullptr;
    }
    std::vector<jshort> merged(static_cast<std::size_t>(sample_count));
    const int white_range = std::max(1, white_level - *std::min_element(black_levels, black_levels + 4));
    const float noise_sigma = std::max(0.006F, 3.0F / static_cast<float>(white_range));
    const std::size_t estimated_bytes = static_cast<std::size_t>(frame_count) *
                                        static_cast<std::size_t>(plane_size) * sizeof(float);

    for (int plane = 0; plane < 4; ++plane) {
        const int row_offset = positions[static_cast<std::size_t>(plane)][0];
        const int column_offset = positions[static_cast<std::size_t>(plane)][1];
        std::vector<nous::hdrplus::PlaneFrame> plane_frames;
        plane_frames.reserve(static_cast<std::size_t>(frame_count));
        for (jsize frame = 0; frame < frame_count; ++frame) {
            nous::hdrplus::PlaneFrame current;
            current.width = plane_width;
            current.height = plane_height;
            current.samples.resize(static_cast<std::size_t>(plane_size));
            for (int y = 0; y < plane_height; ++y) {
                const int row = y * 2 + row_offset;
                for (int x = 0; x < plane_width; ++x) {
                    const int column = x * 2 + column_offset;
                    current.samples[static_cast<std::size_t>(y * plane_width + x)] =
                        normalized_sample(buffers[static_cast<std::size_t>(frame)], row, column,
                                          row_stride, pixel_stride, black_levels, white_level) /
                        65535.0F;
                }
            }
            plane_frames.push_back(std::move(current));
        }

        const auto fused = estimated_bytes > kMaxWienerWorkingBytes
            ? nous::hdrplus::merge_plane_temporal_median(plane_frames)
            : nous::hdrplus::merge_plane_wiener(plane_frames, noise_sigma, 16);
        if (fused.size() != static_cast<std::size_t>(plane_size)) {
            release_buffers();
            return nullptr;
        }
        for (int i = 0; i < plane_size; ++i) {
            merged[static_cast<std::size_t>(plane * plane_size + i)] = static_cast<jshort>(
                std::clamp(static_cast<int>(fused[static_cast<std::size_t>(i)] * 65535.0F), 0, 65535));
        }
    }
    env->SetShortArrayRegion(output, 0, sample_count, merged.data());
    release_buffers();
    return output;
}
