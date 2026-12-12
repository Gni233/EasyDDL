use std::{mem::size_of, ptr::null_mut};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::{APPMODEL_ERROR_NO_PACKAGE, ERROR_SUCCESS},
        Graphics::Dwm::{
            DwmSetWindowAttribute, DWMWA_CAPTION_COLOR, DWMWA_COLOR_DEFAULT, DWMWA_TEXT_COLOR,
            DWMWA_USE_IMMERSIVE_DARK_MODE,
        },
        Storage::Packaging::Appx::GetCurrentPackageFullName,
        System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_DWORD},
        UI::{
            Accessibility::{HCF_HIGHCONTRASTON, HIGHCONTRASTW},
            WindowsAndMessaging::{
                GetWindowLongPtrW, SystemParametersInfoW, GWL_STYLE, SPI_GETCLIENTAREAANIMATION,
                SPI_GETHIGHCONTRAST, WS_CAPTION,
            },
        },
    },
};

pub fn has_package() -> bool {
    let mut length = 0;
    unsafe { GetCurrentPackageFullName(&mut length, null_mut()) != APPMODEL_ERROR_NO_PACKAGE }
}

pub(crate) fn query_animations() -> Option<bool> {
    let mut value = 0i32;
    let ok = unsafe {
        SystemParametersInfoW(
            SPI_GETCLIENTAREAANIMATION,
            0,
            (&mut value as *mut i32).cast(),
            0,
        )
    };
    (ok != 0).then_some(value != 0)
}

/// Honor the reduced-motion preference and disable effects on query failure.
pub fn animations_enabled() -> bool {
    query_animations().unwrap_or(false)
}

pub fn system_uses_dark_apps() -> bool {
    let mut light = 1u32;
    let mut size = size_of::<u32>() as u32;
    let result = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w!(r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"),
            w!("AppsUseLightTheme"),
            RRF_RT_REG_DWORD,
            null_mut(),
            (&mut light as *mut u32).cast(),
            &mut size,
        )
    };
    result == ERROR_SUCCESS && size == size_of::<u32>() as u32 && light == 0
}

pub fn high_contrast() -> bool {
    let mut preferences = HIGHCONTRASTW {
        cbSize: size_of::<HIGHCONTRASTW>() as u32,
        ..Default::default()
    };
    let success = unsafe {
        SystemParametersInfoW(
            SPI_GETHIGHCONTRAST,
            preferences.cbSize,
            (&mut preferences as *mut HIGHCONTRASTW).cast(),
            0,
        )
    };
    success != 0 && preferences.dwFlags & HCF_HIGHCONTRASTON != 0
}

fn color_ref(rgb: u32) -> u32 {
    (rgb & 0xff) << 16 | (rgb & 0xff00) | (rgb >> 16 & 0xff)
}

/// Style our top-level caption, leaving high-contrast windows to Windows.
/// Both colors use 0xRRGGBB, with any high byte ignored.
pub fn style_caption(hwnd: isize, dark: bool, surface: u32, ink: u32) {
    let Some(window) = crate::desktop::own_root(hwnd) else {
        return;
    };
    if (unsafe { GetWindowLongPtrW(window, GWL_STYLE) } as u32 & WS_CAPTION) != WS_CAPTION
        || high_contrast()
    {
        return;
    }
    let color = |value| {
        if dark {
            color_ref(value)
        } else {
            DWMWA_COLOR_DEFAULT
        }
    };
    for (attribute, value) in [
        (DWMWA_USE_IMMERSIVE_DARK_MODE, u32::from(dark)),
        (DWMWA_CAPTION_COLOR, color(surface)),
        (DWMWA_TEXT_COLOR, color(ink)),
    ] {
        unsafe {
            DwmSetWindowAttribute(
                window,
                attribute as u32,
                (&value as *const u32).cast(),
                size_of::<u32>() as u32,
            )
        };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn caption_converts_rgb_to_the_windows_channel_order() {
        assert_eq!(color_ref(0xff21_4365), 0x0065_4321);
        assert_eq!(color_ref(0x1c1c1c), 0x1c1c1c);
    }
}
