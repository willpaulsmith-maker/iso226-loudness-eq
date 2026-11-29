// Minimal stand-in for the Windows SDK header, used ONLY for mingw builds (layouts/IIDs verified
// against Microsoft's API metadata). MSVC builds use the real SDK header instead.
#pragma once
#include <windows.h>
#include <unknwn.h>
#include <mmreg.h>
typedef LONGLONG HNSTIME;
typedef enum { BUFFER_INVALID=0, BUFFER_VALID=1, BUFFER_SILENT=2 } APO_BUFFER_FLAGS;
typedef enum { APO_FLAG_NONE=0, APO_FLAG_INPLACE=1, APO_FLAG_SAMPLESPERFRAME_MUST_MATCH=2,
  APO_FLAG_FRAMESPERSECOND_MUST_MATCH=4, APO_FLAG_BITSPERSAMPLE_MUST_MATCH=8 } APO_FLAG;
#define APOERR_FORMAT_NOT_SUPPORTED ((HRESULT)0x887D0003L)
typedef struct { UINT_PTR pBuffer; UINT32 u32ValidFrameCount; APO_BUFFER_FLAGS u32BufferFlags; UINT32 u32Signature; } APO_CONNECTION_PROPERTY;
typedef struct { GUID guidFormatType; DWORD dwSamplesPerFrame; DWORD dwBytesPerSampleContainer; DWORD dwValidBitsPerSample; FLOAT fFramesPerSecond; DWORD dwChannelMask; } UNCOMPRESSEDAUDIOFORMAT;
struct IAudioMediaType : public IUnknown {
  virtual HRESULT STDMETHODCALLTYPE IsCompressedFormat(WINBOOL*) = 0;
  virtual HRESULT STDMETHODCALLTYPE IsEqual(IAudioMediaType*, DWORD*) = 0;
  virtual const WAVEFORMATEX* STDMETHODCALLTYPE GetAudioFormat() = 0;
  virtual HRESULT STDMETHODCALLTYPE GetUncompressedAudioFormat(UNCOMPRESSEDAUDIOFORMAT*) = 0;
};
typedef enum { APO_CONNECTION_BUFFER_TYPE_ALLOCATED=0, APO_CONNECTION_BUFFER_TYPE_EXTERNAL=1, APO_CONNECTION_BUFFER_TYPE_DEPENDANT=2 } APO_CONNECTION_BUFFER_TYPE;
typedef struct { APO_CONNECTION_BUFFER_TYPE Type; UINT_PTR pBuffer; UINT32 u32MaxFrameCount; IAudioMediaType* pFormat; UINT32 u32Signature; } APO_CONNECTION_DESCRIPTOR;
typedef struct { CLSID clsid; APO_FLAG Flags; WCHAR szFriendlyName[256]; WCHAR szCopyrightInfo[256];
  UINT32 u32MajorVersion, u32MinorVersion, u32MinInputConnections, u32MaxInputConnections,
  u32MinOutputConnections, u32MaxOutputConnections, u32MaxInstances, u32NumAPOInterfaces; IID iidAPOInterfaceList[1]; } APO_REG_PROPERTIES;
struct IAudioProcessingObject : public IUnknown {
  virtual HRESULT STDMETHODCALLTYPE Reset() = 0;
  virtual HRESULT STDMETHODCALLTYPE GetLatency(HNSTIME*) = 0;
  virtual HRESULT STDMETHODCALLTYPE GetRegistrationProperties(APO_REG_PROPERTIES**) = 0;
  virtual HRESULT STDMETHODCALLTYPE Initialize(UINT32, BYTE*) = 0;
  virtual HRESULT STDMETHODCALLTYPE IsInputFormatSupported(IAudioMediaType*, IAudioMediaType*, IAudioMediaType**) = 0;
  virtual HRESULT STDMETHODCALLTYPE IsOutputFormatSupported(IAudioMediaType*, IAudioMediaType*, IAudioMediaType**) = 0;
  virtual HRESULT STDMETHODCALLTYPE GetInputChannelCount(UINT32*) = 0;
};
struct IAudioProcessingObjectRT : public IUnknown {
  virtual void STDMETHODCALLTYPE APOProcess(UINT32, APO_CONNECTION_PROPERTY**, UINT32, APO_CONNECTION_PROPERTY**) = 0;
  virtual UINT32 STDMETHODCALLTYPE CalcInputFrames(UINT32) = 0;
  virtual UINT32 STDMETHODCALLTYPE CalcOutputFrames(UINT32) = 0;
};
struct IAudioProcessingObjectConfiguration : public IUnknown {
  virtual HRESULT STDMETHODCALLTYPE LockForProcess(UINT32, APO_CONNECTION_DESCRIPTOR**, UINT32, APO_CONNECTION_DESCRIPTOR**) = 0;
  virtual HRESULT STDMETHODCALLTYPE UnlockForProcess() = 0;
};
struct IAudioSystemEffects : public IUnknown {};
__CRT_UUID_DECL(IAudioProcessingObject, 0xFD7F2B29,0x24D0,0x4b5c,0xB1,0x77,0x59,0x2C,0x39,0xF9,0xCA,0x10)
__CRT_UUID_DECL(IAudioProcessingObjectRT, 0x9E1D6A6D,0xDDBC,0x4E95,0xA4,0xC7,0xAD,0x64,0xBA,0x37,0x84,0x6C)
__CRT_UUID_DECL(IAudioProcessingObjectConfiguration, 0x0E5ED805,0xABA6,0x49c3,0x8F,0x9A,0x2B,0x8C,0x88,0x9C,0x4F,0xA8)
__CRT_UUID_DECL(IAudioSystemEffects, 0x5FA00F27,0xADD6,0x499a,0x8A,0x9D,0x6B,0x98,0x52,0x1F,0xA7,0x5B)
