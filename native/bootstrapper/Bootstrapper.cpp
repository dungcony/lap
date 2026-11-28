#define NOMINMAX
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

static const char kMagic[8] = { 'L', 'C', 'H', 'K', 'Z', 'I', 'P', '1' };

static bool FileExistsW(const std::wstring& path) {
    DWORD attrs = GetFileAttributesW(path.c_str());
    return attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

static bool DirExistsW(const std::wstring& path) {
    DWORD attrs = GetFileAttributesW(path.c_str());
    return attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_DIRECTORY) != 0;
}

static void RemoveDirectoryRecursive(const std::wstring& dir) {
    WIN32_FIND_DATAW fd{};
    std::wstring pattern = dir + L"\\*";
    HANDLE hFind = FindFirstFileW(pattern.c_str(), &fd);
    if (hFind != INVALID_HANDLE_VALUE) {
        do {
            if (std::wcscmp(fd.cFileName, L".") == 0 || std::wcscmp(fd.cFileName, L"..") == 0) {
                continue;
            }
            std::wstring child = dir + L"\\" + fd.cFileName;
            if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) {
                RemoveDirectoryRecursive(child);
            } else {
                SetFileAttributesW(child.c_str(), FILE_ATTRIBUTE_NORMAL);
                DeleteFileW(child.c_str());
            }
        } while (FindNextFileW(hFind, &fd));
        FindClose(hFind);
    }
    SetFileAttributesW(dir.c_str(), FILE_ATTRIBUTE_NORMAL);
    RemoveDirectoryW(dir.c_str());
}

static int RunSilentCommand(std::wstring cmdLine, const std::wstring& workDir) {
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION pi{};

    if (!CreateProcessW(nullptr, &cmdLine[0], nullptr, nullptr, FALSE,
            CREATE_NO_WINDOW, nullptr, workDir.c_str(), &si, &pi)) {
        return -1;
    }
    WaitForSingleObject(pi.hProcess, INFINITE);
    DWORD exitCode = 1;
    GetExitCodeProcess(pi.hProcess, &exitCode);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return static_cast<int>(exitCode);
}

