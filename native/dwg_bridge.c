#include <jni.h>
#include <math.h>
#include <setjmp.h>
#include <signal.h>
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

#ifndef PACKAGE_VERSION
#define PACKAGE_VERSION "0.15"
#endif

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

static __thread sigjmp_buf g_jmp_buf;
static __thread volatile sig_atomic_t g_jmp_active = 0;
static __thread volatile sig_atomic_t g_caught_sig = 0;

static void crash_signal_handler(int sig) {
    if (g_jmp_active) {
        g_caught_sig = sig;
        g_jmp_active = 0;
        siglongjmp(g_jmp_buf, sig);
    }
    signal(sig, SIG_DFL);
    raise(sig);
}

static void install_signal_handlers(struct sigaction old_sa[5]) {
    int sigs[5] = {SIGSEGV, SIGBUS, SIGABRT, SIGFPE, SIGILL};
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = crash_signal_handler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = SA_NODEFER;
    for (int i = 0; i < 5; i++) {
        sigaction(sigs[i], &sa, &old_sa[i]);
    }
}

static void restore_signal_handlers(struct sigaction old_sa[5]) {
    int sigs[5] = {SIGSEGV, SIGBUS, SIGABRT, SIGFPE, SIGILL};
    for (int i = 0; i < 5; i++) {
        sigaction(sigs[i], &old_sa[i], NULL);
    }
}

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

static void get_entity_layer(const Dwg_Data *dwg, const Dwg_Object_Entity *ent, char *out, size_t out_sz) {
    snprintf(out, out_sz, "0");
    if (!ent || !ent->layer || !ent->layer->obj) return;
    Dwg_Object *lobj = ent->layer->obj;
    if (lobj->fixedtype != DWG_TYPE_LAYER || !lobj->tio.object || !lobj->tio.object->tio.LAYER) return;
    Dwg_Object_LAYER *lyr = lobj->tio.object->tio.LAYER;
    if (!lyr->name) return;
    if (dwg->header.from_version >= R_2007) {
        char *u8 = bit_convert_TU((BITCODE_TU)lyr->name);
        if (u8) {
            if (u8[0]) snprintf(out, out_sz, "%s", u8);
            free(u8);
        }
    } else if (lyr->name[0]) {
        snprintf(out, out_sz, "%s", lyr->name);
    }
}

static int get_entity_color(const Dwg_Object_Entity *ent) {
    if (!ent) return 256;
    int idx = ent->color.index;
    return (idx > 0 && idx < 256) ? idx : 256;
}

static void sanitize_single_line(char *s) {
    for (; *s; s++) {
        if (*s == '\r' || *s == '\n') *s = ' ';
    }
}

/*
 * Direct C-level safe DXF exporter:
 * Bypasses LibreDWG out_dxf.c completely and extracts LINE, LWPOLYLINE,
 * CIRCLE, ARC, TEXT, MTEXT, SOLID, ELLIPSE, SPLINE + LAYER colors directly.
 */
