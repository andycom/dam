// DAM · 原生缩略图服务（WIC + Media Foundation）
//
// 由 Tauri 壳启动并监听 127.0.0.1:8662-8671 中第一个空闲端口，
// 拉起 Java 后端时通过 --dam.thumb-port=<port> 告知端口；Java 端
// ThumbService 优先调用本服务，失败自动回退内置解码，本服务崩溃不影响主程序。
//
// 端点（极简 HTTP/1.1，仅本机）：
//   GET  /ping                                    → 200 "pong"
//   POST /thumb?p=<percent-encoded>&t=img|vid     → 200 image/jpeg
//
// 图片：WIC 解码（系统装了 HEIC/RAW 等 codec 即可读）→ BitmapScaler 480 → JPEG
// 视频：Media Foundation SourceReader（硬件解码）抽首帧 RGB32 → WIC 缩放 → JPEG

use std::io::{Read, Write};
use std::net::TcpListener;

use windows::core::{Interface, HSTRING};
use windows::Win32::Foundation::{GENERIC_READ, HGLOBAL};
use windows::Win32::Graphics::Imaging::{
    CLSID_WICImagingFactory, GUID_ContainerFormatJpeg, GUID_WICPixelFormat24bppBGR,
    GUID_WICPixelFormat32bppBGR, IWICBitmap, IWICBitmapFrameDecode, IWICBitmapSource,
    IWICImagingFactory, WICBitmapDitherTypeNone, WICBitmapEncoderNoCache,
    WICBitmapInterpolationModeFant, WICBitmapPaletteTypeCustom, WICDecodeMetadataCacheOnDemand,
};
use windows::Win32::Media::MediaFoundation::*;
use windows::Win32::System::Com::{
    CoCreateInstance, CoInitializeEx, CoUninitialize, CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED,
};
use windows::Win32::System::Com::StructuredStorage::{CreateStreamOnHGlobal, GetHGlobalFromStream};
use windows::Win32::System::Memory::{GlobalLock, GlobalSize, GlobalUnlock};

/// 缩略图最长边
const MAX_EDGE: u32 = 480;

/// 启动缩略图服务并返回监听端口；无可用端口返回 None（Java 侧回退内置解码）
pub fn start() -> Option<u16> {
    for p in 8662..=8671 {
        if let Ok(listener) = TcpListener::bind(("127.0.0.1", p)) {
            // bind 成功端口即被占用，无竞态；accept 放到工作线程
            std::thread::spawn(move || serve(listener));
            return Some(p);
        }
    }
    None
}

fn serve(listener: TcpListener) {
    for stream in listener.incoming() {
        if let Ok(s) = stream {
            std::thread::spawn(move || {
                let _ = handle_connection(s);
            });
        }
    }
}

// ---------------- 极简 HTTP ----------------

fn handle_connection(mut stream: std::net::TcpStream) -> std::io::Result<()> {
    let mut buf: Vec<u8> = Vec::with_capacity(8192);
    let mut tmp = [0u8; 8192];
    loop {
        let n = stream.read(&mut tmp)?;
        if n == 0 {
            return Ok(());
        }
        buf.extend_from_slice(&tmp[..n]);
        if let Some(pos) = find_sub(&buf, b"\r\n\r\n") {
            let head = String::from_utf8_lossy(&buf[..pos]).into_owned();
            // 读完 body（Java 端 POST 无 body，Content-Length: 0）
            let content_len = head
                .lines()
                .skip(1)
                .find_map(|l| {
                    let (k, v) = l.split_once(':')?;
                    if k.trim().eq_ignore_ascii_case("content-length") {
                        v.trim().parse::<usize>().ok()
                    } else {
                        None
                    }
                })
                .unwrap_or(0);
            while buf.len() < pos + 4 + content_len {
                let n = stream.read(&mut tmp)?;
                if n == 0 {
                    break;
                }
                buf.extend_from_slice(&tmp[..n]);
            }
            stream
                .set_read_timeout(Some(std::time::Duration::from_secs(60)))
                .ok();
            return dispatch(stream, &head);
        }
        if buf.len() > 64 * 1024 {
            return write_response(stream, 431, "text/plain", b"header too large");
        }
    }
}

