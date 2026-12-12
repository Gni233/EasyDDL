use easyddl_work::media::filename as suggested_name;
use std::{
    ffi::OsString,
    fmt, fs, io,
    os::windows::ffi::OsStringExt,
    path::{Path, PathBuf},
    ptr,
};
use windows::{
    core::{w, Result as WinResult, HSTRING},
    Win32::{
        Foundation::{ERROR_CANCELLED, E_INVALIDARG, E_OUTOFMEMORY, HWND, RPC_E_CHANGED_MODE},
        Graphics::Imaging::{
            CLSID_WICImagingFactory, GUID_WICPixelFormat32bppPBGRA, IWICBitmapSource,
            IWICImagingFactory, WICBitmapDitherTypeNone, WICBitmapInterpolationModeFant,
            WICBitmapPaletteTypeCustom, WICDecodeMetadataCacheOnDemand,
        },
        System::Com::{
            CoCreateInstance, CoInitializeEx, CoTaskMemFree, CoUninitialize, CLSCTX_INPROC_SERVER,
            COINIT_APARTMENTTHREADED, COINIT_MULTITHREADED,
        },
        UI::Shell::{
            FOLDERID_Downloads, FileSaveDialog, IFileSaveDialog, IShellItem, SHCreateMemStream,
            SHGetKnownFolderItem, FOS_DONTADDTORECENT, FOS_FORCEFILESYSTEM, FOS_NOCHANGEDIR,
            FOS_NODEREFERENCELINKS, FOS_NOREADONLYRETURN, FOS_NOTESTFILECREATE, FOS_PATHMUSTEXIST,
            KF_FLAG_DEFAULT, SIGDN_FILESYSPATH,
        },
    },
};

use crate::IMAGE_LIMIT;

const SOURCE_SIDE: u32 = 16_000;
const THUMBNAIL_SIDE: u32 = 1_250;

struct Apartment;

impl Apartment {
    fn enter(sta: bool) -> WinResult<Option<Self>> {
        let mode = if sta {
            COINIT_APARTMENTTHREADED
        } else {
            COINIT_MULTITHREADED
        };
        // SAFETY: paired on this thread with Drop on both S_OK and S_FALSE.
        let status = unsafe { CoInitializeEx(None, mode) };
        if !sta && status == RPC_E_CHANGED_MODE {
            // An existing STA also supports WIC. We don't own this initialization.
            return Ok(None);
        }
        status.ok()?;
        Ok(Some(Self))
    }
}

impl Drop for Apartment {
    fn drop(&mut self) {
        unsafe { CoUninitialize() };
    }
}

/// First frame in tightly packed, top-down, premultiplied BGRA8 for Direct2D.
pub struct Thumbnail {
    pub width: u32,
    pub height: u32,
    pub bgra: Vec<u8>,
}

impl fmt::Debug for Thumbnail {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Thumbnail")
            .field("width", &self.width)
            .field("height", &self.height)
            .finish_non_exhaustive()
    }
}

/// Decode a course image on an STA or worker thread. Bounds are checked before
/// asking WIC for any pixel data. WIC scales directly from the decoder.
pub fn decode_image(bytes: &[u8]) -> Result<Thumbnail, String> {
    if bytes.is_empty() || bytes.len() as u64 > IMAGE_LIMIT {
        return Err("图片为空或超过 12 MB。".into());
    }
    decode(bytes).map_err(|_| "暂时无法显示这张图片。".into())
}

fn dimensions(width: u32, height: u32) -> Option<(u32, u32)> {
    if width == 0 || height == 0 || width.max(height) > SOURCE_SIDE {
        return None;
    }
    let longest = width.max(height).max(THUMBNAIL_SIDE);
    let fit = |side: u32| ((side * THUMBNAIL_SIDE + longest / 2) / longest).max(1);
    Some((fit(width), fit(height)))
}

