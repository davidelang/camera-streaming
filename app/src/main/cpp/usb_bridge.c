#include <jni.h>
#include <android/log.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <time.h>
#include <libusb.h>
#include <libuvc/libuvc.h>

#define LOG_TAG "CameraCastUsb"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define PIXEL_MJPEG 1
#define PIXEL_YUYV 2
#define MAX_MODES 64
#define MAX_FRAME (8 * 1024 * 1024)
#define AUDIO_PACKETS 8
#define AUDIO_TRANSFERS 3

static pthread_mutex_t state_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t frame_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t audio_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t audio_cond = PTHREAD_COND_INITIALIZER;

static uvc_context_t *uvc_ctx = NULL;
static uvc_device_handle_t *uvc_dev = NULL;
static int streaming = 0;

static int mode_count = 0;
static int mode_values[MAX_MODES * 4];

static unsigned char *frame_data = NULL;
static int frame_len = 0;
static int frame_kind = 0;
static int frame_ready = 0;
static int logged_raw = 0;

static int zoom_min = 0;
static int zoom_max = 0;

static libusb_device_handle *audio_handle = NULL;
static int audio_iface = -1;
static int audio_claimed = 0;
static int audio_detached = 0;
static int audio_stop = 0;
static int audio_channels = 0;
static int audio_rate = 0;
static int audio_packet_bytes = 0;
static int audio_interval_us = 0;
static int audio_ready = 0;
static unsigned char *audio_data = NULL;
static int audio_len = 0;
static int audio_cap = 0;
static struct libusb_transfer *audio_xfers[AUDIO_TRANSFERS];
static int audio_pending = 0;

static int interval_to_fps(uint32_t interval) {
    if (interval == 0) return 0;
    return (int)((10000000u + interval / 2u) / interval);
}

static void add_mode(int pixel, int width, int height, int fps) {
    int i;
    if (pixel == 0 || width < 2 || height < 2 || fps < 1) return;
    if (mode_count >= MAX_MODES) return;
    for (i = 0; i < mode_count; i++) {
        if (mode_values[i * 4] == pixel && mode_values[i * 4 + 1] == width &&
            mode_values[i * 4 + 2] == height && mode_values[i * 4 + 3] == fps) {
            return;
        }
    }
    mode_values[mode_count * 4] = pixel;
    mode_values[mode_count * 4 + 1] = width;
    mode_values[mode_count * 4 + 2] = height;
    mode_values[mode_count * 4 + 3] = fps;
    mode_count++;
}

static void add_frame_rates(int pixel, const uvc_frame_desc_t *frame) {
    if (frame->bFrameIntervalType == 0) {
        int min_fps = interval_to_fps(frame->dwMaxFrameInterval);
        int max_fps = interval_to_fps(frame->dwMinFrameInterval);
        int def_fps = interval_to_fps(frame->dwDefaultFrameInterval);
        add_mode(pixel, frame->wWidth, frame->wHeight, min_fps);
        add_mode(pixel, frame->wWidth, frame->wHeight, max_fps);
        add_mode(pixel, frame->wWidth, frame->wHeight, def_fps);
        if (min_fps > 0 && max_fps >= 30 && min_fps <= 30) {
            add_mode(pixel, frame->wWidth, frame->wHeight, 30);
        }
        return;
    }
    if (frame->intervals != NULL) {
        int i;
        for (i = 0; frame->intervals[i] != 0; i++) {
            add_mode(pixel, frame->wWidth, frame->wHeight, interval_to_fps(frame->intervals[i]));
        }
        return;
    }
    add_mode(pixel, frame->wWidth, frame->wHeight, interval_to_fps(frame->dwDefaultFrameInterval));
}

static int pixel_of(const uvc_format_desc_t *format) {
    if (format->bDescriptorSubtype == UVC_VS_FORMAT_MJPEG) return PIXEL_MJPEG;
    if (format->bDescriptorSubtype == UVC_VS_FORMAT_UNCOMPRESSED ||
        format->bDescriptorSubtype == UVC_VS_FORMAT_FRAME_BASED) {
        if (format->guidFormat[0] == 'Y' && format->guidFormat[1] == 'U' &&
            format->guidFormat[2] == 'Y' &&
            (format->guidFormat[3] == '2' || format->guidFormat[3] == 'V')) {
            return PIXEL_YUYV;
        }
    }
    return 0;
}