fn dispatch(stream: std::net::TcpStream, head: &str) -> std::io::Result<()> {
    let mut lines = head.split("\r\n");
    let first = lines.next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("");
    let target = parts.next().unwrap_or("");
    let (path, query) = target.split_once('?').unwrap_or((target, ""));

    if method == "GET" && path == "/ping" {
        return write_response(stream, 200, "text/plain", b"pong");
    }
    if method == "POST" && path == "/thumb" {
        let mut file: Option<String> = None;
        let mut kind = String::new();
        for kv in query.split('&') {
            if kv.is_empty() {
                continue;
            }
            let (k, v) = kv.split_once('=').unwrap_or((kv, ""));
            match k {
                "p" => file = Some(url_decode(v)),
                "t" => kind = url_decode(v),
                _ => {}
            }
        }
        let Some(file) = file else {
            return write_response(stream, 400, "text/plain", b"missing p");
        };
        let is_video = kind.eq_ignore_ascii_case("vid");
        let result = generate(&file, is_video);
        return match result {
            Ok(jpg) => write_response(stream, 200, "image/jpeg", &jpg),
            Err(e) => write_response(
                stream,
                500,
                "text/plain; charset=utf-8",
                e.to_string().as_bytes(),
            ),
        };
    }
    write_response(stream, 404, "text/plain", b"not found")
}

fn write_response(
    stream: std::net::TcpStream,
    code: u32,
    ctype: &str,
    body: &[u8],
) -> std::io::Result<()> {
    let reason = match code {
        200 => "OK",
        400 => "Bad Request",
        404 => "Not Found",
        500 => "Internal Server Error",
        _ => "Error",
    };
    let head = format!(
        "HTTP/1.1 {} {}\r\nContent-Type: {}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        code, reason, ctype, body.len()
    );
    let mut s = stream;
    s.write_all(head.as_bytes())?;
    s.write_all(body)?;
    s.flush()
}

fn find_sub(hay: &[u8], needle: &[u8]) -> Option<usize> {
    if needle.is_empty() || hay.len() < needle.len() {
        return None;
    }
    hay.windows(needle.len()).position(|w| w == needle)
}

/// percent-decode，含 '+' → 空格（对齐 Java URLEncoder 语义）
fn url_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let hex = |c: u8| -> Option<u8> {
        match c {
            b'0'..=b'9' => Some(c - b'0'),
            b'a'..=b'f' => Some(c - b'a' + 10),
            b'A'..=b'F' => Some(c - b'A' + 10),
            _ => None,
        }
    };
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b'%' if i + 2 < bytes.len() => match (hex(bytes[i + 1]), hex(bytes[i + 2])) {
                (Some(h), Some(l)) => {
                    out.push(h << 4 | l);
                    i += 3;
                }
                _ => {
                    out.push(b'%');
                    i += 1;
                }
            },
            c => {
                out.push(c);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

// ---------------- 生成入口（初始化 COM / MF） ----------------

fn generate(path: &str, is_video: bool) -> Result<Vec<u8>, String> {
    unsafe {
        if CoInitializeEx(None, COINIT_MULTITHREADED).is_err() {
            return Err("COM 初始化失败".into());
        }
        let r = (|| -> Result<Vec<u8>, String> {
            // Media Foundation 启动/关闭配对（视频需要；对图片无副作用，仅引用计数）
            MFStartup(MF_VERSION, MFSTARTUP_LITE).map_err(|e| format!("MF 初始化失败: {e}"))?;
            let result = if is_video {
                video_thumb_impl(path)
            } else {
                image_thumb_impl(path)
            };
            let _ = MFShutdown();
            result
        })();
        CoUninitialize();
        r
    }
}

// ---------------- 图片：WIC ----------------

unsafe fn image_thumb_impl(path: &str) -> Result<Vec<u8>, String> {
    let factory: IWICImagingFactory =
        CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER)
            .map_err(|e| format!("WIC 初始化失败: {e}"))?;
    let file = HSTRING::from(path);
    let decoder = factory
        .CreateDecoderFromFilename(&file, None, GENERIC_READ, WICDecodeMetadataCacheOnDemand)
        .map_err(|e| format!("无法解码（格式不支持或文件损坏）: {e}"))?;
    let frame: IWICBitmapFrameDecode = decoder
        .GetFrame(0)
        .map_err(|e| format!("读取帧失败: {e}"))?;
    scale_encode_jpeg(&factory, &frame)
}

// ---------------- 视频：Media Foundation ----------------

