#![cfg(windows)]
use easyddl_appearance::{Theme, DARK};
use easyddl_markdown::Document;
use easyddl_paint::{Canvas, Rect};
use windows::{
    core::PCWSTR,
    Win32::{Graphics::Gdi::*, System::StationsAndDesktops::*},
};

#[test]
fn private_desktop_rich_text_and_hit_regions() {
    let name: Vec<_> = format!("EasyDDLMarkdownFixture-{}", std::process::id())
        .encode_utf16()
        .chain([0])
        .collect();
    // The test thread owns only an in-memory DIB on an unshown desktop.
    unsafe {
        let desktop = CreateDesktopW(
            PCWSTR(name.as_ptr()),
            PCWSTR::null(),
            None,
            DESKTOP_CONTROL_FLAGS::default(),
            DESKTOP_CREATEWINDOW.0 | DESKTOP_READOBJECTS.0 | DESKTOP_WRITEOBJECTS.0,
            None,
        )
        .unwrap();
        let raw = desktop.0 as isize;
        let result=std::thread::spawn(move || {
            SetThreadDesktop(HDESK(raw as *mut _)).unwrap();
            let (w,h)=(640,900);
            let dc=CreateCompatibleDC(None);
            let mut bits=std::ptr::null_mut();
            let bmi=BITMAPINFO{bmiHeader:BITMAPINFOHEADER{biSize:std::mem::size_of::<BITMAPINFOHEADER>() as u32,biWidth:w,biHeight:-h,biPlanes:1,biBitCount:32,biCompression:BI_RGB.0,..Default::default()},..Default::default()};
            let bitmap=CreateDIBSection(Some(dc),&bmi,DIB_RGB_COLORS,&mut bits,None,0).unwrap();
            let old=SelectObject(dc,bitmap.into());
            let mut c=Canvas::from_dc(dc.0 as isize,w as u32,h as u32,1.0).unwrap();
            let doc=Document::parse("# 本周作业\n\n**高等数学** [查看课程](https://school.example) *备注* [忽略](javascript:alert)\n\n- 复习\n- 练习\n\n> 尽早提交\n\n| 课程 | 时间 | 入口 |\n|---|---|---|\n| 英语 | 17:00 | [详情](https://school.example/details) |\n\n~~~\n    long_identifier_abcdefghijklmnopqrstuvwxyz_0123456789_abcdefghijklmnopqrstuvwxyz\n~~~");
            let light=Theme::default();
            let dark=Theme {palette:DARK,..Theme::default()};
            assert!(doc.height(&c,&dark,200.)>doc.height(&c,&light,580.));
            for (theme,width) in [(&light,580.),(&dark,200.)] {
                let height=doc.height(&c,theme,width);
                let rect=Rect::new(20.,20.,width,height);
                c.begin(theme.palette.surface);
                let links=doc.draw(&c,theme,rect,rect);
                c.end().unwrap();
                assert!(GdiFlush().as_bool());
                let pixels=std::slice::from_raw_parts(bits.cast::<u32>(),(w*h)as usize);
                assert!(pixels.iter().filter(|v| **v&0xffffff != theme.palette.surface).count()>500);
                assert_eq!(links.len(),2);
                assert_eq!(links[0].label,"查看课程");
                assert!(links.iter().all(|l|rect.contains(l.rect.cx(),l.rect.cy())));
                c.begin(theme.palette.surface);
                let hits=doc.draw(&c,theme,rect,links[0].rect);
                c.end().unwrap();
                assert_eq!(hits.len(),1);
            }
            drop(c);
            SelectObject(dc,old);
            let _=DeleteObject(bitmap.into());
            let _=DeleteDC(dc);
        }).join();
        CloseDesktop(desktop).unwrap();
        result.unwrap();
    }
}
