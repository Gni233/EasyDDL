//! STA pump. Waiting for WebView2 is asynchronous. There is a single message
//! loop for the host, secondary controllers, the command pipe and local tasks.
use crate::{valid_parent, web, window, Browser, Event, Handler, Options, View};
use futures_channel::oneshot;
use std::{
    cell::{Cell, RefCell},
    future::Future,
    io::{self, BufRead, Read},
    panic::{catch_unwind, AssertUnwindSafe},
    pin::Pin,
    ptr::null_mut,
    rc::{Rc, Weak},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc::{self, Receiver, TryRecvError},
        Arc,
    },
    task::{Context, Wake, Waker},
    thread,
    time::{Duration, Instant},
};
use windows::Win32::System::Com::{CoInitializeEx, CoUninitialize, COINIT_APARTMENTTHREADED};
use windows_sys::Win32::{
    Foundation::{CloseHandle, HANDLE, HWND, WAIT_FAILED},
    System::Threading::{OpenProcess, INFINITE, PROCESS_SYNCHRONIZE},
    UI::WindowsAndMessaging::*,
};

struct Apartment;
impl Apartment {
    fn enter() -> Result<Self, String> {
        // SAFETY: Every successful call, including S_FALSE, is balanced by Drop
        // on the same thread, after all controllers have been released.
        unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) }
            .ok()
            .map_err(|_| "无法初始化网页线程。")?;
        Ok(Self)
    }
}
impl Drop for Apartment {
    fn drop(&mut self) {
        unsafe { CoUninitialize() };
    }
}

struct Parent(HANDLE);
impl Parent {
    fn watch(pid: u32) -> Result<Self, String> {
        // A process handle also protects against PID reuse during a long sync.
        let handle = unsafe { OpenProcess(PROCESS_SYNCHRONIZE, 0, pid) };
        if handle.is_null() {
            Err("主窗口已关闭。".into())
        } else {
            Ok(Self(handle))
        }
    }
}
impl Drop for Parent {
    fn drop(&mut self) {
        unsafe { CloseHandle(self.0) };
    }
}

struct Wakeup {
    hwnd: isize,
    ready: AtomicBool,
}
impl Wake for Wakeup {
    fn wake(self: Arc<Self>) {
        self.wake_by_ref();
    }
    fn wake_by_ref(self: &Arc<Self>) {
        if !self.ready.swap(true, Ordering::Release) {
            wake(self.hwnd);
        }
    }
}

fn wake(hwnd: isize) {
    // No pointers or payload travel in this wakeup. Work and data stay in the
    // local queue or the channel even if Windows coalesces the messages.
    unsafe { PostMessageW(hwnd as HWND, WM_NULL, 0, 0) };
}

struct Task {
    view: Weak<View>,
    waker: Arc<Wakeup>,
    future: Pin<Box<dyn Future<Output = ()>>>,
}

struct Alarm {
    deadline: Instant,
    sender: oneshot::Sender<()>,
}

pub(super) struct Host {
    pub options: Options,
    pub window: window::Window,
    pub exiting: Cell<bool>,
    pub children: RefCell<Vec<Browser>>,
    tasks: RefCell<Vec<Task>>,
    alarms: RefCell<Vec<Alarm>>,
    timeout: Cell<Option<Instant>>,
    failure: RefCell<Option<String>>,
}

impl Host {
    pub fn wake(&self) {
        wake(self.window.hwnd as isize);
    }

    pub fn fail(&self, reason: String) {
        if !self.exiting.replace(true) {
            self.failure.replace(Some(reason));
            self.wake();
        }
    }

    // Never hold the queue borrow while polling a future. A continuation can
    // schedule more work, complete a COM request or close its own controller.
    fn poll_tasks(&self) {
        let mut tasks = self.tasks.take();
        tasks.retain_mut(|task| {
            if self.exiting.get()
                || task
                    .view
                    .upgrade()
                    .is_none_or(|view| Browser(view).closed())
            {
                return false;
            }
            if task.waker.ready.swap(false, Ordering::Acquire) {
                let waker = Waker::from(Arc::clone(&task.waker));
                return task
                    .future
                    .as_mut()
                    .poll(&mut Context::from_waker(&waker))
                    .is_pending();
            }
            true
        });
        // Preserve the previous allocation while adding any newly spawned
        // work. Each task can run at most once per pump iteration.
        let mut new = self.tasks.borrow_mut();
        tasks.append(&mut new);
        *new = tasks;
    }

    fn fire_alarms(&self, now: Instant) {
        let mut alarms = self.alarms.borrow_mut();
        let mut i = 0;
        while i < alarms.len() {
            if alarms[i].deadline <= now {
                let _ = alarms.swap_remove(i).sender.send(());
            } else if alarms[i].sender.is_canceled() {
                alarms.swap_remove(i);
            } else {
                i += 1;
            }
        }
    }

    fn retire_children(&self) {
        if !self.children.borrow().iter().any(Browser::closed) {
            return;
        }
        for child in self.children.take() {
            if child.closed() {
                child.shutdown();
            } else {
                self.children.borrow_mut().push(child);
            }
        }
    }