fn decode(bytes: &[u8]) -> WinResult<Thumbnail> {
    let _apartment = Apartment::enter(false)?;
    // SAFETY: all COM interfaces are thread-local and dropped before the
    // apartment. SHCreateMemStream owns a copy of the bounded input.
    unsafe {
        let factory: IWICImagingFactory =
            CoCreateInstance(&CLSID_WICImagingFactory, None, CLSCTX_INPROC_SERVER)?;
        let stream = SHCreateMemStream(Some(bytes)).ok_or(E_OUTOFMEMORY)?;
        let decoder = factory.CreateDecoderFromStream(
            &stream,
            ptr::null(),
            WICDecodeMetadataCacheOnDemand,
        )?;
        let frame = decoder.GetFrame(0)?;
        let (mut w, mut h) = (0, 0);
        frame.GetSize(&mut w, &mut h)?;
        let (width, height) = dimensions(w, h).ok_or(E_INVALIDARG)?;
        let scaler;
        let source: &IWICBitmapSource = if (width, height) == (w, h) {
            &frame
        } else {
            scaler = factory.CreateBitmapScaler()?;
            scaler.Initialize(&frame, width, height, WICBitmapInterpolationModeFant)?;
            &scaler
        };
        let converter = factory.CreateFormatConverter()?;
        converter.Initialize(
            source,
            &GUID_WICPixelFormat32bppPBGRA,
            WICBitmapDitherTypeNone,
            None,
            0.0,
            WICBitmapPaletteTypeCustom,
        )?;
        let stride = width * 4;
        let mut bgra = vec![0; (stride * height) as usize];
        converter.CopyPixels(ptr::null(), stride, &mut bgra)?;
        Ok(Thumbnail {
            width,
            height,
            bgra,
        })
    }
}

/// Show the native Save As dialog on the UI thread. A canceled dialog returns
/// Ok(None). The caller must still use a no-replace move after the transfer.
pub fn save_as(parent: isize, suggested: &str) -> Result<Option<PathBuf>, String> {
    selected(select_path(parent, &suggested_name(suggested)))
}

fn selected(selection: WinResult<PathBuf>) -> Result<Option<PathBuf>, String> {
    match selection {
        Ok(path) if is_new_file(&path) => Ok(Some(path)),
        Ok(_) => Err("已有同名文件或无法保存，请选择其他文件名。".into()),
        Err(error) if error.code() == ERROR_CANCELLED.to_hresult() => Ok(None),
        Err(_) => Err("暂时无法选择保存位置。".into()),
    }
}

pub(super) fn is_new_file(path: &Path) -> bool {
    path.is_absolute()
        && path
            .file_name()
            .is_some_and(|name| !name.to_string_lossy().contains(':'))
        && path.parent().is_some_and(Path::is_dir)
        && matches!(fs::symlink_metadata(path), Err(e) if e.kind() == io::ErrorKind::NotFound)
}

