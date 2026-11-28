#define NOMINMAX
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mfreadwrite.h>
#include <mferror.h>
#include <wincrypt.h>
#include <objbase.h>
#include <gdiplus.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstdint>
#include <string>
#include <vector>

static std::string WideToUtf8(const wchar_t* wstr) {
    if (!wstr) return "";
    int needed = WideCharToMultiByte(CP_UTF8, 0, wstr, -1, nullptr, 0, nullptr, nullptr);
    if (needed <= 1) return "";
    std::string out(needed - 1, '\0');
    WideCharToMultiByte(CP_UTF8, 0, wstr, -1, &out[0], needed, nullptr, nullptr);
    return out;
}

static std::string EscapeJson(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 8);
    for (char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(c));
                    out += buf;
                } else {
                    out += c;
                }
        }
    }
    return out;
}

static bool ShouldStopFromStdin() {
    HANDLE hIn = GetStdHandle(STD_INPUT_HANDLE);
    if (hIn == INVALID_HANDLE_VALUE || hIn == nullptr) return false;
    if (GetFileType(hIn) == FILE_TYPE_PIPE) {
        DWORD avail = 0;
        if (!PeekNamedPipe(hIn, nullptr, 0, nullptr, &avail, nullptr)) {
            return true;
        }
        if (avail > 0) {
            char buf[64];
            DWORD read = 0;
            if (ReadFile(hIn, buf, sizeof(buf) - 1, &read, nullptr) && read > 0) {
                buf[read] = '\0';
                if (std::strstr(buf, "STOP") != nullptr || std::strstr(buf, "stop") != nullptr) {
                    return true;
                }
            }
        }
    }
    return false;
}

static bool GetEncoderClsid(const WCHAR* mimeType, CLSID* pClsid) {
    UINT num = 0;
    UINT size = 0;
    Gdiplus::GetImageEncodersSize(&num, &size);
    if (size == 0) return false;
    std::vector<uint8_t> mem(size);
    auto* pImageCodecInfo = reinterpret_cast<Gdiplus::ImageCodecInfo*>(mem.data());
    Gdiplus::GetImageEncoders(num, size, pImageCodecInfo);
    for (UINT j = 0; j < num; ++j) {
        if (std::wcscmp(pImageCodecInfo[j].MimeType, mimeType) == 0) {
            *pClsid = pImageCodecInfo[j].Clsid;
            return true;
        }
    }
    return false;
}

static std::string Base64Encode(const uint8_t* data, DWORD len) {
    DWORD outLen = 0;
    if (!CryptBinaryToStringA(data, len, CRYPT_STRING_BASE64 | CRYPT_STRING_NOCRLF, nullptr, &outLen)) {
        return "";
    }
    std::string out(outLen, '\0');
    if (!CryptBinaryToStringA(data, len, CRYPT_STRING_BASE64 | CRYPT_STRING_NOCRLF, &out[0], &outLen)) {
        return "";
    }
    if (!out.empty() && out.back() == '\0') out.pop_back();
    return out;
}

static HRESULT ConfigureReaderRgb32(IMFSourceReader* reader, UINT32* outW, UINT32* outH, LONG* outStride) {
    IMFMediaType* partialType = nullptr;
    HRESULT hr = MFCreateMediaType(&partialType);
    if (FAILED(hr)) return hr;

    partialType->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    partialType->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_RGB32);
    hr = reader->SetCurrentMediaType(static_cast<DWORD>(MF_SOURCE_READER_FIRST_VIDEO_STREAM), nullptr, partialType);
    partialType->Release();
    if (FAILED(hr)) return hr;

    IMFMediaType* currentType = nullptr;
    hr = reader->GetCurrentMediaType(static_cast<DWORD>(MF_SOURCE_READER_FIRST_VIDEO_STREAM), &currentType);
    if (FAILED(hr)) return hr;

    MFGetAttributeSize(currentType, MF_MT_FRAME_SIZE, outW, outH);
    UINT32 strideVal = 0;
    if (SUCCEEDED(currentType->GetUINT32(MF_MT_DEFAULT_STRIDE, &strideVal))) {
        *outStride = static_cast<LONG>(static_cast<INT32>(strideVal));
    } else {
        *outStride = static_cast<LONG>(*outW * 4);
    }
    currentType->Release();
    return S_OK;
}