static void collect_modes(void) {
    const uvc_format_desc_t *format;
    mode_count = 0;
    if (uvc_dev == NULL) return;
    for (format = uvc_get_format_descs(uvc_dev); format != NULL; format = format->next) {
        const uvc_frame_desc_t *frame;
        int pixel = pixel_of(format);
        if (pixel == 0) continue;
        for (frame = format->frame_descs; frame != NULL; frame = frame->next) {
            add_frame_rates(pixel, frame);
        }
    }
}

static void read_zoom(void) {
    uint16_t min_v = 0;
    uint16_t max_v = 0;
    zoom_min = 0;
    zoom_max = 0;
    if (uvc_dev == NULL) return;
    if (uvc_get_zoom_abs(uvc_dev, &min_v, UVC_GET_MIN) != UVC_SUCCESS) return;
    if (uvc_get_zoom_abs(uvc_dev, &max_v, UVC_GET_MAX) != UVC_SUCCESS) return;
    if (max_v <= min_v) return;
    zoom_min = min_v;
    zoom_max = max_v;
}

static void on_frame(uvc_frame_t *frame, void *unused) {
    int kind;
    (void)unused;
    if (frame == NULL || frame->data == NULL || frame->data_bytes == 0) return;
    if (frame->data_bytes > MAX_FRAME) return;
    if (frame->frame_format == UVC_FRAME_FORMAT_YUYV) kind = PIXEL_YUYV;
    else kind = PIXEL_MJPEG;
    pthread_mutex_lock(&frame_lock);
    if (frame_data == NULL || frame_len < (int)frame->data_bytes) {
        unsigned char *next = (unsigned char *)realloc(frame_data, frame->data_bytes);
        if (next == NULL) {
            pthread_mutex_unlock(&frame_lock);
            return;
        }
        frame_data = next;
    }
    memcpy(frame_data, frame->data, frame->data_bytes);
    frame_len = (int)frame->data_bytes;
    frame_kind = kind;
    frame_ready = 1;
    if (!logged_raw) {
        logged_raw = 1;
        LOGI("raw frame %d", frame_len);
    }
    pthread_mutex_unlock(&frame_lock);
}

static int packet_bytes(int raw) {
    int size = raw & 0x7ff;
    int mult = (raw >> 11) & 0x3;
    if (size <= 0) return 0;
    return size * (mult + 1);
}

static int endpoint_interval_us(int speed, int bInterval) {
    if (bInterval <= 0) return 1000;
    if (speed >= LIBUSB_SPEED_HIGH) {
        if (bInterval > 16) bInterval = 16;
        return (1 << (bInterval - 1)) * 125;
    }
    return bInterval * 1000;
}

static int read_le24(const unsigned char *p) {
    return p[0] | (p[1] << 8) | (p[2] << 16);
}

static void append_audio(const unsigned char *data, int len) {
    if (len <= 0) return;
    pthread_mutex_lock(&audio_lock);
    if (audio_len + len > 256 * 1024) {
        audio_len = 0;
    }
    if (audio_len + len > audio_cap) {
        int cap = audio_cap == 0 ? 4096 : audio_cap;
        unsigned char *next;
        while (cap < audio_len + len) cap *= 2;
        next = (unsigned char *)realloc(audio_data, (size_t)cap);
        if (next == NULL) {
            pthread_mutex_unlock(&audio_lock);
            return;
        }
        audio_data = next;
        audio_cap = cap;
    }
    memcpy(audio_data + audio_len, data, (size_t)len);
    audio_len += len;
    if (!audio_ready) {
        audio_packet_bytes = len;
        audio_ready = 1;
        pthread_cond_broadcast(&audio_cond);
    }
    pthread_mutex_unlock(&audio_lock);
}

static void audio_callback(struct libusb_transfer *xfer) {
    int i;
    int resubmit = 0;
    if (xfer->status == LIBUSB_TRANSFER_COMPLETED) {
        for (i = 0; i < xfer->num_iso_packets; i++) {
            struct libusb_iso_packet_descriptor *pkt = &xfer->iso_packet_desc[i];
            if (pkt->status == LIBUSB_TRANSFER_COMPLETED && pkt->actual_length > 0) {
                unsigned char *buf = libusb_get_iso_packet_buffer_simple(xfer, i);
                if (buf != NULL) append_audio(buf, (int)pkt->actual_length);
            }
        }
        resubmit = 1;
    }
    pthread_mutex_lock(&audio_lock);
    if (resubmit && !audio_stop) {
        pthread_mutex_unlock(&audio_lock);
        if (libusb_submit_transfer(xfer) == 0) return;
        pthread_mutex_lock(&audio_lock);
    }
    audio_pending--;
    pthread_cond_broadcast(&audio_cond);
    pthread_mutex_unlock(&audio_lock);
}

