#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#include "config.h"
#include "dwg.h"
#include "bits.h"
#include "common.h"
#include "out_dxf.h"

#define LOG_TAG "DwgBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static const char* version_to_name(Dwg_Version_Type v) {
    switch (v) {
        case R_13:   return "R13";
        case R_14:   return "R14";
        case R_2000: return "R2000";
        case R_2004: return "R2004";
        case R_2007: return "R2007";
        case R_2010: return "R2010";
        case R_2013: return "R2013";
        case R_2018: return "R2018";
        default:     return "DWG";
    }
}

static Dwg_Version_Type code_to_version(int code) {
    switch (code) {
        case 2000: return R_2000;
        case 2004: return R_2004;
        case 2010: return R_2010;
        case 2013: return R_2013;
        case 2018: return R_2018;
        case 14:   return R_14;
        default:   return R_INVALID;
    }
}

/*
 * Returns a pipe-delimited status string:
 *   OK|<sourceVersion>|<outputVersion>|<numObjects>|<warnFlags>
 * or
 *   ERR|<errorCode>|<message>
 */
JNIEXPORT jstring JNICALL
Java_com_dwgcep_app_DwgBridge_nativeConvertDwgToDxf(
        JNIEnv *env,
        jobject thiz,
        jstring jInputPath,
        jstring jOutputPath,
        jint jTargetVersion) {
    (void)thiz;
    const char *inputPath = (*env)->GetStringUTFChars(env, jInputPath, NULL);
    const char *outputPath = (*env)->GetStringUTFChars(env, jOutputPath, NULL);
    char resultBuf[512];

    if (!inputPath || !outputPath) {
        if (inputPath) (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        if (outputPath) (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, "ERR|-1|Gecersiz dosya yolu");
    }

    Dwg_Data dwg;
    memset(&dwg, 0, sizeof(Dwg_Data));
    dwg.opts = 0;

    LOGI("Reading DWG: %s", inputPath);
    int readErr = dwg_read_file(inputPath, &dwg);
    if (readErr >= DWG_ERR_CRITICAL) {
        LOGE("dwg_read_file failed with critical error 0x%x", readErr);
        snprintf(resultBuf, sizeof(resultBuf), "ERR|%d|DWG okunamadi (kod: 0x%x)", readErr, readErr);
        dwg_free(&dwg);
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, resultBuf);
    }

    Dwg_Version_Type srcVer = dwg.header.from_version != R_INVALID
            ? dwg.header.from_version
            : dwg.header.version;
    Dwg_Version_Type targetVer = code_to_version((int)jTargetVersion);
    if (targetVer != R_INVALID) {
        dwg.header.version = targetVer;
    }

    Bit_Chain dat;
    memset(&dat, 0, sizeof(Bit_Chain));
    dat.version = dwg.header.version;
    dat.from_version = dwg.header.from_version;
    dat.fh = fopen(outputPath, "wb");
    if (!dat.fh) {
        LOGE("Cannot open output DXF for writing: %s", outputPath);
        snprintf(resultBuf, sizeof(resultBuf), "ERR|-2|DXF cikti dosyasi olusturulamadi");
        dwg_free(&dwg);
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, resultBuf);
    }

    int writeErr = dwg_write_dxf(&dat, &dwg);
    fclose(dat.fh);

    unsigned long objCount = (unsigned long)dwg.num_objects;
    const char *srcName = version_to_name(srcVer);
    const char *outName = version_to_name(dwg.header.version);

    dwg_free(&dwg);
    (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
    (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);

    if (writeErr >= DWG_ERR_CRITICAL) {
        LOGE("dwg_write_dxf failed with critical error 0x%x", writeErr);
        snprintf(resultBuf, sizeof(resultBuf), "ERR|%d|DXF yazma hatasi (kod: 0x%x)", writeErr, writeErr);
    } else {
        LOGI("Converted successfully: %s -> %s (%lu objects)", srcName, outName, objCount);
        snprintf(resultBuf, sizeof(resultBuf), "OK|%s|%s|%lu|%d", srcName, outName, objCount, readErr | writeErr);
    }
    return (*env)->NewStringUTF(env, resultBuf);
}

JNIEXPORT jstring JNICALL
Java_com_dwgcep_app_DwgBridge_nativeGetEngineVersion(JNIEnv *env, jobject thiz) {
    (void)thiz;
    return (*env)->NewStringUTF(env, "LibreDWG " PACKAGE_VERSION " (arm64-v8a)");
}