static int ListCameras() {
    IMFAttributes* attrs = nullptr;
    HRESULT hr = MFCreateAttributes(&attrs, 1);
    if (FAILED(hr)) {
        std::printf("[]\n");
        return 0;
    }
    attrs->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);

    IMFActivate** devices = nullptr;
    UINT32 count = 0;
    hr = MFEnumDeviceSources(attrs, &devices, &count);
    attrs->Release();

    if (FAILED(hr) || count == 0) {
        std::printf("[]\n");
        return 0;
    }

    std::printf("[");
    for (UINT32 i = 0; i < count; ++i) {
        WCHAR* friendlyName = nullptr;
        UINT32 nameLen = 0;
        devices[i]->GetAllocatedString(MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME, &friendlyName, &nameLen);
        std::string utfName = WideToUtf8(friendlyName ? friendlyName : L"Camera");
        if (friendlyName) CoTaskMemFree(friendlyName);

        UINT32 w = 0, h = 0;
        IMFMediaSource* source = nullptr;
        if (SUCCEEDED(devices[i]->ActivateObject(IID_PPV_ARGS(&source)))) {
            IMFSourceReader* reader = nullptr;
            if (SUCCEEDED(MFCreateSourceReaderFromMediaSource(source, nullptr, &reader))) {
                IMFMediaType* currentType = nullptr;
                if (SUCCEEDED(reader->GetCurrentMediaType(static_cast<DWORD>(MF_SOURCE_READER_FIRST_VIDEO_STREAM), &currentType))) {
                    MFGetAttributeSize(currentType, MF_MT_FRAME_SIZE, &w, &h);
                    currentType->Release();
                }
                reader->Release();
            }
            source->Shutdown();
            source->Release();
        }

        std::printf("{\"index\":%u,\"name\":\"%s\",\"width\":%u,\"height\":%u}%s",
            i, EscapeJson(utfName).c_str(), w, h, (i + 1 < count) ? "," : "");
        devices[i]->Release();
    }
    CoTaskMemFree(devices);
    std::printf("]\n");
    std::fflush(stdout);
    return 0;
}

