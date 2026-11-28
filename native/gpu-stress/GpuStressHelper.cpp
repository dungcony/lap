#define NOMINMAX
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <d3d11.h>
#include <dxgi.h>
#include <d3dcompiler.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstdint>
#include <string>
#include <vector>
#include <algorithm>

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
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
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

struct AdapterEntry {
    UINT index;
    IDXGIAdapter1* adapter;
    DXGI_ADAPTER_DESC1 desc;
};

static std::vector<AdapterEntry> EnumerateAdapters() {
    std::vector<AdapterEntry> result;
    IDXGIFactory1* factory = nullptr;
    if (FAILED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), reinterpret_cast<void**>(&factory)))) {
        return result;
    }

    IDXGIAdapter1* adapter = nullptr;
    for (UINT i = 0; factory->EnumAdapters1(i, &adapter) != DXGI_ERROR_NOT_FOUND; ++i) {
        DXGI_ADAPTER_DESC1 desc{};
        if (SUCCEEDED(adapter->GetDesc1(&desc))) {
            // Skip Microsoft Basic Render Driver software adapter unless no hardware exists.
            if ((desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) == 0) {
                result.push_back({ i, adapter, desc });
                continue;
            }
        }
        adapter->Release();
    }
    factory->Release();
    return result;
}

static void PrintAdaptersJson(const std::vector<AdapterEntry>& adapters) {
    std::printf("[");
    for (size_t i = 0; i < adapters.size(); ++i) {
        const auto& a = adapters[i];
        std::string name = WideToUtf8(a.desc.Description);
        uint64_t dedMb = static_cast<uint64_t>(a.desc.DedicatedVideoMemory) / (1024ULL * 1024ULL);
        uint64_t sysMb = static_cast<uint64_t>(a.desc.DedicatedSystemMemory) / (1024ULL * 1024ULL);
        uint64_t sharedMb = static_cast<uint64_t>(a.desc.SharedSystemMemory) / (1024ULL * 1024ULL);

        char hexBuf[64];
        std::snprintf(hexBuf, sizeof(hexBuf),
            "{\"index\":%u,\"name\":\"%s\",\"vendorId\":\"%04X\",\"deviceId\":\"%04X\",\"subSysId\":\"%08X\",\"dedicatedVramMb\":%llu,\"dedicatedSysMb\":%llu,\"sharedSysMb\":%llu}",
            a.index,
            EscapeJson(name).c_str(),
            a.desc.VendorId,
            a.desc.DeviceId,
            a.desc.SubSysId,
            static_cast<unsigned long long>(dedMb),
            static_cast<unsigned long long>(sysMb),
            static_cast<unsigned long long>(sharedMb));
        std::printf("%s%s", hexBuf, (i + 1 < adapters.size()) ? "," : "");
    }
    std::printf("]\n");
    std::fflush(stdout);
}