unsafe fn video_thumb_impl(path: &str) -> Result<Vec<u8>, String> {
    let factory: IWICImagingFactory =
        CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER)
            .map_err(|e| format!("WIC 初始化失败: {e}"))?;

    // 启用视频处理：解码输出自动转 RGB32（含硬件解码路径）
    let mut attrs_opt: Option<IMFAttributes> = None;
    MFCreateAttributes(&mut attrs_opt, 1).map_err(|e| format!("创建属性失败: {e}"))?;
    let attrs = attrs_opt.ok_or("属性为空")?;
    attrs
        .SetUINT32(&MF_SOURCE_READER_ENABLE_VIDEO_PROCESSING, 1)
        .map_err(|e| format!("启用视频处理失败: {e}"))?;

    let url = HSTRING::from(path);
    let reader = MFCreateSourceReaderFromURL(&url, &attrs)
        .map_err(|e| format!("打开视频失败（编码不受支持）: {e}"))?;

    let first_video = MF_SOURCE_READER_FIRST_VIDEO_STREAM.0 as u32;
    let mt = MFCreateMediaType().map_err(|e| format!("{e}"))?;
    mt.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)
        .map_err(|e| format!("{e}"))?;
    mt.SetGUID(&MF_MT_SUBTYPE, &MFVideoFormat_RGB32)
        .map_err(|e| format!("{e}"))?;
    reader
        .SetCurrentMediaType(first_video, None, &mt)
        .map_err(|e| format!("媒体类型不支持: {e}"))?;

    // 读第一个非空帧（最多 30 次重试，跳过边界/空 sample）
    let mut sample: Option<IMFSample> = None;
    let mut flags: u32 = 0;
    for _ in 0..30 {
        sample = None;
        reader
            .ReadSample(first_video, 0, None, Some(&mut flags), None, Some(&mut sample))
            .map_err(|e| format!("读取帧失败: {e}"))?;
        if let Some(s) = &sample {
            if s.GetTotalLength().unwrap_or(0) > 0 {
                break;
            }
        }
        if flags & (MF_SOURCE_READERF_ENDOFSTREAM.0 as u32) != 0 {
            break;
        }
    }
    let Some(sample) = sample else {
        return Err("视频未读到任何帧".into());
    };

    let buffer = sample
        .ConvertToContiguousBuffer()
        .map_err(|e| format!("取帧缓冲失败: {e}"))?;
    // 连续缓冲（1D）不暴露 IMF2DBuffer，直接 Lock 取数据：
    // MF 视频处理器输出的 RGB32 为 top-down BGRX，行末可能有 padding（按 len/h 推行距）。
    let mut data: *mut u8 = std::ptr::null_mut();
    let mut len: u32 = 0;
    buffer
        .Lock(&mut data, None, Some(&mut len))
        .map_err(|e| format!("锁定缓冲失败: {e}"))?;
    if data.is_null() || len == 0 {
        let _ = buffer.Unlock();
        return Err("空帧数据".into());
    }

    let result = (|| -> Result<Vec<u8>, String> {
        // 当前实际输出类型的帧尺寸
        let cur = reader
            .GetCurrentMediaType(first_video)
            .map_err(|e| format!("{e}"))?;
        let packed_size = cur.GetUINT64(&MF_MT_FRAME_SIZE).map_err(|e| format!("{e}"))?;
        let (w, h) = ((packed_size >> 32) as u32, (packed_size & 0xFFFF_FFFF) as u32);
        if w == 0 || h == 0 {
            return Err("空帧".into());
        }
        let row = w as usize * 4; // RGB32 每行字节数
        let stride = len as usize / h as usize;
        if stride < row || stride * h as usize > len as usize {
            return Err(format!("帧数据不完整 ({len}B, {w}x{h})"));
        }

        // 行拷贝为紧凑 top-down RGBA→BGRX 缓区（stride 含 padding 时逐行拷贝）
        let mut contiguous = Vec::with_capacity(row * h as usize);
        let base = data as *const u8;
        for y in 0..h as usize {
            let r = base.offset(y as isize * stride as isize);
            contiguous.extend_from_slice(std::slice::from_raw_parts(r, row));
        }

        // RGB32（BGRX）→ WIC 位图 → 统一缩放编码
        let bitmap: IWICBitmap = factory
            .CreateBitmapFromMemory(w, h, &GUID_WICPixelFormat32bppBGR, row as u32, &contiguous)
            .map_err(|e| format!("位图创建失败: {e}"))?;
        let source: IWICBitmapSource = bitmap.cast().map_err(|e| format!("{e}"))?;
        scale_encode_jpeg(&factory, &source)
    })();

    let _ = buffer.Unlock();
    result
}

// ---------------- 公共：缩放 + JPEG 编码 ----------------

