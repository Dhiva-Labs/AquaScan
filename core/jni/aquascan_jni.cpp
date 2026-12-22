// JNI bridge for Android and desktop JVM. Thin layer over the C API in
// aquascan.h; all real work happens in the core.
// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>

#include <cstdio>
#include <cstring>
#include <new>
#include <string>
#include <vector>

#include "aquascan/aquascan.h"

namespace {

constexpr const char* kImageClass = "com/dhivalabs/aquascan/core/ScanImage";
constexpr const char* kErrorClass = "com/dhivalabs/aquascan/core/AquaScanException";
constexpr jsize kMaxTextItems = 100000;  // lines of text on one page

void throw_error(JNIEnv* env, const char* what, int code) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass(kErrorClass);
    if (!cls) return;  // FindClass already threw
    char msg[160];
    std::snprintf(msg, sizeof msg, "%s failed (code %d)", what, code);
    env->ThrowNew(cls, msg);
}

// Pins a Java byte[] without copying, for the duration of one core call.
// No JNI calls are made while the array is held.
class PinnedBytes {
public:
    PinnedBytes(JNIEnv* env, jbyteArray arr) : env_(env), arr_(arr) {
        if (arr) {
            len_ = env->GetArrayLength(arr);
            data_ = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(arr, nullptr));
        }
    }
    ~PinnedBytes() {
        if (data_) env_->ReleasePrimitiveArrayCritical(arr_, data_, JNI_ABORT);
    }
    PinnedBytes(const PinnedBytes&) = delete;
    PinnedBytes& operator=(const PinnedBytes&) = delete;
    const uint8_t* data() const { return data_; }
    jsize size() const { return len_; }

private:
    JNIEnv* env_;
    jbyteArray arr_;
    uint8_t* data_ = nullptr;
    jsize len_ = 0;
};

bool view_ok(jint w, jint h, jint ch, jint stride, jsize len) {
    if (w <= 0 || h <= 0 || (ch != 1 && ch != 3 && ch != 4)) return false;
    const long long row = static_cast<long long>(w) * ch;
    return stride >= row && static_cast<long long>(stride) * (h - 1) + row <= len;
}

// Builds a ScanImage from an owned aq_image and frees it.
jobject to_java(JNIEnv* env, aq_image* img) {
    const jsize n = static_cast<jsize>(static_cast<size_t>(img->width) * img->height * img->channels);
    jbyteArray arr = env->NewByteArray(n);
    if (arr) env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte*>(img->data));
    const int w = img->width, h = img->height, ch = img->channels;
    aq_image_free(img);
    if (!arr) return nullptr;  // OutOfMemoryError pending
    jclass cls = env->FindClass(kImageClass);
    if (!cls) return nullptr;
    jmethodID ctor = env->GetMethodID(cls, "<init>", "(III[B)V");
    if (!ctor) return nullptr;
    return env->NewObject(cls, ctor, w, h, ch, arr);
}