static void cancel_audio_transfers(void) {
    int i;
    for (i = 0; i < AUDIO_TRANSFERS; i++) {
        if (audio_xfers[i] != NULL) libusb_cancel_transfer(audio_xfers[i]);
    }
}

static void wait_audio_idle(void) {
    struct timespec ts;
    pthread_mutex_lock(&audio_lock);
    while (audio_pending > 0) {
        pthread_mutex_unlock(&audio_lock);
        cancel_audio_transfers();
        pthread_mutex_lock(&audio_lock);
        if (audio_pending <= 0) break;
        clock_gettime(CLOCK_REALTIME, &ts);
        ts.tv_nsec += 200L * 1000L * 1000L;
        if (ts.tv_nsec >= 1000000000L) {
            ts.tv_sec += 1;
            ts.tv_nsec -= 1000000000L;
        }
        pthread_cond_timedwait(&audio_cond, &audio_lock, &ts);
    }
    pthread_mutex_unlock(&audio_lock);
}

static void stop_audio(void) {
    int i;
    int rc;
    pthread_mutex_lock(&audio_lock);
    audio_stop = 1;
    pthread_mutex_unlock(&audio_lock);
    cancel_audio_transfers();
    wait_audio_idle();
    pthread_mutex_lock(&audio_lock);
    for (i = 0; i < AUDIO_TRANSFERS; i++) {
        struct libusb_transfer *xfer = audio_xfers[i];
        audio_xfers[i] = NULL;
        if (xfer == NULL) continue;
        if (xfer->buffer != NULL) free(xfer->buffer);
        xfer->buffer = NULL;
        libusb_free_transfer(xfer);
    }
    pthread_mutex_unlock(&audio_lock);
    if (audio_claimed && audio_handle != NULL && audio_iface >= 0) {
        rc = libusb_release_interface(audio_handle, audio_iface);
        if (rc != 0) LOGE("audio release %d", rc);
        else LOGI("audio release");
    }
    audio_claimed = 0;
    if (audio_detached && audio_handle != NULL && audio_iface >= 0) {
        rc = libusb_attach_kernel_driver(audio_handle, audio_iface);
        if (rc != 0) LOGE("audio attach %d", rc);
        else LOGI("audio attach");
    }
    audio_detached = 0;
    audio_iface = -1;
    audio_handle = NULL;
    audio_channels = 0;
    audio_rate = 0;
    audio_packet_bytes = 0;
    audio_interval_us = 0;
    audio_ready = 0;
    audio_len = 0;
    audio_pending = 0;
    audio_stop = 0;
}

static int pick_rate(const unsigned char *p, int nfreq) {
    int i;
    int first = 0;
    for (i = 0; i < nfreq; i++) {
        int rate = read_le24(p + i * 3);
        if (i == 0) first = rate;
        if (rate == 48000) return rate;
    }
    return first;
}

