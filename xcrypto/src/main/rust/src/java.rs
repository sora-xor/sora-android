//! JNI interface for Android: `jp.co.soramitsu.xcrypto.nexus.NexusSigning`. A failed call returns null or false.

use crate::{Failure, check_key, guarded, public_key, sign, verify};
use jni_sys::{JNI_FALSE, JNI_TRUE, JNIEnv, jboolean, jbyteArray, jclass, jint};
use zeroize::Zeroizing;

unsafe fn read(env: *mut JNIEnv, array: jbyteArray) -> Result<Zeroizing<Vec<u8>>, Failure> {
    if array.is_null() {
        return Err(Failure::Input);
    }
    let table = unsafe { &(**env).v1_1 };
    let len = unsafe { (table.GetArrayLength)(env, array) };
    let mut value = Zeroizing::new(vec![0u8; usize::try_from(len).map_err(|_| Failure::Input)?]);
    unsafe { (table.GetByteArrayRegion)(env, array, 0, len, value.as_mut_ptr().cast()) };
    Ok(value)
}

unsafe fn give(env: *mut JNIEnv, result: Result<Vec<u8>, Failure>) -> jbyteArray {
    let Ok(value) = result else { return std::ptr::null_mut() };
    let Ok(len) = jint::try_from(value.len()) else { return std::ptr::null_mut() };
    let table = unsafe { &(**env).v1_1 };
    let array = unsafe { (table.NewByteArray)(env, len) };
    if !array.is_null() {
        unsafe { (table.SetByteArrayRegion)(env, array, 0, len, value.as_ptr().cast()) };
    }
    array
}

fn tag(value: jint) -> Result<u8, Failure> {
    u8::try_from(value).map_err(|_| Failure::Algorithm)
}

#[unsafe(no_mangle)]
unsafe extern "system" fn Java_jp_co_soramitsu_xcrypto_nexus_NexusSigning_publicKey(
    env: *mut JNIEnv, _class: jclass, algorithm: jint, seed: jbyteArray,
) -> jbyteArray {
    let result = guarded(|| public_key(tag(algorithm)?, &unsafe { read(env, seed) }?));
    unsafe { give(env, result) }
}

#[unsafe(no_mangle)]
unsafe extern "system" fn Java_jp_co_soramitsu_xcrypto_nexus_NexusSigning_sign(
    env: *mut JNIEnv, _class: jclass, algorithm: jint, seed: jbyteArray, message: jbyteArray,
) -> jbyteArray {
    let result = guarded(|| sign(tag(algorithm)?, &unsafe { read(env, seed) }?, &unsafe { read(env, message) }?));
    unsafe { give(env, result) }
}

#[unsafe(no_mangle)]
unsafe extern "system" fn Java_jp_co_soramitsu_xcrypto_nexus_NexusSigning_checkKey(
    env: *mut JNIEnv, _class: jclass, algorithm: jint, key: jbyteArray,
) -> jboolean {
    let result = guarded(|| check_key(tag(algorithm)?, &unsafe { read(env, key) }?));
    if result.is_ok() { JNI_TRUE } else { JNI_FALSE }
}

#[unsafe(no_mangle)]
unsafe extern "system" fn Java_jp_co_soramitsu_xcrypto_nexus_NexusSigning_verify(
    env: *mut JNIEnv, _class: jclass, algorithm: jint, key: jbyteArray, message: jbyteArray, signature: jbyteArray,
) -> jboolean {
    let result = guarded(|| {
        verify(tag(algorithm)?, &unsafe { read(env, key) }?, &unsafe { read(env, message) }?, &unsafe {
            read(env, signature)
        }?)
    });
    if result.is_ok() { JNI_TRUE } else { JNI_FALSE }
}