static bool ShouldStopFromStdin() {
    HANDLE hIn = GetStdHandle(STD_INPUT_HANDLE);
    if (hIn == INVALID_HANDLE_VALUE || hIn == nullptr) return false;
    DWORD fileType = GetFileType(hIn);
    if (fileType == FILE_TYPE_PIPE) {
        DWORD avail = 0;
        if (!PeekNamedPipe(hIn, nullptr, 0, nullptr, &avail, nullptr)) {
            // Broken pipe indicates parent process exited or closed stdin.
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

static const char* kComputeShaderHlsl = R"(
RWStructuredBuffer<float4> bufA : register(u0);
RWStructuredBuffer<float4> bufB : register(u1);

cbuffer Params : register(b0) {
    uint elementCount;
    uint seed;
    uint pad0;
    uint pad1;
};

[numthreads(256, 1, 1)]
void CSMain(uint3 dtid : SV_DispatchThreadID) {
    uint idx = dtid.x;
    if (idx >= elementCount) return;

    float4 a = bufA[idx];
    float4 b = bufB[(idx + seed) % elementCount];
    float x = a.x + 0.00123f * float((idx + seed) & 255u);
    float y = a.y + 0.00234f;
    float z = b.z;
    float w = b.w;

    [loop]
    for (int i = 0; i < 96; ++i) {
        float s = sin(x) * cos(y) + 0.5f;
        float c = cos(z) * sin(w) - 0.5f;
        x = mad(x, 0.9991f, s * 0.017f);
        y = mad(y, 0.9987f, c * 0.019f);
        z = mad(z, 0.9993f, x * 0.013f);
        w = mad(w, 0.9989f, y * 0.011f);
    }

    bufA[idx] = float4(x, y, z, w);
}
)";

struct ShaderParams {
    uint32_t elementCount;
    uint32_t seed;
    uint32_t pad0;
    uint32_t pad1;
};

int main(int argc, char** argv) {
    bool listOnly = false;
    int requestedAdapter = -1;
    int durationSec = 120;

    for (int i = 1; i < argc; ++i) {
        if (std::strcmp(argv[i], "--list") == 0) {
            listOnly = true;
        } else if (std::strcmp(argv[i], "--adapter") == 0 && i + 1 < argc) {
            requestedAdapter = std::atoi(argv[++i]);
        } else if (std::strcmp(argv[i], "--duration") == 0 && i + 1 < argc) {
            durationSec = std::max(1, std::atoi(argv[++i]));
        }
    }

    auto adapters = EnumerateAdapters();
    if (listOnly) {
        PrintAdaptersJson(adapters);
        for (auto& a : adapters) a.adapter->Release();
        return 0;
    }

    if (adapters.empty()) {
        std::fprintf(stderr, "Khong tim thay GPU phan cung ho tro DXGI.\n");
        return 1;
    }

    size_t selectedIdx = 0;
    if (requestedAdapter >= 0) {
        bool found = false;
        for (size_t i = 0; i < adapters.size(); ++i) {
            if (static_cast<int>(adapters[i].index) == requestedAdapter) {
                selectedIdx = i;
                found = true;
                break;
            }
        }
        if (!found) selectedIdx = 0;
    } else {
        // Prefer the adapter with highest dedicated VRAM so hybrid laptops stress the dGPU.
        SIZE_T bestVram = 0;
        for (size_t i = 0; i < adapters.size(); ++i) {
            if (adapters[i].desc.DedicatedVideoMemory > bestVram) {
                bestVram = adapters[i].desc.DedicatedVideoMemory;
                selectedIdx = i;
            }
        }
    }

    IDXGIAdapter1* targetAdapter = adapters[selectedIdx].adapter;
    DXGI_ADAPTER_DESC1 targetDesc = adapters[selectedIdx].desc;

    D3D_FEATURE_LEVEL featureLevels[] = {
        D3D_FEATURE_LEVEL_11_1,
        D3D_FEATURE_LEVEL_11_0
    };
    D3D_FEATURE_LEVEL activeLevel{};
    ID3D11Device* device = nullptr;
    ID3D11DeviceContext* context = nullptr;

    HRESULT hr = D3D11CreateDevice(
        targetAdapter,
        D3D_DRIVER_TYPE_UNKNOWN,
        nullptr,
        0,
        featureLevels,
        2,
        D3D11_SDK_VERSION,
        &device,
        &activeLevel,
        &context);

    if (FAILED(hr)) {
        // Retry with feature level 11_0 only for older drivers.
        hr = D3D11CreateDevice(
            targetAdapter,
            D3D_DRIVER_TYPE_UNKNOWN,
            nullptr,
            0,
            &featureLevels[1],
            1,
            D3D11_SDK_VERSION,
            &device,
            &activeLevel,
            &context);
    }

    for (auto& a : adapters) a.adapter->Release();

    if (FAILED(hr) || !device || !context) {
        std::fprintf(stderr, "Khoi tao Direct3D 11 device that bai (hr=0x%08lX).\n", static_cast<unsigned long>(hr));
        return 2;
    }

    ID3DBlob* csBlob = nullptr;
    ID3DBlob* errBlob = nullptr;
    hr = D3DCompile(
        kComputeShaderHlsl,
        std::strlen(kComputeShaderHlsl),
        "GpuStressCS",
        nullptr,
        nullptr,
        "CSMain",
        "cs_5_0",
        D3DCOMPILE_OPTIMIZATION_LEVEL3,
        0,
        &csBlob,
        &errBlob);

    if (FAILED(hr) || !csBlob) {
        if (errBlob) {
            std::fprintf(stderr, "Loi bien dich shader: %s\n", static_cast<const char*>(errBlob->GetBufferPointer()));
            errBlob->Release();
        }
        context->Release();
        device->Release();
        return 3;
    }
    if (errBlob) errBlob->Release();

    ID3D11ComputeShader* computeShader = nullptr;
    hr = device->CreateComputeShader(csBlob->GetBufferPointer(), csBlob->GetBufferSize(), nullptr, &computeShader);
    csBlob->Release();
    if (FAILED(hr) || !computeShader) {
        context->Release();
        device->Release();
        return 4;
    }

    // Allocate two VRAM structured buffers totaling ~40% of dedicated VRAM (clamped 64MB..768MB).
    uint64_t dedicatedBytes = static_cast<uint64_t>(targetDesc.DedicatedVideoMemory);
    uint64_t perBufferBytes = std::clamp<uint64_t>(dedicatedBytes / 5ULL, 32ULL * 1024ULL * 1024ULL, 384ULL * 1024ULL * 1024ULL);
    uint32_t elementCount = static_cast<uint32_t>(perBufferBytes / 16ULL);
    elementCount = (elementCount / 256U) * 256U;
    if (elementCount < 256U) elementCount = 65536U;

    auto createVramBuffer = [&](ID3D11Buffer** outBuf, ID3D11UnorderedAccessView** outUav) -> bool {
        D3D11_BUFFER_DESC bd{};
        bd.ByteWidth = elementCount * 16U;
        bd.Usage = D3D11_USAGE_DEFAULT;
        bd.BindFlags = D3D11_BIND_UNORDERED_ACCESS | D3D11_BIND_SHADER_RESOURCE;
        bd.MiscFlags = D3D11_RESOURCE_MISC_BUFFER_STRUCTURED;
        bd.StructureByteStride = 16;

        std::vector<float> seedData(static_cast<size_t>(elementCount) * 4U, 0.25f);
        D3D11_SUBRESOURCE_DATA initData{};
        initData.pSysMem = seedData.data();

        if (FAILED(device->CreateBuffer(&bd, &initData, outBuf))) {
            return false;
        }
        D3D11_UNORDERED_ACCESS_VIEW_DESC uavDesc{};
        uavDesc.ViewDimension = D3D11_UAV_DIMENSION_BUFFER;
        uavDesc.Format = DXGI_FORMAT_UNKNOWN;
        uavDesc.Buffer.FirstElement = 0;
        uavDesc.Buffer.NumElements = elementCount;
        if (FAILED(device->CreateUnorderedAccessView(*outBuf, &uavDesc, outUav))) {
            (*outBuf)->Release();
            *outBuf = nullptr;
            return false;
        }
        return true;
    };

    ID3D11Buffer* bufA = nullptr;
    ID3D11Buffer* bufB = nullptr;
    ID3D11UnorderedAccessView* uavA = nullptr;
    ID3D11UnorderedAccessView* uavB = nullptr;

    // Retry with smaller 64MB buffer if large VRAM allocation fails under tight memory.
    if (!createVramBuffer(&bufA, &uavA) || !createVramBuffer(&bufB, &uavB)) {
        if (uavA) { uavA->Release(); uavA = nullptr; }
        if (bufA) { bufA->Release(); bufA = nullptr; }
        if (uavB) { uavB->Release(); uavB = nullptr; }
        if (bufB) { bufB->Release(); bufB = nullptr; }
        elementCount = 2 * 1024 * 1024; // 32MB per buffer
        if (!createVramBuffer(&bufA, &uavA) || !createVramBuffer(&bufB, &uavB)) {
            computeShader->Release();
            context->Release();
            device->Release();
            return 5;
        }
    }

    D3D11_BUFFER_DESC cbDesc{};
    cbDesc.ByteWidth = sizeof(ShaderParams);
    cbDesc.Usage = D3D11_USAGE_DYNAMIC;
    cbDesc.BindFlags = D3D11_BIND_CONSTANT_BUFFER;
    cbDesc.CPUAccessFlags = D3D11_CPU_ACCESS_WRITE;
    ID3D11Buffer* constBuf = nullptr;
    device->CreateBuffer(&cbDesc, nullptr, &constBuf);

    std::printf("{\"status\":\"STARTED\",\"adapter\":\"%s\",\"vramAllocatedMb\":%llu}\n",
        EscapeJson(WideToUtf8(targetDesc.Description)).c_str(),
        static_cast<unsigned long long>((static_cast<uint64_t>(elementCount) * 32ULL) / (1024ULL * 1024ULL)));
    std::fflush(stdout);

    ULONGLONG startMs = GetTickCount64();
    ULONGLONG endMs = startMs + static_cast<ULONGLONG>(durationSec) * 1000ULL;
    uint32_t seed = 1;
    UINT groups = std::min<UINT>(65535U, (elementCount + 255U) / 256U);

    ID3D11UnorderedAccessView* uavs[2] = { uavA, uavB };
    context->CSSetShader(computeShader, nullptr, 0);
    context->CSSetUnorderedAccessViews(0, 2, uavs, nullptr);
    context->CSSetConstantBuffers(0, 1, &constBuf);

    while (GetTickCount64() < endMs) {
        if (ShouldStopFromStdin()) {
            break;
        }

        D3D11_MAPPED_SUBRESOURCE mapped{};
        if (constBuf && SUCCEEDED(context->Map(constBuf, 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
            auto* params = static_cast<ShaderParams*>(mapped.pData);
            params->elementCount = elementCount;
            params->seed = seed++;
            params->pad0 = 0;
            params->pad1 = 0;
            context->Unmap(constBuf, 0);
        }

        context->Dispatch(groups, 1, 1);
        context->Flush();
    }

    if (constBuf) constBuf->Release();
    uavA->Release();
    uavB->Release();
    bufA->Release();
    bufB->Release();
    computeShader->Release();
    context->Release();
    device->Release();

    std::printf("{\"status\":\"STOPPED\"}\n");
    std::fflush(stdout);
    return 0;
}