static int start_audio(void) {
    libusb_device_handle *handle;
    struct libusb_config_descriptor *config = NULL;
    int iface_n = -1;
    int alt_n = 0;
    int ep = 0;
    int channels = 0;
    int rate = 0;
    int pkt = 0;
    int interval = 1000;
    int i;
    int a;
    if (uvc_dev == NULL) {
        LOGE("audio fail no device");
        return 0;
    }
    handle = uvc_get_libusb_handle(uvc_dev);
    if (handle == NULL) {
        LOGE("audio fail no handle");
        return 0;
    }
    {
        int cfg = libusb_get_active_config_descriptor(libusb_get_device(handle), &config);
        if (cfg != 0 || config == NULL) {
            LOGE("audio config %d", cfg);
            return 0;
        }
    }
    for (i = 0; i < config->bNumInterfaces; i++) {
        const struct libusb_interface *iface = &config->interface[i];
        for (a = 0; a < iface->num_altsetting; a++) {
            const struct libusb_interface_descriptor *alt = &iface->altsetting[a];
            const unsigned char *extra;
            int left;
            int found_rate = 0;
            int found_channels = 0;
            int e;
            if (alt->bInterfaceClass != LIBUSB_CLASS_AUDIO || alt->bInterfaceSubClass != 2) continue;
            if (alt->bAlternateSetting == 0 || alt->bNumEndpoints < 1) continue;
            extra = alt->extra;
            left = alt->extra_length;
            while (extra != NULL && left >= 8) {
                int len = extra[0];
                if (len < 2 || len > left) break;
                if (extra[1] == 0x24 && extra[2] == 0x02 && extra[3] == 0x01 && extra[5] == 2) {
                    int nfreq = extra[7];
                    found_channels = extra[4];
                    if (nfreq > 0 && len >= 8 + nfreq * 3) {
                        found_rate = pick_rate(extra + 8, nfreq);
                    }
                }
                extra += len;
                left -= len;
            }
            for (e = 0; e < alt->bNumEndpoints; e++) {
                const struct libusb_endpoint_descriptor *endpoint = &alt->endpoint[e];
                int iso = (endpoint->bmAttributes & 0x03) == LIBUSB_TRANSFER_TYPE_ISOCHRONOUS;
                int in = (endpoint->bEndpointAddress & 0x80) != 0;
                int size;
                if (!iso || !in) continue;
                size = packet_bytes(endpoint->wMaxPacketSize);
                if (found_channels < 1 || found_rate < 1 || size < 1) continue;
                if (pkt == 0 || found_rate == 48000) {
                    iface_n = alt->bInterfaceNumber;
                    alt_n = alt->bAlternateSetting;
                    ep = endpoint->bEndpointAddress;
                    channels = found_channels;
                    rate = found_rate;
                    pkt = size;
                    interval = endpoint_interval_us(
                        libusb_get_device_speed(libusb_get_device(handle)),
                        endpoint->bInterval);
                }
            }
        }
    }
    libusb_free_config_descriptor(config);
    if (iface_n < 0 || pkt < 1) {
        LOGI("audio fail no interface");
        return 0;
    }
    {
        int det = libusb_detach_kernel_driver(handle, iface_n);
        if (det == 0) {
            audio_detached = 1;
            LOGI("audio detach");
        } else if (det == LIBUSB_ERROR_NOT_FOUND || det == LIBUSB_ERROR_NOT_SUPPORTED) {
            LOGI("audio detach %d", det);
        } else {
            LOGE("audio detach %d", det);
            return 0;
        }
    }
    audio_handle = handle;
    audio_iface = iface_n;
    {
        int claim = libusb_claim_interface(handle, iface_n);
        if (claim != 0) {
            LOGE("audio claim %d", claim);
            stop_audio();
            return 0;
        }
    }
    audio_claimed = 1;
    LOGI("audio claim");
    {
        int alt = libusb_set_interface_alt_setting(handle, iface_n, alt_n);
        if (alt != 0) {
            LOGE("audio alt %d", alt);
            stop_audio();
            return 0;
        }
    }
    {
        unsigned char freq[3];
        int freq_rc;
        freq[0] = (unsigned char)(rate & 0xff);
        freq[1] = (unsigned char)((rate >> 8) & 0xff);
        freq[2] = (unsigned char)((rate >> 16) & 0xff);
        freq_rc = libusb_control_transfer(
            handle,
            LIBUSB_ENDPOINT_OUT | LIBUSB_REQUEST_TYPE_CLASS | LIBUSB_RECIPIENT_ENDPOINT,
            0x01,
            0x0100,
            (uint16_t)ep,
            freq,
            3,
            100);
        if (freq_rc < 0) LOGE("audio freq %d", freq_rc);
    }
    audio_handle = handle;
    audio_iface = iface_n;
    audio_claimed = 1;
    audio_channels = channels;
    audio_rate = rate;
    audio_interval_us = interval;
    audio_stop = 0;
    audio_ready = 0;
    for (i = 0; i < AUDIO_TRANSFERS; i++) {
        struct libusb_transfer *xfer = libusb_alloc_transfer(AUDIO_PACKETS);
        int total = pkt * AUDIO_PACKETS;
        unsigned char *buf;
        if (xfer == NULL) {
            stop_audio();
            return 0;
        }
        buf = (unsigned char *)malloc((size_t)total);
        if (buf == NULL) {
            libusb_free_transfer(xfer);
            stop_audio();
            return 0;
        }
        libusb_fill_iso_transfer(xfer, handle, (unsigned char)ep, buf, total, AUDIO_PACKETS, audio_callback, NULL, 0);
        libusb_set_iso_packet_lengths(xfer, (unsigned int)pkt);
        audio_xfers[i] = xfer;
        audio_pending++;
        {
            int sub = libusb_submit_transfer(xfer);
            if (sub != 0) {
                LOGE("audio submit %d", sub);
                audio_pending--;
                stop_audio();
                return 0;
            }
        }
    }
    {
        struct timespec ts;
        clock_gettime(CLOCK_REALTIME, &ts);
        ts.tv_nsec += 400L * 1000L * 1000L;
        if (ts.tv_nsec >= 1000000000L) {
            ts.tv_sec += 1;
            ts.tv_nsec -= 1000000000L;
        }
        pthread_mutex_lock(&audio_lock);
        while (!audio_ready && !audio_stop) {
            if (pthread_cond_timedwait(&audio_cond, &audio_lock, &ts) != 0) break;
        }
        pthread_mutex_unlock(&audio_lock);
    }
    if (!audio_ready) {
        LOGE("audio fail no packet");
        stop_audio();
        return 0;
    }
    LOGI("audio open %d %d", channels, rate);
    return 1;
}

