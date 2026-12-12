//! Best-effort page locking so the data key is not written to swap or the hibernation file.
//! Failure (limits, unsupported platform) is ignored: this is hardening, not a guarantee.

/// Seconds since the device booted, sleep included. Unlike the wall clock, the user cannot set it.
#[cfg(any(target_os = "android", target_os = "linux"))]
pub fn boot_secs() -> u64 {
    // SAFETY: clock_gettime only writes the struct we pass.
    let mut t: libc::timespec = unsafe { std::mem::zeroed() };
    unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut t) };
    t.tv_sec as u64
}

#[cfg(windows)]
pub fn boot_secs() -> u64 {
    // SAFETY: no arguments, no memory touched.
    unsafe { windows_sys::Win32::System::SystemInformation::GetTickCount64() / 1000 }
}

// Elsewhere there is only the wall clock.
#[cfg(not(any(target_os = "android", target_os = "linux", windows)))]
pub fn boot_secs() -> u64 {
    u64::MAX / 2
}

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