    fn wait_ms(&self, tick: Option<Instant>, parent_check: Option<Instant>) -> u32 {
        // A modal Win32 loop can consume a posted WM_NULL before it gets back
        // here. Always consult the task state before entering a blocking wait.
        if self
            .tasks
            .borrow()
            .iter()
            .any(|task| task.waker.ready.load(Ordering::Acquire))
        {
            return 0;
        }
        let now = Instant::now();
        let deadline = self
            .alarms
            .borrow()
            .iter()
            .map(|alarm| alarm.deadline)
            .chain(self.timeout.get())
            .chain(tick)
            .chain(parent_check)
            .min();
        deadline.map_or(INFINITE, |instant| {
            instant
                .saturating_duration_since(now)
                .as_nanos()
                .div_ceil(1_000_000)
                .min(u128::from(INFINITE - 1)) as u32
        })
    }
}

impl Browser {
    /// Schedule on the host thread after the current callback returns.
    pub fn spawn(&self, future: impl Future<Output = ()> + 'static) {
        if self.closed() {
            return;
        }
        let host = &self.0.host;
        host.tasks.borrow_mut().push(Task {
            view: Rc::downgrade(&self.0),
            waker: Arc::new(Wakeup {
                hwnd: host.window.hwnd as isize,
                ready: AtomicBool::new(true),
            }),
            future: Box::pin(future),
        });
        host.wake();
    }

    pub async fn delay(&self, ms: u64) {
        let (sender, receiver) = oneshot::channel();
        let deadline = Instant::now() + Duration::from_millis(ms.min(u32::MAX as u64));
        self.0
            .host
            .alarms
            .borrow_mut()
            .push(Alarm { deadline, sender });
        let _ = receiver.await;
    }

    /// Run a bounded, blocking operation without blocking WebView2. The closure
    /// cannot capture a Browser, cookie COM object or other thread-affine state.
    pub async fn blocking<T: Send + 'static>(
        &self,
        f: impl FnOnce() -> Result<T, String> + Send + 'static,
    ) -> Result<T, String> {
        if self.closed() {
            return Err("网页已关闭。".into());
        }
        let (sender, receiver) = oneshot::channel();
        thread::Builder::new()
            .name("web-io".into())
            .spawn(move || {
                let _ = sender.send(f());
            })
            .map_err(|_| "无法启动网页读取线程。")?;
        receiver.await.map_err(|_| "网页读取中断。")?
    }

    pub fn cancel_timeout(&self) {
        if !self.0.secondary {
            self.0.host.timeout.set(None);
        }
    }

    fn input(&self, line: String) {
        if self.0.host.options.parent.is_some() {
            match line.as_str() {
                "hide" => return self.hide(),
                "show" => return self.show(),
                "resize" => return self.resize(),
                "focus" => return self.focus(false),
                _ => {}
            }
        }
        self.event(Event::Input(line));
    }
}

// Keep memory bounded on corrupt input without ever dispatching a truncated
// command. Large course drafts can carry base64 text and attachment metadata.
const MAX_LINE: u64 = 32 * 1024 * 1024;
fn next_line(reader: &mut impl BufRead) -> io::Result<Option<String>> {
    let mut line = String::new();
    let count = reader.take(MAX_LINE + 1).read_line(&mut line)?;
    if count == 0 {
        return Ok(None);
    }
    if count as u64 > MAX_LINE {
        return Err(io::Error::from(io::ErrorKind::InvalidData));
    }
    if line.ends_with('\n') {
        line.pop();
        if line.ends_with('\r') {
            line.pop();
        }
    }
    Ok(Some(line))
}

fn input_pipe(hwnd: isize) -> Result<Receiver<String>, String> {
    let (sender, receiver) = mpsc::sync_channel(8);
    thread::Builder::new()
        .name("web-stdin".into())
        .spawn(move || {
            let mut input = io::stdin().lock();
            while let Ok(Some(line)) = next_line(&mut input) {
                if sender.send(line).is_err() {
                    return;
                }
                wake(hwnd);
            }
            drop(sender);
            wake(hwnd);
        })
        .map_err(|_| "无法读取主程序指令。")?;
    Ok(receiver)
}

fn after(ms: u32) -> Option<Instant> {
    (ms != 0).then(|| Instant::now() + Duration::from_millis(u64::from(ms)))
}

