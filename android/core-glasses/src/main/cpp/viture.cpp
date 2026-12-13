#include <jni.h>
#include "viture_glasses_provider.h"
#include "viture_device.h"
#include "viture_device_carina.h"
#include "viture_protocol_public.h"

// All calls are serialized by the owning Kotlin session. No global handle,
// native worker or callback survives close. The USB provider owns the fd.
#define JNI(name) Java_dev_halone_glasses_drivers_viture_NativeViture_##name
static XRDeviceProviderHandle handle(jlong id) {
    return reinterpret_cast<XRDeviceProviderHandle>(id);
}

extern "C" JNIEXPORT jlong JNICALL JNI(open)(JNIEnv* env, jobject, jint pid, jint fd, jboolean position) {
    auto device = xr_device_provider_create(pid, fd);
    if (!device) return 0;
    const char* failure = nullptr;
    if (xr_device_provider_get_device_type(device) != XR_DEVICE_TYPE_VITURE_CARINA)
        failure = "Expected a Carina device";
    else if (xr_device_provider_set_dof_type_carina(device, position ? 1 : 0) != VITURE_GLASSES_SUCCESS)
        failure = "Carina tracking mode unavailable";
    else if (xr_device_provider_initialize(device, nullptr, nullptr) != VITURE_GLASSES_SUCCESS)
        failure = "Carina initialization failed";
    else if (xr_device_provider_start(device) != VITURE_GLASSES_SUCCESS) {
        xr_device_provider_shutdown(device);
        failure = "Carina start failed";
    }
    if (!failure) return reinterpret_cast<jlong>(device);
    xr_device_provider_destroy(device);
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), failure);
    return 0;
}

extern "C" JNIEXPORT void JNICALL JNI(close)(JNIEnv*, jobject, jlong id) {
    auto device = handle(id);
    xr_device_provider_stop(device);
    xr_device_provider_shutdown(device);
    xr_device_provider_destroy(device);
}

extern "C" JNIEXPORT jint JNICALL JNI(pose)(JNIEnv* env, jobject, jlong id, jfloatArray out) {
    float data[7]{};
    int status = 1;
    // OpenGL world-from-body. Zero prediction, Halone owns display timing.
    if (xr_device_provider_get_gl_pose_carina(handle(id), data, 0.0, &status) != VITURE_GLASSES_SUCCESS)
        return -1;
    env->SetFloatArrayRegion(out, 0, 7, data);
    return status;
}

extern "C" JNIEXPORT jint JNICALL JNI(mode)(JNIEnv*, jobject, jlong id) {
    return xr_device_provider_get_display_mode(handle(id));
}
extern "C" JNIEXPORT jint JNICALL JNI(setMode)(JNIEnv*, jobject, jlong id, jint mode) {
    return xr_device_provider_set_display_mode(handle(id), mode);
}
extern "C" JNIEXPORT jint JNICALL JNI(maxBrightness)(JNIEnv*, jobject, jlong id) {
    int maximum = 0;
    return xr_device_provider_get_value_max(handle(id), VITURE_VALUE_ID_BRIGHTNESS, &maximum)
        == VITURE_GLASSES_SUCCESS ? maximum : 0;
}
extern "C" JNIEXPORT jint JNICALL JNI(brightness)(JNIEnv*, jobject, jlong id) {
    return xr_device_provider_get_brightness_level(handle(id));
}
extern "C" JNIEXPORT jint JNICALL JNI(setBrightness)(JNIEnv*, jobject, jlong id, jint level) {
    return xr_device_provider_set_brightness_level(handle(id), level);
}
extern "C" JNIEXPORT jstring JNICALL JNI(firmware)(JNIEnv* env, jobject, jlong id) {
    char version[256]{};
    int size = sizeof(version) - 1;
    if (xr_device_provider_get_glasses_version(handle(id), version, &size) != VITURE_GLASSES_SUCCESS)
        return nullptr;
    for (unsigned char c : version) {
        if (!c) break;
        if (c < 32 || c > 126) return nullptr;
    }
    return env->NewStringUTF(version);
}