static unsigned long write_direct_safe_dxf(const char *outputPath, Dwg_Data *dwg) {
    FILE *fp = fopen(outputPath, "wb");
    if (!fp) return 0;

    fprintf(fp, "0\nSECTION\n2\nHEADER\n9\n$ACADVER\n1\nAC1015\n0\nENDSEC\n");

    fprintf(fp, "0\nSECTION\n2\nTABLES\n0\nTABLE\n2\nLAYER\n");
    for (BITCODE_BL i = 0; i < dwg->num_objects; i++) {
        Dwg_Object *obj = &dwg->object[i];
        if (obj->fixedtype != DWG_TYPE_LAYER || !obj->tio.object || !obj->tio.object->tio.LAYER) continue;
        Dwg_Object_LAYER *lyr = obj->tio.object->tio.LAYER;
        if (!lyr->name) continue;
        char lname[256] = {0};
        if (dwg->header.from_version >= R_2007) {
            char *u8 = bit_convert_TU((BITCODE_TU)lyr->name);
            if (u8) {
                snprintf(lname, sizeof(lname), "%s", u8);
                free(u8);
            }
        } else {
            snprintf(lname, sizeof(lname), "%s", lyr->name);
        }
        sanitize_single_line(lname);
        if (!lname[0]) continue;
        int col = lyr->color.index;
        if (col == 0) col = 7;
        if (lyr->off) col = -abs(col);
        int flags = lyr->frozen ? 1 : 0;
        fprintf(fp, "0\nLAYER\n2\n%s\n62\n%d\n70\n%d\n", lname, col, flags);
    }
    fprintf(fp, "0\nENDTAB\n0\nENDSEC\n");

    fprintf(fp, "0\nSECTION\n2\nENTITIES\n");
    unsigned long written = 0;
    char layerName[256];

    for (BITCODE_BL i = 0; i < dwg->num_objects; i++) {
        Dwg_Object *obj = &dwg->object[i];
        if (obj->supertype != DWG_SUPERTYPE_ENTITY || !obj->tio.entity) continue;
        Dwg_Object_Entity *ent = obj->tio.entity;
        if (ent->invisible) continue;

        get_entity_layer(dwg, ent, layerName, sizeof(layerName));
        sanitize_single_line(layerName);
        int col = get_entity_color(ent);

        switch (obj->fixedtype) {
            case DWG_TYPE_LINE: {
                Dwg_Entity_LINE *ln = ent->tio.LINE;
                if (!ln) break;
                if (!isfinite(ln->start.x) || !isfinite(ln->start.y) ||
                    !isfinite(ln->end.x) || !isfinite(ln->end.y)) break;
                fprintf(fp, "0\nLINE\n8\n%s\n62\n%d\n10\n%.6f\n20\n%.6f\n11\n%.6f\n21\n%.6f\n",
                        layerName, col, ln->start.x, ln->start.y, ln->end.x, ln->end.y);
                written++;
                break;
            }
            case DWG_TYPE_LWPOLYLINE: {
                Dwg_Entity_LWPOLYLINE *pl = ent->tio.LWPOLYLINE;
                if (!pl || !pl->points || pl->num_points < 2 || pl->num_points > 50000) break;
                int closed = (pl->flag & 512) || (pl->flag & 1) ? 1 : 0;
                fprintf(fp, "0\nLWPOLYLINE\n8\n%s\n62\n%d\n70\n%d\n", layerName, col, closed);
                int hasBulges = (pl->bulges && pl->num_bulges == pl->num_points);
                for (BITCODE_BL j = 0; j < pl->num_points; j++) {
                    double px = pl->points[j].x;
                    double py = pl->points[j].y;
                    if (!isfinite(px) || !isfinite(py)) continue;
                    fprintf(fp, "10\n%.6f\n20\n%.6f\n", px, py);
                    if (hasBulges && isfinite(pl->bulges[j]) && fabs(pl->bulges[j]) > 1e-5) {
                        fprintf(fp, "42\n%.6f\n", pl->bulges[j]);
                    }
                }
                written++;
                break;
            }
            case DWG_TYPE_CIRCLE: {
                Dwg_Entity_CIRCLE *ci = ent->tio.CIRCLE;
                if (!ci || !isfinite(ci->center.x) || !isfinite(ci->center.y) || !isfinite(ci->radius) || ci->radius <= 0.0) break;
                fprintf(fp, "0\nCIRCLE\n8\n%s\n62\n%d\n10\n%.6f\n20\n%.6f\n40\n%.6f\n",
                        layerName, col, ci->center.x, ci->center.y, ci->radius);
                written++;
                break;
            }
            case DWG_TYPE_ARC: {
                Dwg_Entity_ARC *ar = ent->tio.ARC;
                if (!ar || !isfinite(ar->center.x) || !isfinite(ar->center.y) || !isfinite(ar->radius) || ar->radius <= 0.0) break;
                double sa = ar->start_angle * 180.0 / M_PI;
                double ea = ar->end_angle * 180.0 / M_PI;
                fprintf(fp, "0\nARC\n8\n%s\n62\n%d\n10\n%.6f\n20\n%.6f\n40\n%.6f\n50\n%.4f\n51\n%.4f\n",
                        layerName, col, ar->center.x, ar->center.y, ar->radius, sa, ea);
                written++;
                break;
            }
            case DWG_TYPE_ELLIPSE: {
                Dwg_Entity_ELLIPSE *el = ent->tio.ELLIPSE;
                if (!el || !isfinite(el->center.x) || !isfinite(el->center.y) ||
                    !isfinite(el->sm_axis.x) || !isfinite(el->sm_axis.y)) break;
                double ratio = (isfinite(el->axis_ratio) && el->axis_ratio > 0.0) ? el->axis_ratio : 1.0;
                double sp = isfinite(el->start_angle) ? el->start_angle : 0.0;
                double ep = isfinite(el->end_angle) ? el->end_angle : (2.0 * M_PI);
                fprintf(fp, "0\nELLIPSE\n8\n%s\n62\n%d\n10\n%.6f\n20\n%.6f\n11\n%.6f\n21\n%.6f\n40\n%.6f\n41\n%.6f\n42\n%.6f\n",
                        layerName, col, el->center.x, el->center.y, el->sm_axis.x, el->sm_axis.y, ratio, sp, ep);
                written++;
                break;
            }
            case DWG_TYPE_SPLINE: {
                Dwg_Entity_SPLINE *sp = ent->tio.SPLINE;
                if (!sp || !sp->ctrl_pts || sp->num_ctrl_pts < 2 || sp->num_ctrl_pts > 20000) break;
                fprintf(fp, "0\nSPLINE\n8\n%s\n62\n%d\n", layerName, col);
                for (BITCODE_BL j = 0; j < sp->num_ctrl_pts; j++) {
                    double px = sp->ctrl_pts[j].x;
                    double py = sp->ctrl_pts[j].y;
                    if (!isfinite(px) || !isfinite(py)) continue;
                    fprintf(fp, "10\n%.6f\n20\n%.6f\n", px, py);
                }
                written++;
                break;
            }
            case DWG_TYPE_TEXT: {
                Dwg_Entity_TEXT *tx = ent->tio.TEXT;
                if (!tx || !tx->text_value || !isfinite(tx->ins_pt.x) || !isfinite(tx->ins_pt.y)) break;
                char *u8 = NULL;
                int mustFree = 0;
                if (dwg->header.from_version >= R_2007) {
                    u8 = bit_convert_TU((BITCODE_TU)tx->text_value);
                    mustFree = 1;
                } else {
                    u8 = (char *)tx->text_value;
                }
                if (u8 && u8[0]) {
                    char tbuf[512];
                    snprintf(tbuf, sizeof(tbuf), "%s", u8);
                    sanitize_single_line(tbuf);
                    double h = (isfinite(tx->height) && tx->height > 0.0) ? tx->height : 1.0;
                    double rot = isfinite(tx->rotation) ? (tx->rotation * 180.0 / M_PI) : 0.0;
                    fprintf(fp, "0\nTEXT\n8\n%s\n62\n%d\n10\n%.6f\n20\n%.6f\n40\n%.6f\n50\n%.4f\n1\n%s\n",
                            layerName, col, tx->ins_pt.x, tx->ins_pt.y, h, rot, tbuf);
                    written++;
                }
                if (mustFree && u8) free(u8);
                break;
            }
            case DWG_TYPE_MTEXT: {
                Dwg_Entity_MTEXT *mt = ent->tio.MTEXT;
                if (!mt || !mt->text || !isfinite(mt->ins_pt.x) || !isfinite(mt->ins_pt.y)) break;
                char *u8 = NULL;
                int mustFree = 0;
                if (dwg->header.from_version >= R_2007) {
                    u8 = bit_convert_TU((BITCODE_TU)mt->text);
                    mustFree = 1;
                } else {
                    u8 = (char *)mt->text;
                }
                if (u8 && u8[0]) {
                    char tbuf[512];
                    snprintf(tbuf, sizeof(tbuf), "%s", u8);
                    sanitize_single_line(tbuf);
                    double h = (isfinite(mt->text_height) && mt->text_height > 0.0) ? mt->text_height : 1.0;
                    fprintf(fp, "0\nMTEXT\n8\n%s\n62\n%d\n10\n%.6f\n20\n%.6f\n40\n%.6f\n1\n%s\n",
                            layerName, col, mt->ins_pt.x, mt->ins_pt.y, h, tbuf);
                    written++;
                }
                if (mustFree && u8) free(u8);
                break;
            }
            case DWG_TYPE_SOLID: {
                Dwg_Entity_SOLID *so = ent->tio.SOLID;
                if (!so) break;
                if (!isfinite(so->corner1.x) || !isfinite(so->corner1.y)) break;
                fprintf(fp, "0\nSOLID\n8\n%s\n62\n%d\n10\n%.6f\n20\n%.6f\n11\n%.6f\n21\n%.6f\n12\n%.6f\n22\n%.6f\n13\n%.6f\n23\n%.6f\n",
                        layerName, col,
                        so->corner1.x, so->corner1.y,
                        so->corner2.x, so->corner2.y,
                        so->corner3.x, so->corner3.y,
                        so->corner4.x, so->corner4.y);
                written++;
                break;
            }
            default:
                break;
        }
    }

    fprintf(fp, "0\nENDSEC\n0\nEOF\n");
    fclose(fp);
    return written;
}