static int StreamCamera(UINT32 cameraIndex) {
    Gdiplus::GdiplusStartupInput gdiInput;
    ULONG_PTR gdiToken = 0;
    if (Gdiplus::GdiplusStartup(&gdiToken, &gdiInput, nullptr) != Gdiplus::Ok) {
        std::fprintf(stderr, "GDI+ startup failed.\n");
        return 1;
    }

    CLSID jpegClsid{};
    if (!GetEncoderClsid(L"image/jpeg", &jpegClsid)) {
        Gdiplus::GdiplusShutdown(gdiToken);
        return 2;
    }

    IMFAttributes* attrs = nullptr;
    MFCreateAttributes(&attrs, 1);
    attrs->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);

    IMFActivate** devices = nullptr;
    UINT32 count = 0;
    HRESULT hr = MFEnumDeviceSources(attrs, &devices, &count);
    attrs->Release();

    if (FAILED(hr) || cameraIndex >= count) {
        if (devices) {
            for (UINT32 i = 0; i < count; ++i) devices[i]->Release();
            CoTaskMemFree(devices);
        }
        Gdiplus::GdiplusShutdown(gdiToken);
        std::fprintf(stderr, "Khong tim thay camera index %u.\n", cameraIndex);
        return 3;
    }

    IMFMediaSource* source = nullptr;
    hr = devices[cameraIndex]->ActivateObject(IID_PPV_ARGS(&source));
    for (UINT32 i = 0; i < count; ++i) devices[i]->Release();
    CoTaskMemFree(devices);

    if (FAILED(hr) || !source) {
        Gdiplus::GdiplusShutdown(gdiToken);
        std::fprintf(stderr, "Khong mo duoc camera.\n");
        return 4;
    }

    IMFAttributes* readerAttrs = nullptr;
    MFCreateAttributes(&readerAttrs, 1);
    readerAttrs->SetUINT32(MF_SOURCE_READER_ENABLE_VIDEO_PROCESSING, TRUE);

    IMFSourceReader* reader = nullptr;
    hr = MFCreateSourceReaderFromMediaSource(source, readerAttrs, &reader);
    readerAttrs->Release();
    if (FAILED(hr) || !reader) {
        source->Shutdown();
        source->Release();
        Gdiplus::GdiplusShutdown(gdiToken);
        return 5;
    }

    UINT32 width = 640, height = 480;
    LONG stride = 640 * 4;
    hr = ConfigureReaderRgb32(reader, &width, &height, &stride);
    if (FAILED(hr) || width == 0 || height == 0) {
        reader->Release();
        source->Shutdown();
        source->Release();
        Gdiplus::GdiplusShutdown(gdiToken);
        return 6;
    }

    ULONG jpegQuality = 78;
    Gdiplus::EncoderParameters encParams{};
    encParams.Count = 1;
    encParams.Parameter[0].Guid = Gdiplus::EncoderQuality;
    encParams.Parameter[0].Type = Gdiplus::EncoderParameterValueTypeLong;
    encParams.Parameter[0].NumberOfValues = 1;
    encParams.Parameter[0].Value = &jpegQuality;

    ULONGLONG lastEmitMs = 0;
    while (!ShouldStopFromStdin()) {
        DWORD streamFlags = 0;
        LONGLONG timestamp = 0;
        IMFSample* sample = nullptr;
        hr = reader->ReadSample(static_cast<DWORD>(MF_SOURCE_READER_FIRST_VIDEO_STREAM), 0, nullptr, &streamFlags, &timestamp, &sample);
        if (FAILED(hr)) break;
        if (!sample) {
            Sleep(15);
            continue;
        }

        ULONGLONG nowMs = GetTickCount64();
        if (nowMs - lastEmitMs < 65) {
            sample->Release();
            continue;
        }

        IMFMediaBuffer* buffer = nullptr;
        if (SUCCEEDED(sample->ConvertToContiguousBuffer(&buffer)) && buffer) {
            BYTE* data = nullptr;
            DWORD maxLen = 0, curLen = 0;
            if (SUCCEEDED(buffer->Lock(&data, &maxLen, &curLen)) && data && curLen >= width * height * 4) {
                BYTE* scan0 = data;
                LONG actualStride = stride;
                if (actualStride < 0) {
                    scan0 = data + (height - 1) * static_cast<UINT32>(-actualStride);
                }

                Gdiplus::Bitmap bmp(static_cast<INT>(width), static_cast<INT>(height), static_cast<INT>(actualStride), PixelFormat32bppRGB, scan0);
                IStream* memStream = nullptr;
                if (SUCCEEDED(CreateStreamOnHGlobal(nullptr, TRUE, &memStream)) && memStream) {
                    if (bmp.Save(memStream, &jpegClsid, &encParams) == Gdiplus::Ok) {
                        HGLOBAL hGlobal = nullptr;
                        if (SUCCEEDED(GetHGlobalFromStream(memStream, &hGlobal)) && hGlobal) {
                            SIZE_T jpegSize = GlobalSize(hGlobal);
                            void* jpegPtr = GlobalLock(hGlobal);
                            if (jpegPtr && jpegSize > 0) {
                                std::string b64 = Base64Encode(static_cast<const uint8_t*>(jpegPtr), static_cast<DWORD>(jpegSize));
                                if (!b64.empty()) {
                                    std::printf("FRAME %u %u %s\n", width, height, b64.c_str());
                                    std::fflush(stdout);
                                    lastEmitMs = nowMs;
                                }
                                GlobalUnlock(hGlobal);
                            }
                        }
                    }
                    memStream->Release();
                }
                buffer->Unlock();
            }
            buffer->Release();
        }
        sample->Release();
    }

    reader->Release();
    source->Shutdown();
    source->Release();
    Gdiplus::GdiplusShutdown(gdiToken);
    return 0;
}

int main(int argc, char** argv) {
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);

    int rc = 0;
    if (argc >= 3 && std::strcmp(argv[1], "--stream") == 0) {
        UINT32 idx = static_cast<UINT32>(std::max(0, std::atoi(argv[2])));
        rc = StreamCamera(idx);
    } else {
        rc = ListCameras();
    }

    MFShutdown();
    CoUninitialize();
    return rc;
}
