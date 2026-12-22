// JNI bridge for finishing pages: every call writes straight into the Java
// array or bitmap that receives the result, so a page exists only once.
// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>


#include "aquascan/scan_api.h"

#ifdef __ANDROID__
#include <android/bitmap.h>
#endif

namespace {

// Pins a Java byte[] for one core call; big arrays are not copied. No JNI
// calls are made while an array is held.
class Bytes {
public:
    Bytes(JNIEnv* env, jbyteArray arr, bool write) : env_(env), arr_(arr), write_(write) {
        if (!arr) return;
        len_ = env->GetArrayLength(arr);
        data_ = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(arr, nullptr));
    }
    ~Bytes() {
        if (data_) env_->ReleasePrimitiveArrayCritical(arr_, data_, write_ ? 0 : JNI_ABORT);
    }
    Bytes(const Bytes&) = delete;
    Bytes& operator=(const Bytes&) = delete;
    uint8_t* data() const { return data_; }
    size_t size() const { return static_cast<size_t>(len_); }

private:
    JNIEnv* env_;
    jbyteArray arr_;
    bool write_;
    uint8_t* data_ = nullptr;
    jsize len_ = 0;
};

// A tightly packed image that really fits in its array.
bool view(const Bytes& b, jint w, jint h, jint ch, aq_image_view* out) {
    if (!b.data() || w <= 0 || h <= 0 || (ch != 1 && ch != 3 && ch != 4)) return false;
    if (static_cast<unsigned long long>(w) * static_cast<unsigned long long>(h) * static_cast<unsigned>(ch) > b.size()) return false;
    *out = {b.data(), w, h, ch, w * ch};
    return true;
}

// Copies the crop out of Java. An empty quad means the whole photo.
bool read_quad(JNIEnv* env, jfloatArray arr, float q[8], const float** out) {
    *out = nullptr;
    if (!arr) return true;
    if (env->GetArrayLength(arr) < 8) return false;
    env->GetFloatArrayRegion(arr, 0, 8, q);
    *out = q;
    return !env->ExceptionCheck();
}

}  // namespace

extern "C" {

// Fills size with width, height and channels of the finished page.
JNIEXPORT jint JNICALL Java_com_dhivalabs_aquascan_core_NativeScan_renderSize(JNIEnv* env, jclass, jint w, jint h, jint ch,
                                                                              jfloatArray quad, jint turns, jint filter,
                                                                              jfloat focal, jintArray size) {
    float q[8];
    const float* qp;
    int out[3];
    if (!size || env->GetArrayLength(size) < 3 || !read_quad(env, quad, q, &qp)) return AQ_ERR_ARG;
    const aq_page_spec spec{qp, turns, filter, focal};
    const int rc = aq_render_size(w, h, ch, &spec, out);
    if (rc != AQ_OK) return rc;
    const jint v[3] = {out[0], out[1], out[2]};
    env->SetIntArrayRegion(size, 0, 3, v);
    return AQ_OK;
}

JNIEXPORT jint JNICALL Java_com_dhivalabs_aquascan_core_NativeScan_render(JNIEnv* env, jclass, jbyteArray px, jint w, jint h,
                                                                          jint ch, jfloatArray quad, jint turns, jint filter,
                                                                          jfloat focal, jbyteArray dst) {
    float q[8];
    const float* qp;
    if (!read_quad(env, quad, q, &qp)) return AQ_ERR_ARG;
    const aq_page_spec spec{qp, turns, filter, focal};
    Bytes src(env, px, false), out(env, dst, true);
    aq_image_view v;
    if (!view(src, w, h, ch, &v) || !out.data()) return AQ_ERR_ARG;
    return aq_render_page(v, &spec, out.data(), out.size());
}

JNIEXPORT jint JNICALL Java_com_dhivalabs_aquascan_core_NativeScan_warp(JNIEnv* env, jclass, jbyteArray px, jint w, jint h,
                                                                        jint ch, jfloatArray quad, jint ow, jint oh,
                                                                        jbyteArray dst) {
    float q[8];
    const float* qp;
    if (!quad || !read_quad(env, quad, q, &qp)) return AQ_ERR_ARG;
    Bytes src(env, px, false), out(env, dst, true);
    aq_image_view v;
    if (!view(src, w, h, ch, &v) || !out.data()) return AQ_ERR_ARG;
    return aq_warp_into(v, qp, ow, oh, out.data(), out.size());
}

JNIEXPORT jint JNICALL Java_com_dhivalabs_aquascan_core_NativeScan_shrink(JNIEnv* env, jclass, jbyteArray px, jint w, jint h,
                                                                          jint ch, jint ow, jint oh, jint och, jbyteArray dst) {
    Bytes src(env, px, false), out(env, dst, true);
    aq_image_view v;
    if (!view(src, w, h, ch, &v) || !out.data()) return AQ_ERR_ARG;
    return aq_shrink_into(v, ow, oh, och, out.data(), out.size());
}

#ifdef __ANDROID__

// Copies a decoded photo, or a strip of it, into an upright RGB image.
JNIEXPORT jint JNICALL Java_com_dhivalabs_aquascan_data_NativeBitmaps_place(JNIEnv* env, jclass, jobject bitmap, jint rows,
                                                                            jint first_row, jint photo_height, jint turns,
                                                                            jbyteArray dst) {
    AndroidBitmapInfo info;
    if (!bitmap || !dst || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return AQ_ERR_ARG;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || rows <= 0 || static_cast<uint32_t>(rows) > info.height) return AQ_ERR_ARG;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return AQ_ERR_ARG;
    int rc = AQ_ERR_ARG;
    {
        Bytes out(env, dst, true);
        if (out.data())
            rc = aq_place_rows({static_cast<const uint8_t*>(pixels), static_cast<int>(info.width), rows, 4, static_cast<int>(info.stride)},
                               first_row, photo_height, turns, out.data(), out.size());
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return rc;
}

// Shows an image: gray or RGB into an opaque RGBA bitmap of the same size.
JNIEXPORT jint JNICALL Java_com_dhivalabs_aquascan_data_NativeBitmaps_show(JNIEnv* env, jclass, jbyteArray px, jint w, jint h,
                                                                           jint ch, jobject bitmap) {
    AndroidBitmapInfo info;
    if (!bitmap || !px || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return AQ_ERR_ARG;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || static_cast<jint>(info.width) != w || static_cast<jint>(info.height) != h)
        return AQ_ERR_ARG;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return AQ_ERR_ARG;
    int rc = AQ_ERR_ARG;
    {
        Bytes src(env, px, false);
        aq_image_view v;
        if (view(src, w, h, ch, &v)) {
            for (int y = 0; y < h; ++y) {
                const uint8_t* s = v.data + static_cast<size_t>(y) * v.stride;
                uint8_t* d = static_cast<uint8_t*>(pixels) + static_cast<size_t>(y) * info.stride;
                if (ch == 1) {
                    for (int x = 0; x < w; ++x, d += 4) { d[0] = d[1] = d[2] = s[x]; d[3] = 255; }
                } else {
                    for (int x = 0; x < w; ++x, s += ch, d += 4) { d[0] = s[0]; d[1] = s[1]; d[2] = s[2]; d[3] = 255; }
                }
            }
            rc = AQ_OK;
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return rc;
}

#endif  // __ANDROID__

}  // extern "C"
