//! A plain window for a WebView2 page, in a process of its own: the lyrics
//! check's (src/lyrics_check.rs) and Google's sign-in (src/google_sign_in.rs).

use std::cell::Cell;

use anyhow::{Result, bail};
use windows_sys::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::WindowsAndMessaging::{
    CW_USEDEFAULT, CreateWindowExW, DefWindowProcW, GetSystemMetrics, IDC_ARROW, LoadCursorW, LoadIconW, PostQuitMessage, RegisterClassW,
    SM_CXSCREEN, SM_CYSCREEN, SW_SHOW, SetForegroundWindow, SetWindowTextW, ShowWindow, WM_DESTROY, WNDCLASSW, WS_CAPTION, WS_MINIMIZEBOX,
    WS_SYSMENU, WS_THICKFRAME,
};

thread_local! {
    static CLOSED: Cell<bool> = const { Cell::new(false) };
}

/// Whether the person closed the window.
pub fn closed() -> bool {
    CLOSED.with(Cell::get)
}

unsafe extern "system" fn proc(hwnd: HWND, msg: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    if msg == WM_DESTROY {
        CLOSED.with(|c| c.set(true));
        unsafe { PostQuitMessage(0) };
        return 0;
    }
    unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) }
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

/// The window, unseen until [`Window::show`].
pub struct Window(pub HWND);

impl raw_window_handle::HasWindowHandle for Window {
    fn window_handle(&self) -> Result<raw_window_handle::WindowHandle<'_>, raw_window_handle::HandleError> {
        let hwnd = std::num::NonZeroIsize::new(self.0 as isize).ok_or(raw_window_handle::HandleError::Unavailable)?;
        let handle = raw_window_handle::Win32WindowHandle::new(hwnd);
        // SAFETY: the window outlives the web view, which is dropped first.
        Ok(unsafe { raw_window_handle::WindowHandle::borrow_raw(handle.into()) })
    }
}

impl Window {
    /// In the middle of the screen, `w` by `h` pixels.
    pub fn open(class: &str, title: &str, (w, h): (i32, i32), resizable: bool) -> Result<Self> {
        let (class, title) = (wide(class), wide(title));
        // SAFETY: the strings outlive the calls, and the class its window.
        let hwnd = unsafe {
            let instance = GetModuleHandleW(std::ptr::null());
            let wc = WNDCLASSW {
                lpfnWndProc: Some(proc),
                hInstance: instance,
                lpszClassName: class.as_ptr(),
                hCursor: LoadCursorW(std::ptr::null_mut(), IDC_ARROW),
                // The app's icon, the executable's first.
                hIcon: LoadIconW(instance, 1 as _),
                ..std::mem::zeroed()
            };
            RegisterClassW(&wc);
            let (sw, sh) = (GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN));
            let (x, y) = if sw > 0 && sh > 0 { (((sw - w) / 2).max(0), ((sh - h) / 2).max(0)) } else { (CW_USEDEFAULT, CW_USEDEFAULT) };
            CreateWindowExW(
                0,
                class.as_ptr(),
                title.as_ptr(),
                WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | if resizable { WS_THICKFRAME } else { 0 },
                x,
                y,
                w,
                h,
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                instance,
                std::ptr::null(),
            )
        };
        if hwnd.is_null() {
            bail!("no window");
        }
        crate::platform::style_title_bar(hwnd as isize, crate::theme::sidebar());
        Ok(Self(hwnd))
    }

    pub fn show(&self) {
        // SAFETY: the window is this thread's own.
        unsafe {
            ShowWindow(self.0, SW_SHOW);
            SetForegroundWindow(self.0);
        }
    }

    pub fn set_title(&self, title: &str) {
        // SAFETY: as above; the string outlives the call.
        unsafe { SetWindowTextW(self.0, wide(title).as_ptr()) };
    }
}