static void stop_video(void) {
    if (streaming && uvc_dev != NULL) {
        uvc_error_t result = uvc_stop_streaming(uvc_dev);
        if (result != UVC_SUCCESS) LOGE("stream stop %d", (int)result);
        else LOGI("stream stop");
    }
    streaming = 0;
    logged_raw = 0;
    pthread_mutex_lock(&frame_lock);
    frame_ready = 0;
    frame_len = 0;
    pthread_mutex_unlock(&frame_lock);
}

static void close_device(void) {
    int was = uvc_dev != NULL || uvc_ctx != NULL;
    stop_video();
    stop_audio();
    if (uvc_dev != NULL) {
        uvc_close(uvc_dev);
        uvc_dev = NULL;
    }
    if (uvc_ctx != NULL) {
        uvc_exit(uvc_ctx);
        uvc_ctx = NULL;
    }
    mode_count = 0;
    zoom_min = 0;
    zoom_max = 0;
    if (was) LOGI("close");
}

JNIEXPORT jboolean JNICALL
Java_com_davidlang_cameracast_UsbNative_open(JNIEnv *env, jclass clazz, jint fd) {
    uvc_error_t result;
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&state_lock);
    close_device();
    libusb_set_option(NULL, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);
    if (uvc_init(&uvc_ctx, NULL) != UVC_SUCCESS) {
        LOGE("uvc_init");
        uvc_ctx = NULL;
        pthread_mutex_unlock(&state_lock);
        return JNI_FALSE;
    }
    result = uvc_wrap((int)fd, uvc_ctx, &uvc_dev);
    if (result != UVC_SUCCESS || uvc_dev == NULL) {
        LOGE("uvc_wrap %d", (int)result);
        close_device();
        pthread_mutex_unlock(&state_lock);
        return JNI_FALSE;
    }
    collect_modes();
    read_zoom();
    if (mode_count <= 0) {
        LOGE("modes 0");
        close_device();
        pthread_mutex_unlock(&state_lock);
        return JNI_FALSE;
    }
    LOGI("open");
    LOGI("modes %d", mode_count);
    pthread_mutex_unlock(&state_lock);
    return JNI_TRUE;
}

JNIEXPORT jintArray JNICALL
Java_com_davidlang_cameracast_UsbNative_modes(JNIEnv *env, jclass clazz) {
    jintArray array;
    (void)clazz;
    pthread_mutex_lock(&state_lock);
    array = (*env)->NewIntArray(env, mode_count * 4);
    if (array != NULL && mode_count > 0) {
        (*env)->SetIntArrayRegion(env, array, 0, mode_count * 4, mode_values);
    }
    pthread_mutex_unlock(&state_lock);
    return array;
}

