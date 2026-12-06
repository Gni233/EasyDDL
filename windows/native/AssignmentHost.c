#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <dwmapi.h>
#include <jawt.h>
#include <jawt_md.h>
#include <stdint.h>
#include <wchar.h>

JNIEXPORT jlong JNICALL Java_app_easyddl_windows_AssignmentHost_nativeWindow(JNIEnv *environment, jclass type, jobject canvas)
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

JNIEXPORT void JNICALL Java_app_easyddl_windows_AssignmentHost_nativeStyleCaption(JNIEnv *environment, jclass type,
        jlong handle, jboolean dark, jint background, jint foreground)
{
    (void)environment;
    (void)type;
    HWND window = GetAncestor((HWND)(intptr_t)handle, GA_ROOT);
    DWORD process = 0;
    if (window == NULL || !GetWindowThreadProcessId(window, &process) || process != GetCurrentProcessId()
            || (GetWindowLongPtrW(window, GWL_STYLE) & WS_CAPTION) != WS_CAPTION) return;

    BOOL immersive = dark == JNI_TRUE;
    DwmSetWindowAttribute(window, DWMWA_USE_IMMERSIVE_DARK_MODE, &immersive, sizeof(immersive));
    COLORREF caption = dark ? RGB(background >> 16, background >> 8, background) : DWMWA_COLOR_DEFAULT;
    COLORREF ink = dark ? RGB(foreground >> 16, foreground >> 8, foreground) : DWMWA_COLOR_DEFAULT;
    DwmSetWindowAttribute(window, DWMWA_CAPTION_COLOR, &caption, sizeof(caption));
    DwmSetWindowAttribute(window, DWMWA_TEXT_COLOR, &ink, sizeof(ink));
}

// The shell owns its windows. All writes below target the card in our own process.
static const WCHAR ownerProperty[] = L"EasyDDL.Card.OriginalOwner";
#define NO_PREVIOUS_OWNER ((HANDLE)(INT_PTR)-1)

typedef struct DesktopSearch {
    HWND shell;
    DWORD process;
    HWND icons;
    BOOL shellOnCurrentDesktop;
} DesktopSearch;

static BOOL windowClass(HWND window, const WCHAR *expected)
{
    WCHAR name[64];
    return GetClassNameW(window, name, ARRAYSIZE(name)) > 0 && wcscmp(name, expected) == 0;
}

static BOOL CALLBACK discoverDesktop(HWND top, LPARAM data)
{
    DesktopSearch *search = (DesktopSearch *)data;
    if (top == search->shell) search->shellOnCurrentDesktop = TRUE;
    DWORD process = 0;
    GetWindowThreadProcessId(top, &process);
    if (process != search->process || !IsWindowVisible(top)
            || (top != search->shell && !windowClass(top, L"WorkerW"))) return TRUE;

    HWND icons = FindWindowExW(top, NULL, L"SHELLDLL_DefView", NULL);
    if (icons != NULL) {
        DWORD iconsProcess = 0;
        GetWindowThreadProcessId(icons, &iconsProcess);
        if (iconsProcess == search->process && (search->icons == NULL || top == search->shell)) search->icons = icons;
    }
    return TRUE;
}

static BOOL isExplorer(DWORD process)
{
    HANDLE handle = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, process);
    if (handle == NULL) return FALSE;
    WCHAR exe[MAX_PATH], expected[MAX_PATH];
    DWORD length = ARRAYSIZE(exe);
    UINT directory = GetWindowsDirectoryW(expected, ARRAYSIZE(expected));
    BOOL verified = directory > 0 && directory + ARRAYSIZE(L"\\explorer.exe") <= ARRAYSIZE(expected)
            && QueryFullProcessImageNameW(handle, 0, exe, &length);
    CloseHandle(handle);
    if (!verified) return FALSE;
    wcscpy_s(expected + directory, ARRAYSIZE(expected) - directory, L"\\explorer.exe");
    return CompareStringOrdinal(exe, -1, expected, -1, TRUE) == CSTR_EQUAL;
}

static HWND desktopIcons(void)
{
    DesktopSearch search = {0};
    search.shell = GetShellWindow();
    if (search.shell == NULL || !windowClass(search.shell, L"Progman")) return NULL;
    GetWindowThreadProcessId(search.shell, &search.process);
    if (search.process == 0 || !EnumWindows(discoverDesktop, (LPARAM)&search)
            || !search.shellOnCurrentDesktop || search.icons == NULL || !isExplorer(search.process)) return NULL;
    return search.icons;
}

static BOOL changeOwner(HWND window, HWND owner)
{
    SetLastError(ERROR_SUCCESS);
    LONG_PTR previous = SetWindowLongPtrW(window, GWLP_HWNDPARENT, (LONG_PTR)owner);
    return (previous != 0 || GetLastError() == ERROR_SUCCESS) && GetWindow(window, GW_OWNER) == owner;
}

static BOOL restoreOwner(HWND window, HANDLE original, BOOL show)
{
    if (original == NULL) return TRUE;
    HWND owner = original == NO_PREVIOUS_OWNER ? NULL : (HWND)original;
    DWORD process = 0;
    if (owner != NULL && GetWindowThreadProcessId(owner, &process) && process != GetCurrentProcessId()) return FALSE;
    if (owner != NULL && !IsWindow(owner)) owner = NULL;
    if (!changeOwner(window, owner)) return FALSE;
    RemovePropW(window, ownerProperty);
    return !show || SetWindowPos(window, NULL, 0, 0, 0, 0,
            SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOZORDER | SWP_SHOWWINDOW);
}

JNIEXPORT jint JNICALL Java_app_easyddl_windows_AssignmentHost_nativeDesktopOwner(JNIEnv *environment, jclass type,
        jlong handle, jboolean attach, jboolean showWhenDetached)
{
    (void)environment;
    (void)type;
    HWND window = GetAncestor((HWND)(intptr_t)handle, GA_ROOT);
    DWORD process = 0;
    if (window == NULL || !GetWindowThreadProcessId(window, &process) || process != GetCurrentProcessId()) return 2;

    HANDLE original = GetPropW(window, ownerProperty);
    HWND target = attach ? desktopIcons() : NULL;
    if (original != NULL && target != NULL && GetWindow(window, GW_OWNER) == target) return 1;
    if (!restoreOwner(window, original, showWhenDetached)) return 2;
    if (target == NULL || !IsWindowVisible(target)) return 0;

    HWND owner = GetWindow(window, GW_OWNER);
    if (owner != NULL && (!GetWindowThreadProcessId(owner, &process) || process != GetCurrentProcessId())) return 0;
    original = owner == NULL ? NO_PREVIOUS_OWNER : (HANDLE)owner;
    if (!SetPropW(window, ownerProperty, original)) return 0;
    if (changeOwner(window, target)
            && SetWindowPos(window, HWND_BOTTOM, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOOWNERZORDER)
            && IsWindowVisible(window)) return 1;
    return restoreOwner(window, original, showWhenDetached) ? 0 : 2;
}
