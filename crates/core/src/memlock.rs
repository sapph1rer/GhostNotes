//! Best-effort page locking so the data key is not written to swap or the hibernation file.
//! Failure (limits, unsupported platform) is ignored: this is hardening, not a guarantee.

#[cfg(unix)]
pub fn lock(ptr: *const u8, len: usize) {
    // SAFETY: mlock only pins the pages that hold [ptr, ptr+len); it reads nothing.
    unsafe { libc::mlock(ptr.cast(), len) };
}

#[cfg(unix)]
pub fn unlock(ptr: *const u8, len: usize) {
    // SAFETY: as above.
    unsafe { libc::munlock(ptr.cast(), len) };
}

#[cfg(windows)]
pub fn lock(ptr: *const u8, len: usize) {
    // SAFETY: VirtualLock only pins pages of this process.
    unsafe { windows_sys::Win32::System::Memory::VirtualLock(ptr.cast(), len) };
}

#[cfg(windows)]
pub fn unlock(ptr: *const u8, len: usize) {
    // SAFETY: as above.
    unsafe { windows_sys::Win32::System::Memory::VirtualUnlock(ptr.cast(), len) };
}

#[cfg(not(any(unix, windows)))]
pub fn lock(_: *const u8, _: usize) {}
#[cfg(not(any(unix, windows)))]
pub fn unlock(_: *const u8, _: usize) {}