template <typename Fn>
jobject image_op(JNIEnv* env, const char* name, jbyteArray pixels, jint w, jint h, jint ch, jint stride, Fn fn) {
    aq_image out{};
    int rc;
    {
        PinnedBytes px(env, pixels);
        if (!px.data() || !view_ok(w, h, ch, stride, px.size())) {
            rc = AQ_ERR_ARG;
        } else {
            const aq_image_view v{px.data(), w, h, ch, stride};
            rc = fn(v, &out);
        }
    }
    if (rc != AQ_OK) {
        throw_error(env, name, rc);
        return nullptr;
    }
    return to_java(env, &out);
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_version(JNIEnv* env, jclass) {
    return env->NewStringUTF(aq_version());
}

// Returns {x0,y0,...,x3,y3,confidence} or null when no page is visible.
JNIEXPORT jfloatArray JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_detect(JNIEnv* env, jclass,
                                                                                  jbyteArray pixels, jint w, jint h,
                                                                                  jint ch, jint stride) {
    float q[8];
    float conf = 0;
    int rc;
    {
        PinnedBytes px(env, pixels);
        if (!px.data() || !view_ok(w, h, ch, stride, px.size())) rc = AQ_ERR_ARG;
        else rc = aq_detect_document({px.data(), w, h, ch, stride}, q, &conf);
    }
    if (rc == AQ_ERR_NOT_FOUND) return nullptr;
    if (rc != AQ_OK) {
        throw_error(env, "detect", rc);
        return nullptr;
    }
    jfloatArray out = env->NewFloatArray(9);
    if (!out) return nullptr;
    env->SetFloatArrayRegion(out, 0, 8, q);
    env->SetFloatArrayRegion(out, 8, 1, &conf);
    return out;
}

// Same as detect, for camera frames in a direct ByteBuffer (no copy).
JNIEXPORT jfloatArray JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_detectBuffer(JNIEnv* env, jclass,
                                                                                        jobject buffer, jint w,
                                                                                        jint h, jint ch,
                                                                                        jint stride) {
    const auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong cap = env->GetDirectBufferCapacity(buffer);
    if (!data || cap < 0 || !view_ok(w, h, ch, stride, cap > 0x7fffffff ? 0x7fffffff : static_cast<jsize>(cap))) {
        throw_error(env, "detectBuffer", AQ_ERR_ARG);
        return nullptr;
    }
    float q[8];
    float conf = 0;
    const int rc = aq_detect_document({data, w, h, ch, stride}, q, &conf);
    if (rc == AQ_ERR_NOT_FOUND) return nullptr;
    if (rc != AQ_OK) {
        throw_error(env, "detectBuffer", rc);
        return nullptr;
    }
    jfloatArray out = env->NewFloatArray(9);
    if (!out) return nullptr;
    env->SetFloatArrayRegion(out, 0, 8, q);
    env->SetFloatArrayRegion(out, 8, 1, &conf);
    return out;
}

JNIEXPORT jobject JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_warp(JNIEnv* env, jclass, jbyteArray pixels,
                                                                            jint w, jint h, jint ch, jint stride,
                                                                            jfloatArray quad, jint ow, jint oh) {
    float q[8];
    if (!quad || env->GetArrayLength(quad) != 8) {
        throw_error(env, "warp", AQ_ERR_ARG);
        return nullptr;
    }
    env->GetFloatArrayRegion(quad, 0, 8, q);
    return image_op(env, "warp", pixels, w, h, ch, stride,
                    [&](const aq_image_view& v, aq_image* out) { return aq_warp(v, q, ow, oh, out); });
}

JNIEXPORT jobject JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_filter(JNIEnv* env, jclass, jbyteArray pixels,
                                                                              jint w, jint h, jint ch, jint stride,
                                                                              jint filter) {
    return image_op(env, "filter", pixels, w, h, ch, stride,
                    [&](const aq_image_view& v, aq_image* out) { return aq_filter(v, filter, out); });
}

JNIEXPORT jobject JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_rotate(JNIEnv* env, jclass, jbyteArray pixels,
                                                                              jint w, jint h, jint ch, jint stride,
                                                                              jint turns) {
    return image_op(env, "rotate", pixels, w, h, ch, stride,
                    [&](const aq_image_view& v, aq_image* out) { return aq_rotate(v, turns, out); });
}

JNIEXPORT jobject JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_resizeToMax(JNIEnv* env, jclass,
                                                                                   jbyteArray pixels, jint w, jint h,
                                                                                   jint ch, jint stride,
                                                                                   jint max_dim) {
    return image_op(env, "resizeToMax", pixels, w, h, ch, stride,
                    [&](const aq_image_view& v, aq_image* out) { return aq_resize_to_max(v, max_dim, out); });
}

JNIEXPORT void JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_writeJpeg(JNIEnv* env, jclass, jbyteArray pixels,
                                                                              jint w, jint h, jint ch, jint stride,
                                                                              jint quality, jstring path) {
    const char* p = path ? env->GetStringUTFChars(path, nullptr) : nullptr;
    if (!p) {
        throw_error(env, "writeJpeg", AQ_ERR_ARG);
        return;
    }
    int rc;
    {
        PinnedBytes px(env, pixels);
        if (!px.data() || !view_ok(w, h, ch, stride, px.size())) rc = AQ_ERR_ARG;
        else rc = aq_write_jpeg({px.data(), w, h, ch, stride}, quality, p);
    }
    env->ReleaseStringUTFChars(path, p);
    if (rc != AQ_OK) throw_error(env, "writeJpeg", rc);
}

JNIEXPORT jlong JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_pdfOpen(JNIEnv* env, jclass, jstring path,
                                                                             jstring title, jint quality) {
    const char* p = path ? env->GetStringUTFChars(path, nullptr) : nullptr;
    const char* t = title ? env->GetStringUTFChars(title, nullptr) : nullptr;
    aq_pdf* pdf = p ? aq_pdf_open(p, t, quality) : nullptr;
    if (p) env->ReleaseStringUTFChars(path, p);
    if (t) env->ReleaseStringUTFChars(title, t);
    if (!pdf) throw_error(env, "pdfOpen", AQ_ERR_IO);
    return reinterpret_cast<jlong>(pdf);
}

// Writes to a descriptor the caller opened and will close (the core keeps its
// own copy), so the unencrypted PDF never needs a name on disk.
JNIEXPORT jlong JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_pdfOpenFd(JNIEnv* env, jclass, jint fd,
                                                                               jstring title, jint quality) {
    const char* t = title ? env->GetStringUTFChars(title, nullptr) : nullptr;
    aq_pdf* pdf = aq_pdf_open_fd(fd, t, quality);
    if (t) env->ReleaseStringUTFChars(title, t);
    if (!pdf) throw_error(env, "pdfOpenFd", AQ_ERR_IO);
    return reinterpret_cast<jlong>(pdf);
}

JNIEXPORT void JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_pdfAddPage(JNIEnv* env, jclass, jlong handle,
                                                                               jbyteArray pixels, jint w, jint h,
                                                                               jint ch, jint stride, jfloat pw,
                                                                               jfloat ph, jfloat dpi,
                                                                               jobjectArray texts,
                                                                               jfloatArray boxes) {
    // Copy the text layer out of Java first: no JNI calls are allowed while
    // the pixels are pinned below.
    std::vector<std::string> strings;
    std::vector<float> coords;
    std::vector<aq_text_item> items;
    const jsize n = texts ? env->GetArrayLength(texts) : 0;
    if (n > 0) try {
        if (n > kMaxTextItems || !boxes || env->GetArrayLength(boxes) < 4 * n) {
            throw_error(env, "pdfAddPage", AQ_ERR_ARG);
            return;
        }
        coords.resize(static_cast<size_t>(4 * n));
        env->GetFloatArrayRegion(boxes, 0, 4 * n, coords.data());
        strings.reserve(static_cast<size_t>(n));
        for (jsize i = 0; i < n; ++i) {
            auto s = static_cast<jstring>(env->GetObjectArrayElement(texts, i));
            const char* c = s ? env->GetStringUTFChars(s, nullptr) : nullptr;
            strings.emplace_back(c ? c : "");
            if (c) env->ReleaseStringUTFChars(s, c);
            if (s) env->DeleteLocalRef(s);
            if (env->ExceptionCheck()) return;
        }
        items.resize(static_cast<size_t>(n));
        for (size_t i = 0; i < items.size(); ++i)
            items[i] = {strings[i].c_str(), coords[4 * i], coords[4 * i + 1], coords[4 * i + 2], coords[4 * i + 3]};
    } catch (const std::bad_alloc&) {
        throw_error(env, "pdfAddPage", AQ_ERR_BUFFER);
        return;
    }

    int rc;
    {
        PinnedBytes px(env, pixels);
        if (!handle || !px.data() || !view_ok(w, h, ch, stride, px.size())) rc = AQ_ERR_ARG;
        else
            rc = aq_pdf_add_page_text(reinterpret_cast<aq_pdf*>(handle), {px.data(), w, h, ch, stride}, pw, ph, dpi,
                                      items.empty() ? nullptr : items.data(), static_cast<int>(items.size()));
    }
    if (rc != AQ_OK) throw_error(env, "pdfAddPage", rc);
}

JNIEXPORT void JNICALL Java_com_dhivalabs_aquascan_core_NativeBridge_pdfClose(JNIEnv* env, jclass, jlong handle) {
    const int rc = aq_pdf_close(reinterpret_cast<aq_pdf*>(handle));
    if (rc != AQ_OK) throw_error(env, "pdfClose", rc);
}

}  // extern "C"