static LRESULT CALLBACK SplashWndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    switch (msg) {
        case WM_PAINT: {
            PAINTSTRUCT ps;
            HDC hdc = BeginPaint(hwnd, &ps);
            RECT rc{};
            GetClientRect(hwnd, &rc);

            HBRUSH bgBrush = CreateSolidBrush(RGB(30, 34, 42));
            FillRect(hdc, &rc, bgBrush);
            DeleteObject(bgBrush);

            HBRUSH borderBrush = CreateSolidBrush(RGB(68, 138, 255));
            FrameRect(hdc, &rc, borderBrush);
            DeleteObject(borderBrush);

            SetBkMode(hdc, TRANSPARENT);
            HFONT titleFont = CreateFontW(22, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
                DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                DEFAULT_PITCH | FF_SWISS, L"Segoe UI");
            HFONT subFont = CreateFontW(15, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
                DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                DEFAULT_PITCH | FF_SWISS, L"Segoe UI");

            HGDIOBJ oldFont = SelectObject(hdc, titleFont);
            SetTextColor(hdc, RGB(240, 244, 248));
            RECT titleRc = { 20, 22, rc.right - 20, 56 };
            DrawTextW(hdc, L"Laptop & PC Checker", -1, &titleRc, DT_CENTER | DT_SINGLELINE);

            SelectObject(hdc, subFont);
            SetTextColor(hdc, RGB(175, 190, 210));
            RECT subRc = { 20, 62, rc.right - 20, 96 };
            DrawTextW(hdc, L"\u0110ang gi\u1EA3i n\u00E9n m\u00F4i tr\u01B0\u1EDDng ki\u1EC3m tra ph\u1EA7n c\u1EE9ng...", -1, &subRc, DT_CENTER | DT_SINGLELINE);

            SelectObject(hdc, oldFont);
            DeleteObject(titleFont);
            DeleteObject(subFont);
            EndPaint(hwnd, &ps);
            return 0;
        }
        case WM_DESTROY:
            return 0;
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

static HWND CreateSplashWindow(HINSTANCE hInstance) {
    WNDCLASSW wc{};
    wc.lpfnWndProc = SplashWndProc;
    wc.hInstance = hInstance;
    wc.lpszClassName = L"LaptopCheckerSplash";
    wc.hCursor = LoadCursor(nullptr, IDC_WAIT);
    RegisterClassW(&wc);

    int width = 420;
    int height = 115;
    int screenW = GetSystemMetrics(SM_CXSCREEN);
    int screenH = GetSystemMetrics(SM_CYSCREEN);
    int x = (screenW - width) / 2;
    int y = (screenH - height) / 2;

    HWND hwnd = CreateWindowExW(
        WS_EX_TOPMOST | WS_EX_TOOLWINDOW,
        wc.lpszClassName,
        L"Laptop & PC Checker",
        WS_POPUP | WS_VISIBLE,
        x, y, width, height,
        nullptr, nullptr, hInstance, nullptr);

    if (hwnd) {
        UpdateWindow(hwnd);
        MSG msg{};
        while (PeekMessageW(&msg, hwnd, 0, 0, PM_REMOVE)) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    return hwnd;
}

static bool ExtractEmbeddedPayload(const std::wstring& exePath, const std::wstring& targetDir, bool* hasEmbeddedOut) {
    *hasEmbeddedOut = false;
    HANDLE hExe = CreateFileW(exePath.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
        OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (hExe == INVALID_HANDLE_VALUE) return false;

    LARGE_INTEGER fileSize{};
    if (!GetFileSizeEx(hExe, &fileSize) || fileSize.QuadPart < 16) {
        CloseHandle(hExe);
        return false;
    }

    LARGE_INTEGER footerOffset{};
    footerOffset.QuadPart = fileSize.QuadPart - 16;
    if (!SetFilePointerEx(hExe, footerOffset, nullptr, FILE_BEGIN)) {
        CloseHandle(hExe);
        return false;
    }

    uint64_t payloadSize = 0;
    char magic[8]{};
    DWORD bytesRead = 0;
    if (!ReadFile(hExe, &payloadSize, sizeof(payloadSize), &bytesRead, nullptr) || bytesRead != 8 ||
        !ReadFile(hExe, magic, sizeof(magic), &bytesRead, nullptr) || bytesRead != 8) {
        CloseHandle(hExe);
        return false;
    }

    if (std::memcmp(magic, kMagic, 8) != 0) {
        CloseHandle(hExe);
        return false;
    }

    *hasEmbeddedOut = true;
    if (payloadSize == 0 || static_cast<LONGLONG>(payloadSize) > fileSize.QuadPart - 16) {
        CloseHandle(hExe);
        return false;
    }

    CreateDirectoryW(targetDir.c_str(), nullptr);
    std::wstring zipPath = targetDir + L"\\payload.zip";
    HANDLE hZip = CreateFileW(zipPath.c_str(), GENERIC_WRITE, 0, nullptr,
        CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (hZip == INVALID_HANDLE_VALUE) {
        CloseHandle(hExe);
        return false;
    }

    LARGE_INTEGER payloadStart{};
    payloadStart.QuadPart = fileSize.QuadPart - 16 - static_cast<LONGLONG>(payloadSize);
    SetFilePointerEx(hExe, payloadStart, nullptr, FILE_BEGIN);

    std::vector<char> buffer(1024 * 1024);
    uint64_t remaining = payloadSize;
    bool copyOk = true;
    while (remaining > 0) {
        DWORD toRead = static_cast<DWORD>(remaining < buffer.size() ? remaining : buffer.size());
        DWORD got = 0;
        if (!ReadFile(hExe, buffer.data(), toRead, &got, nullptr) || got == 0) {
            copyOk = false;
            break;
        }
        DWORD written = 0;
        if (!WriteFile(hZip, buffer.data(), got, &written, nullptr) || written != got) {
            copyOk = false;
            break;
        }
        remaining -= got;
    }

    CloseHandle(hZip);
    CloseHandle(hExe);
    if (!copyOk) {
        DeleteFileW(zipPath.c_str());
        return false;
    }

    // Prefer native Windows bsdtar (tar.exe) for fast extraction, falling back to PowerShell Expand-Archive.
    std::wstring tarCmd = L"tar.exe -xf \"" + zipPath + L"\" -C \"" + targetDir + L"\"";
    int rc = RunSilentCommand(tarCmd, targetDir);
    if (rc != 0) {
        std::wstring psCmd = L"powershell.exe -NoProfile -ExecutionPolicy Bypass -Command \"Expand-Archive -LiteralPath '" +
            zipPath + L"' -DestinationPath '" + targetDir + L"' -Force\"";
        rc = RunSilentCommand(psCmd, targetDir);
    }

    DeleteFileW(zipPath.c_str());
    return rc == 0;
}

int WINAPI wWinMain(HINSTANCE hInstance, HINSTANCE, PWSTR, int) {
    SetProcessDPIAware();

    wchar_t exePathBuf[MAX_PATH * 4]{};
    DWORD pathLen = GetModuleFileNameW(nullptr, exePathBuf, MAX_PATH * 4);
    if (pathLen == 0) return 1;
    std::wstring exePath(exePathBuf, pathLen);

    size_t lastSlash = exePath.find_last_of(L"\\/");
    std::wstring exeDir = (lastSlash != std::wstring::npos) ? exePath.substr(0, lastSlash) : L".";

    wchar_t tempBaseBuf[MAX_PATH * 2]{};
    GetTempPathW(MAX_PATH * 2, tempBaseBuf);
    std::wstring tempDir = std::wstring(tempBaseBuf) + L"LaptopChecker_" +
        std::to_wstring(GetCurrentProcessId()) + L"_" + std::to_wstring(GetTickCount64());

    HWND splash = CreateSplashWindow(hInstance);
    bool hasEmbedded = false;
    bool usingTemp = false;
    std::wstring appRoot = exeDir;

    if (ExtractEmbeddedPayload(exePath, tempDir, &hasEmbedded)) {
        appRoot = tempDir;
        usingTemp = true;
    } else if (hasEmbedded) {
        if (splash) DestroyWindow(splash);
        RemoveDirectoryRecursive(tempDir);
        MessageBoxW(nullptr,
            L"Kh\u00F4ng th\u1EC3 gi\u1EA3i n\u00E9n g\u00F3i \u1EE9ng d\u1EE5ng t\u1EA1m th\u1EDDi.\nVui l\u00F2ng ki\u1EC3m tra dung l\u01B0\u1EE3ng \u1ED5 C: ho\u1EB7c ch\u1EA1y l\u1EA1i v\u1EDBi quy\u1EC1n Administrator.",
            L"Laptop & PC Checker", MB_OK | MB_ICONERROR);
        return 2;
    }

    std::wstring javawPath = appRoot + L"\\runtime\\bin\\javaw.exe";
    if (!FileExistsW(javawPath)) {
        javawPath = L"javaw.exe";
    }

    std::wstring jarPath = appRoot + L"\\app\\laptop-checker.jar";
    if (!FileExistsW(jarPath)) {
        if (splash) DestroyWindow(splash);
        if (usingTemp) RemoveDirectoryRecursive(tempDir);
        MessageBoxW(nullptr,
            L"Kh\u00F4ng t\u00ECm th\u1EA5y file ch\u01B0\u01A1ng tr\u00ECnh laptop-checker.jar.",
            L"Laptop & PC Checker", MB_OK | MB_ICONERROR);
        return 3;
    }

    std::wstring toolsDir = appRoot + L"\\tools";
    std::wstring cmdLine = L"\"" + javawPath + L"\" -Dapp.tools.dir=\"" + toolsDir +
        L"\" -Dsun.java2d.dpiaware=true -Xmx1024m -jar \"" + jarPath + L"\"";

    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};

    BOOL started = CreateProcessW(
        nullptr,
        &cmdLine[0],
        nullptr,
        nullptr,
        FALSE,
        0,
        nullptr,
        appRoot.c_str(),
        &si,
        &pi);

    if (splash) {
        DestroyWindow(splash);
    }

    if (!started) {
        if (usingTemp) RemoveDirectoryRecursive(tempDir);
        MessageBoxW(nullptr,
            L"Kh\u00F4ng th\u1EC3 kh\u1EDFi ch\u1EA1y Java Runtime cho Laptop & PC Checker.",
            L"Laptop & PC Checker", MB_OK | MB_ICONERROR);
        return 4;
    }

    WaitForSingleObject(pi.hProcess, INFINITE);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);

    if (usingTemp && DirExistsW(tempDir)) {
        for (int attempt = 0; attempt < 5; ++attempt) {
            RemoveDirectoryRecursive(tempDir);
            if (!DirExistsW(tempDir)) break;
            Sleep(250);
        }
    }

    return 0;
}