/// 任意 WIC 位图源 → 最长边 480（不放大）的 24bppBGR JPEG
unsafe fn scale_encode_jpeg(
    factory: &IWICImagingFactory,
    source: &IWICBitmapSource,
) -> Result<Vec<u8>, String> {
    let mut w = 0u32;
    let mut h = 0u32;
    source
        .GetSize(&mut w, &mut h)
        .map_err(|e| format!("读取尺寸失败: {e}"))?;
    if w == 0 || h == 0 {
        return Err("空尺寸".into());
    }
    let (tw, th) = target_size(w, h);

    let scaler = factory
        .CreateBitmapScaler()
        .map_err(|e| format!("创建缩放器失败: {e}"))?;
    scaler
        .Initialize(source, tw, th, WICBitmapInterpolationModeFant)
        .map_err(|e| format!("缩放失败: {e}"))?;

    let conv = factory
        .CreateFormatConverter()
        .map_err(|e| format!("创建转换器失败: {e}"))?;
    conv.Initialize(
        &scaler,
        &GUID_WICPixelFormat24bppBGR,
        WICBitmapDitherTypeNone,
        None,
        0.0,
        WICBitmapPaletteTypeCustom,
    )
    .map_err(|e| format!("像素格式转换失败: {e}"))?;

    let stride = tw as usize * 3;
    let mut px = vec![0u8; stride * th as usize];
    conv.CopyPixels(std::ptr::null(), stride as u32, &mut px)
        .map_err(|e| format!("像素读取失败: {e}"))?;

    encode_jpeg(factory, tw, th, stride as u32, &px)
}

/// 最长边压到 MAX_EDGE，保持宽高比，不放大
fn target_size(w: u32, h: u32) -> (u32, u32) {
    let longest = w.max(h);
    let scale = if longest <= MAX_EDGE || longest == 0 {
        1.0
    } else {
        MAX_EDGE as f64 / longest as f64
    };
    let tw = ((w as f64) * scale).round().max(1.0) as u32;
    let th = ((h as f64) * scale).round().max(1.0) as u32;
    (tw, th)
}

/// 24bppBGR 像素 → JPEG（内存流输出，无需临时文件）
unsafe fn encode_jpeg(
    factory: &IWICImagingFactory,
    w: u32,
    h: u32,
    stride: u32,
    px: &[u8],
) -> Result<Vec<u8>, String> {
    // deleteOnRelease=true：流释放时自动回收内存
    let stream: windows::Win32::System::Com::IStream =
        CreateStreamOnHGlobal(HGLOBAL(std::ptr::null_mut()), true)
            .map_err(|e| format!("创建内存流失败: {e}"))?;
    let encoder = factory
        .CreateEncoder(&GUID_ContainerFormatJpeg, std::ptr::null())
        .map_err(|e| format!("创建 JPEG 编码器失败: {e}"))?;
    encoder
        .Initialize(&stream, WICBitmapEncoderNoCache)
        .map_err(|e| format!("编码器初始化失败: {e}"))?;

    use windows::Win32::Graphics::Imaging::IWICBitmapFrameEncode;
    let mut frame_opt: Option<IWICBitmapFrameEncode> = None;
    encoder
        .CreateNewFrame(&mut frame_opt, std::ptr::null_mut())
        .map_err(|e| format!("创建编码帧失败: {e}"))?;
    let frame = frame_opt.ok_or("编码帧为空")?;
    frame
        .Initialize(None)
        .map_err(|e| format!("帧初始化失败: {e}"))?;
    frame.SetSize(w, h).map_err(|e| format!("设置尺寸失败: {e}"))?;
    // 必须显式声明像素格式，否则 WritePixels 报 WINCODEC_ERR_NOTINITIALIZED
    let mut fmt = GUID_WICPixelFormat24bppBGR;
    frame
        .SetPixelFormat(&mut fmt)
        .map_err(|e| format!("设置像素格式失败: {e}"))?;
    frame
        .WritePixels(h, stride, px)
        .map_err(|e| format!("写入像素失败: {e}"))?;
    frame.Commit().map_err(|e| format!("提交帧失败: {e}"))?;
    encoder
        .Commit()
        .map_err(|e| format!("提交编码失败: {e}"))?;

    // 从 HGLOBAL 拷出 JPEG 字节
    let hg: HGLOBAL = GetHGlobalFromStream(&stream).map_err(|e| format!("取内存失败: {e}"))?;
    let size = GlobalSize(hg);
    let p = GlobalLock(hg);
    if p.is_null() {
        return Err("锁定内存失败".into());
    }
    let out = std::slice::from_raw_parts(p as *const u8, size).to_vec();
    let _ = GlobalUnlock(hg);
    if out.len() < 4 {
        return Err("编码输出为空".into());
    }
    Ok(out)
}