JNIEXPORT jboolean JNICALL
Java_com_davidlang_cameracast_UsbNative_start(JNIEnv *env, jclass clazz, jint pixel, jint width, jint height, jint fps) {
    uvc_stream_ctrl_t ctrl;
    enum uvc_frame_format format;
    uvc_error_t result;
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&state_lock);
    if (uvc_dev == NULL) {
        pthread_mutex_unlock(&state_lock);
        return JNI_FALSE;
    }
    stop_video();
    format = pixel == PIXEL_YUYV ? UVC_FRAME_FORMAT_YUYV : UVC_FRAME_FORMAT_MJPEG;
    result = uvc_get_stream_ctrl_format_size(uvc_dev, &ctrl, format, (int)width, (int)height, (int)fps);
    if (result != UVC_SUCCESS) {
        LOGE("stream ctrl %d", (int)result);
        pthread_mutex_unlock(&state_lock);
        return JNI_FALSE;
    }
    logged_raw = 0;
    result = uvc_start_streaming(uvc_dev, &ctrl, on_frame, NULL, 0);
    streaming = result == UVC_SUCCESS;
    if (streaming) LOGI("stream start %d %dx%d %d", (int)pixel, (int)width, (int)height, (int)fps);
    else LOGE("stream start %d", (int)result);
    pthread_mutex_unlock(&state_lock);
    return streaming ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_davidlang_cameracast_UsbNative_stop(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&state_lock);
    stop_video();
    pthread_mutex_unlock(&state_lock);
}

JNIEXPORT void JNICALL
Java_com_davidlang_cameracast_UsbNative_close(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&state_lock);
    close_device();
    pthread_mutex_unlock(&state_lock);
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_takeFrame(JNIEnv *env, jclass clazz, jbyteArray dst) {
    jsize cap;
    jint n;
    (void)clazz;
    cap = (*env)->GetArrayLength(env, dst);
    pthread_mutex_lock(&frame_lock);
    if (!frame_ready || frame_len <= 0 || frame_data == NULL) {
        pthread_mutex_unlock(&frame_lock);
        return 0;
    }
    if (frame_len > cap) {
        n = -frame_len;
        pthread_mutex_unlock(&frame_lock);
        return n;
    }
    (*env)->SetByteArrayRegion(env, dst, 0, frame_len, (const jbyte *)frame_data);
    n = frame_len;
    frame_ready = 0;
    pthread_mutex_unlock(&frame_lock);
    return n;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_frameKind(JNIEnv *env, jclass clazz) {
    jint kind;
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&frame_lock);
    kind = frame_kind;
    pthread_mutex_unlock(&frame_lock);
    return kind;
}

JNIEXPORT jboolean JNICALL
Java_com_davidlang_cameracast_UsbNative_audioOpen(JNIEnv *env, jclass clazz) {
    int ok;
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&state_lock);
    stop_audio();
    ok = start_audio();
    pthread_mutex_unlock(&state_lock);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_audioChannels(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return audio_channels;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_audioRate(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return audio_rate;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_audioPacketBytes(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return audio_packet_bytes;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_audioIntervalUs(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return audio_interval_us;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_takeAudio(JNIEnv *env, jclass clazz, jbyteArray dst) {
    jsize cap;
    jint n;
    (void)clazz;
    cap = (*env)->GetArrayLength(env, dst);
    pthread_mutex_lock(&audio_lock);
    if (audio_len <= 0 || audio_data == NULL) {
        pthread_mutex_unlock(&audio_lock);
        return 0;
    }
    n = audio_len;
    if (n > cap) n = cap;
    (*env)->SetByteArrayRegion(env, dst, 0, n, (const jbyte *)audio_data);
    if (n < audio_len) {
        memmove(audio_data, audio_data + n, (size_t)(audio_len - n));
    }
    audio_len -= n;
    pthread_mutex_unlock(&audio_lock);
    return n;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_zoomMin(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return zoom_min;
}

JNIEXPORT jint JNICALL
Java_com_davidlang_cameracast_UsbNative_zoomMax(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return zoom_max;
}

JNIEXPORT void JNICALL
Java_com_davidlang_cameracast_UsbNative_setZoom(JNIEnv *env, jclass clazz, jint value) {
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&state_lock);
    if (uvc_dev != NULL && zoom_max > zoom_min) {
        int next = value;
        if (next < zoom_min) next = zoom_min;
        if (next > zoom_max) next = zoom_max;
        uvc_set_zoom_abs(uvc_dev, (uint16_t)next);
    }
    pthread_mutex_unlock(&state_lock);
}