fn pump(view: &Browser, parent: Option<Parent>) -> Result<(), String> {
    let host = &view.0.host;
    let hwnd = host.window.hwnd;
    let pipe = host
        .options
        .stdin
        .then(|| input_pipe(hwnd as isize))
        .transpose()?;
    let handles = parent.iter().map(|parent| parent.0).collect::<Vec<_>>();
    let mut parent_check = host.options.parent.map(|_| Instant::now());
    let mut tick = after(host.options.tick_ms);
    let mut msg = MSG::default();

    while !view.closed() {
        // Drain in bounded batches so a busy renderer cannot starve timeouts or
        // completion callbacks. Keyboard traversal is limited to our controls.
        for _ in 0..64 {
            if view.closed() || unsafe { PeekMessageW(&mut msg, null_mut(), 0, 0, PM_REMOVE) } == 0
            {
                break;
            }
            if msg.message == WM_QUIT {
                view.close(0);
                break;
            }
            if !view.traverse(&msg) {
                unsafe {
                    TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }
            }
        }
        let mut drain_pipe = false;
        if let Some(pipe) = &pipe {
            for index in 0..8 {
                if view.closed() {
                    break;
                }
                match pipe.try_recv() {
                    Ok(line) => {
                        view.input(line);
                        // A full batch might end exactly at EOF. Re-check
                        // before blocking in case the last wake was drained.
                        drain_pipe = index == 7;
                    }
                    Err(TryRecvError::Empty) => break,
                    Err(TryRecvError::Disconnected) => {
                        view.event(Event::Eof);
                        view.close(0);
                        break;
                    }
                }
            }
        }
        let now = Instant::now();
        if parent_check.is_some_and(|deadline| now >= deadline) {
            if host
                .options
                .parent
                .is_some_and(|(owner, pid)| !valid_parent(owner, pid))
            {
                view.close(0);
            }
            parent_check = after(350);
        }
        if host.timeout.get().is_some_and(|deadline| now >= deadline) {
            host.timeout.set(None);
            view.event(Event::Timeout);
        }
        if tick.is_some_and(|deadline| now >= deadline) {
            tick = after(host.options.tick_ms);
            if view.0.page.borrow().is_some() {
                view.event(Event::Tick);
            }
        }
        host.fire_alarms(now);
        host.poll_tasks();
        host.retire_children();
        if view.closed() {
            break;
        }
        let waited = unsafe {
            MsgWaitForMultipleObjectsEx(
                handles.len() as u32,
                handles.as_ptr(),
                if drain_pipe {
                    0
                } else {
                    host.wait_ms(tick, parent_check)
                },
                QS_ALLINPUT,
                MWMO_INPUTAVAILABLE,
            )
        };
        if waited == WAIT_FAILED {
            return Err("网页窗口消息循环中断。".into());
        }
        if waited < handles.len() as u32 {
            view.close(0);
        }
    }
    Ok(())
}

/// Run one bridge command on its own STA. Failure to initialize WebView2 is
/// reported as Err, while a timeout or an explicit close returns the chosen code.
pub fn open(options: Options, handler: impl Handler + 'static) -> Result<i32, String> {
    if options.profile.as_os_str().is_empty()
        || options.profile.as_os_str().as_encoded_bytes().contains(&0)
    {
        return Err("网页数据目录无效。".into());
    }
    if options
        .parent
        .is_some_and(|(hwnd, pid)| !valid_parent(hwnd, pid))
    {
        return Err("网页区域已关闭。".into());
    }
    if window::active() {
        return Err("当前线程已有网页窗口。".into());
    }
    let parent = options
        .parent_pid
        .or(options.parent.map(|(_, pid)| pid))
        .map(Parent::watch)
        .transpose()?;
    let _dpi = window::Dpi::enter(options.parent);
    let _apartment = Apartment::enter()?;
    let window = window::Window::create(&options)?;
    let host = Rc::new(Host {
        window,
        timeout: Cell::new(after(options.timeout_ms)),
        options,
        children: RefCell::new(Vec::new()),
        tasks: RefCell::new(Vec::new()),
        alarms: RefCell::new(Vec::new()),
        exiting: Cell::new(false),
        failure: RefCell::new(None),
    });
    let view = Browser::new(Rc::clone(&host), handler, false);
    let _binding = window::bind(&view);
    view.resize();
    if view.visible() {
        view.show();
    }
    let main = view.clone();
    view.spawn(async move {
        match web::initialize(&main).await {
            Ok(()) => main.event(Event::Ready),
            Err(reason) => main.0.host.fail(reason),
        }
    });
    let result = catch_unwind(AssertUnwindSafe(|| pump(&view, parent)))
        .unwrap_or_else(|_| Err("网页处理已中断。".into()));
    host.exiting.set(true);
    drop(host.tasks.take());
    host.alarms.take();
    host.retire_children();
    view.shutdown();
    // Keep a retained Browser handle from extending a native window's life
    // past the apartment, or from surfacing again in the next command.
    host.window.destroy();
    result?;
    if let Some(reason) = host.failure.take() {
        return Err(reason);
    }
    Ok(view.0.result.get().unwrap_or(0))
}

#[cfg(test)]
mod tests {
    use super::next_line;

    #[test]
    fn utf8_protocol_drops_only_crlf() {
        let mut input = "draft 示例  \r\n\nfocus".as_bytes();
        assert_eq!(
            next_line(&mut input).unwrap().as_deref(),
            Some("draft 示例  ")
        );
        assert_eq!(next_line(&mut input).unwrap().as_deref(), Some(""));
        assert_eq!(next_line(&mut input).unwrap().as_deref(), Some("focus"));
        assert!(next_line(&mut input).unwrap().is_none());
    }
}