fn select_path(parent: isize, suggested: &str) -> WinResult<PathBuf> {
    let _apartment = Apartment::enter(true)?;
    let owner = (parent != 0).then_some(HWND(parent as _));
    // SAFETY: the dialog and its owner stay on the calling STA. The shell
    // allocates the returned string with the task allocator.
    unsafe {
        let dialog: IFileSaveDialog =
            CoCreateInstance(&FileSaveDialog, None, CLSCTX_INPROC_SERVER)?;
        dialog.SetOptions(
            FOS_FORCEFILESYSTEM
                | FOS_PATHMUSTEXIST
                | FOS_NOCHANGEDIR
                | FOS_NODEREFERENCELINKS
                | FOS_NOREADONLYRETURN
                | FOS_DONTADDTORECENT
                | FOS_NOTESTFILECREATE,
        )?;
        dialog.SetTitle(w!("保存作业附件"))?;
        if let Ok(folder) =
            SHGetKnownFolderItem::<IShellItem>(&FOLDERID_Downloads, KF_FLAG_DEFAULT, None)
        {
            let _ = dialog.SetFolder(&folder);
        }
        dialog.SetFileName(&HSTRING::from(suggested))?;
        dialog.Show(owner)?;
        let raw = dialog.GetResult()?.GetDisplayName(SIGDN_FILESYSPATH)?;
        if raw.is_null() {
            return Err(E_INVALIDARG.into());
        }
        let path = PathBuf::from(OsString::from_wide(raw.as_wide()));
        CoTaskMemFree(Some(raw.0.cast()));
        Ok(path)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filename_is_only_a_safe_windows_leaf() {
        assert_eq!(suggested_name("  复习题 1.pdf. "), "复习题 1.pdf");
        assert_eq!(suggested_name(".."), "attachment");
        assert_eq!(suggested_name(r#"C:\a/b?.pdf"#), "C__a_b_.pdf");
        assert_eq!(suggested_name("AUX.mp4"), "_AUX.mp4");
        assert_eq!(suggested_name("com3 "), "_com3");
        assert_eq!(suggested_name("Lpt¹ .txt"), "_Lpt¹ .txt");
        assert_eq!(suggested_name("CONOUT$.txt"), "_CONOUT$.txt");
        assert_eq!(suggested_name("abc\u{202e}gnp.exe"), "abc_gnp.exe");
        assert_eq!(suggested_name(&"📖".repeat(91)), "📖".repeat(90));
        assert_eq!(
            suggested_name(&format!("Nul.{}", "x".repeat(200))).len(),
            180
        );
    }

    #[test]
    fn dialog_cancel_is_silent_but_invalid_destinations_fail() {
        assert_eq!(selected(Err(ERROR_CANCELLED.to_hresult().into())), Ok(None));
        assert!(selected(Err(E_INVALIDARG.into())).is_err());
        assert!(selected(Ok(PathBuf::from("relative"))).is_err());
        assert!(selected(Ok(PathBuf::from(r"C:\sample\name.txt:stream"))).is_err());
    }

    #[test]
    fn dimensions_use_bounded_aspect_ratio() {
        assert_eq!(dimensions(0, 16), None);
        assert_eq!(dimensions(16, 0), None);
        assert_eq!(dimensions(8000, 16001), None);
        assert_eq!(dimensions(u32::MAX, 3), None);
        assert_eq!(dimensions(8000, 16000), Some((625, 1250)));
        assert_eq!(dimensions(16000, 1), Some((1250, 1)));
        assert_eq!(dimensions(36, 90), Some((36, 90)));
    }

    #[test]
    fn wic_returns_premultiplied_bgra_on_sta_and_worker() {
        // Synthetic 1x1 half-transparent red PNG.
        const PNG: &[u8] = &[
            137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1,
            8, 6, 0, 0, 0, 31, 21, 196, 137, 0, 0, 0, 16, 73, 68, 65, 84, 120, 1, 1, 5, 0, 250,
            255, 0, 255, 0, 0, 128, 4, 129, 1, 128, 25, 47, 133, 176, 0, 0, 0, 0, 73, 69, 78, 68,
            174, 66, 96, 130,
        ];
        let verify = || {
            let image = decode_image(PNG).unwrap();
            assert_eq!((image.width, image.height), (1, 1));
            assert_eq!(image.bgra, [0, 0, 128, 128]);
            assert!(!format!("{image:?}").contains("bgra"));
        };
        verify();
        let _sta = Apartment::enter(true).unwrap();
        verify();
        assert!(decode_image(&[]).is_err());
        assert!(decode_image(b"broken").is_err());
        assert!(decode_image(&PNG[..40]).is_err());
    }

    #[test]
    fn wic_scales_the_first_frame_and_checks_original_dimensions() {
        // A synthetic opaque 24bpp BMP, with scanlines padded to four bytes.
        fn bitmap(width: u32) -> Vec<u8> {
            let stride = (width * 3).next_multiple_of(4);
            let size = 54 + stride * 2;
            let mut data = vec![0u8; size as usize];
            data[..2].copy_from_slice(b"BM");
            data[2..6].copy_from_slice(&size.to_le_bytes());
            data[10] = 54;
            data[14] = 40;
            data[18..22].copy_from_slice(&width.to_le_bytes());
            data[22] = 2;
            data[26] = 1;
            data[28] = 24;
            data[54..].fill(255);
            data
        }
        let thumbnail = decode_image(&bitmap(2500)).unwrap();
        assert_eq!((thumbnail.width, thumbnail.height), (1250, 1));
        assert_eq!(thumbnail.bgra, vec![255; 5000]);
        assert!(decode_image(&bitmap(16_001)).is_err());
        assert!(decode_image(&vec![0; IMAGE_LIMIT as usize + 1]).is_err());
    }
}
