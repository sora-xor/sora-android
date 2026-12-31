//! C interface for iOS. Every function returns 0 or a negative `Failure`.

use crate::{Failure, check_key, guarded, public_key, sign, verify};

/// # Safety
/// `data` must be readable for `len` bytes, or `len` must be 0.
unsafe fn bytes<'a>(data: *const u8, len: usize) -> Result<&'a [u8], Failure> {
    if len == 0 {
        return Ok(&[]);
    }
    if data.is_null() || len > isize::MAX as usize {
        return Err(Failure::Input);
    }
    Ok(unsafe { std::slice::from_raw_parts(data, len) })
}

/// # Safety
/// `out` must be writable for `capacity` bytes and `written` for one `usize`.
unsafe fn give(result: Result<Vec<u8>, Failure>, out: *mut u8, capacity: usize, written: *mut usize) -> i32 {
    if out.is_null() || written.is_null() {
        return Failure::Input as i32;
    }
    unsafe { *written = 0 };
    match result {
        Ok(value) if value.len() <= capacity => {
            unsafe {
                std::ptr::copy_nonoverlapping(value.as_ptr(), out, value.len());
                *written = value.len();
            }
            0
        }
        Ok(_) => Failure::Space as i32,
        Err(failure) => failure as i32,
    }
}

/// Writes the public key of the account whose 32-byte secret is `seed`.
///
/// # Safety
/// The pointers must be valid for the given lengths.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nexus_signing_public_key(
    tag: u8, seed: *const u8, seed_len: usize, out: *mut u8, capacity: usize, written: *mut usize,
) -> i32 {
    let result = guarded(|| public_key(tag, unsafe { bytes(seed, seed_len) }?));
    unsafe { give(result, out, capacity, written) }
}

/// Signs `message` with the account whose 32-byte secret is `seed`.
///
/// # Safety
/// The pointers must be valid for the given lengths.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nexus_signing_sign(
    tag: u8, seed: *const u8, seed_len: usize, message: *const u8, message_len: usize,
    out: *mut u8, capacity: usize, written: *mut usize,
) -> i32 {
    let result = guarded(|| sign(tag, unsafe { bytes(seed, seed_len) }?, unsafe { bytes(message, message_len) }?));
    unsafe { give(result, out, capacity, written) }
}

/// Returns 0 only when `key` is a valid public key of the algorithm.
///
/// # Safety
/// The pointers must be valid for the given lengths.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nexus_signing_check_key(tag: u8, key: *const u8, key_len: usize) -> i32 {
    guarded(|| check_key(tag, unsafe { bytes(key, key_len) }?)).map_or_else(|failure| failure as i32, |()| 0)
}

/// Returns 0 only when the signature is valid.
///
/// # Safety
/// The pointers must be valid for the given lengths.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nexus_signing_verify(
    tag: u8, key: *const u8, key_len: usize, message: *const u8, message_len: usize,
    signature: *const u8, signature_len: usize,
) -> i32 {
    let result = guarded(|| {
        verify(tag, unsafe { bytes(key, key_len) }?, unsafe { bytes(message, message_len) }?, unsafe {
            bytes(signature, signature_len)
        }?)
    });
    result.map_or_else(|failure| failure as i32, |()| 0)
}
