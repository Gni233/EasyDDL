#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <jawt.h>
#include <jawt_md.h>
#include <stdint.h>

JNIEXPORT jlong JNICALL Java_app_luohui_windows_AssignmentHost_nativeWindow(JNIEnv *environment, jclass type, jobject canvas)
{
    JAWT awt = {0};
    awt.version = JAWT_VERSION_1_4;
    if (!JAWT_GetAWT(environment, &awt)) return 0;

    JAWT_DrawingSurface *surface = awt.GetDrawingSurface(environment, canvas);
    if (surface == NULL) return 0;

    HWND window = NULL;
    if ((surface->Lock(surface) & JAWT_LOCK_ERROR) == 0) {
        JAWT_DrawingSurfaceInfo *drawing = surface->GetDrawingSurfaceInfo(surface);
        if (drawing != NULL) {
            JAWT_Win32DrawingSurfaceInfo *platform = drawing->platformInfo;
            if (platform != NULL) window = platform->hwnd;
            surface->FreeDrawingSurfaceInfo(drawing);
        }
        surface->Unlock(surface);
    }

    awt.FreeDrawingSurface(surface);
    return (jlong)(intptr_t)window;
}