/*
 * mode:
 *   0 = Standard full DXF via LibreDWG dwg_write_dxf (with automatic in-memory fallback to direct safe DXF)
 *   1 = Direct safe C entity extractor (never touches out_dxf.c)
 */
JNIEXPORT jstring JNICALL
Java_com_dwgcep_app_DwgBridge_nativeConvertDwgToDxf(
        JNIEnv *env,
        jobject thiz,
        jstring jInputPath,
        jstring jOutputPath,
        jint jTargetVersion,
        jint jMode) {
    (void)thiz;
    const char *inputPath = (*env)->GetStringUTFChars(env, jInputPath, NULL);
    const char *outputPath = (*env)->GetStringUTFChars(env, jOutputPath, NULL);
    char resultBuf[512];

    if (!inputPath || !outputPath) {
        if (inputPath) (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        if (outputPath) (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, "ERR|-1|Gecersiz dosya yolu");
    }

    FILE *chk = fopen(inputPath, "rb");
    if (!chk) {
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, "ERR|-3|Dosya acilamadi");
    }
    char hdr[7] = {0};
    size_t nread = fread(hdr, 1, 6, chk);
    fclose(chk);
    if (nread < 6 || (strncmp(hdr, "AC10", 4) != 0 && strncmp(hdr, "MC0.", 4) != 0)) {
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, "ERR|-4|Gecerli bir DWG dosyasi degil");
    }

    struct sigaction old_sa[5];
    install_signal_handlers(old_sa);

    Dwg_Data dwg;
    memset(&dwg, 0, sizeof(Dwg_Data));
    dwg.opts = 0;

    int readErr = 0;
    g_caught_sig = 0;
    g_jmp_active = 1;
    if (sigsetjmp(g_jmp_buf, 1) != 0) {
        g_jmp_active = 0;
        restore_signal_handlers(old_sa);
        snprintf(resultBuf, sizeof(resultBuf), "ERR|-99|LibreDWG okuma sinyali yakalandi (sig=%d, hdr=%s)", (int)g_caught_sig, hdr);
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, resultBuf);
    }
    readErr = dwg_read_file(inputPath, &dwg);
    g_jmp_active = 0;

    int fatalMask = DWG_ERR_INVALIDDWG | DWG_ERR_IOERROR | DWG_ERR_OUTOFMEM;
    if ((readErr & fatalMask) != 0 || dwg.num_objects == 0) {
        snprintf(resultBuf, sizeof(resultBuf), "ERR|%d|DWG okunamadi (kod: 0x%x, obj: %u)", readErr, readErr, (unsigned)dwg.num_objects);
        dwg_free(&dwg);
        restore_signal_handlers(old_sa);
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, resultBuf);
    }

    Dwg_Version_Type srcVer = dwg.header.from_version != R_INVALID
            ? dwg.header.from_version
            : dwg.header.version;
    const char *srcName = version_to_name(srcVer);

    if (jMode == 1) {
        unsigned long cnt = 0;
        g_caught_sig = 0;
        g_jmp_active = 1;
        if (sigsetjmp(g_jmp_buf, 1) == 0) {
            cnt = write_direct_safe_dxf(outputPath, &dwg);
        }
        g_jmp_active = 0;
        restore_signal_handlers(old_sa);
        if (g_caught_sig == 0) dwg_free(&dwg);
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        if (g_caught_sig != 0) {
            snprintf(resultBuf, sizeof(resultBuf), "ERR|-99|Guvenli cikarma sinyali (sig=%d)", (int)g_caught_sig);
            return (*env)->NewStringUTF(env, resultBuf);
        }
        if (cnt == 0) {
            snprintf(resultBuf, sizeof(resultBuf), "ERR|-5|2B nesne bulunamadi (obj=%u, err=0x%x)", (unsigned)dwg.num_objects, readErr);
            return (*env)->NewStringUTF(env, resultBuf);
        }
        snprintf(resultBuf, sizeof(resultBuf), "OK|%s|DXF-Guvenli|%lu|%d", srcName, cnt, readErr);
        return (*env)->NewStringUTF(env, resultBuf);
    }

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
        snprintf(resultBuf, sizeof(resultBuf), "ERR|-2|DXF cikti dosyasi olusturulamadi");
        dwg_free(&dwg);
        restore_signal_handlers(old_sa);
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return (*env)->NewStringUTF(env, resultBuf);
    }

    int writeErr = 0;
    long outSize = 0;
    g_caught_sig = 0;
    g_jmp_active = 1;
    if (sigsetjmp(g_jmp_buf, 1) == 0) {
        writeErr = dwg_write_dxf(&dat, &dwg);
        fflush(dat.fh);
        outSize = ftell(dat.fh);
    } else {
        writeErr = DWG_ERR_CRITICAL;
        outSize = 0;
    }
    g_jmp_active = 0;
    fclose(dat.fh);

    unsigned long objCount = (unsigned long)dwg.num_objects;
    const char *outName = version_to_name(dwg.header.version);

    if (g_caught_sig != 0 || outSize < 256 || writeErr >= DWG_ERR_CRITICAL) {
        unsigned long cnt = 0;
        g_caught_sig = 0;
        g_jmp_active = 1;
        if (sigsetjmp(g_jmp_buf, 1) == 0) {
            cnt = write_direct_safe_dxf(outputPath, &dwg);
        }
        g_jmp_active = 0;
        restore_signal_handlers(old_sa);
        if (g_caught_sig == 0) dwg_free(&dwg);
        (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        if (cnt > 0) {
            snprintf(resultBuf, sizeof(resultBuf), "OK|%s|DXF-Guvenli|%lu|%d", srcName, cnt, readErr | writeErr);
        } else {
            snprintf(resultBuf, sizeof(resultBuf), "ERR|%d|DXF yazma hatasi (kod: 0x%x, sig=%d)", writeErr, writeErr, (int)g_caught_sig);
        }
        return (*env)->NewStringUTF(env, resultBuf);
    }

    restore_signal_handlers(old_sa);
    dwg_free(&dwg);
    (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
    (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
    snprintf(resultBuf, sizeof(resultBuf), "OK|%s|%s|%lu|%d", srcName, outName, objCount, readErr | writeErr);
    return (*env)->NewStringUTF(env, resultBuf);
}

JNIEXPORT jstring JNICALL
Java_com_dwgcep_app_DwgBridge_nativeGetEngineVersion(JNIEnv *env, jobject thiz) {
    (void)thiz;
    return (*env)->NewStringUTF(env, "LibreDWG " PACKAGE_VERSION " (arm64-v8a)");
}
