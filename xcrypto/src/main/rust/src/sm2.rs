//! SM2 as Iroha uses it (`iroha_crypto/src/sm.rs`): the identity stands in front of the key.

use sha2::{Digest, Sha512};
use sm2::{
    PublicKey, SecretKey,
    dsa::{Signature, SigningKey, VerifyingKey, signature::{Signer as _, Verifier as _}},
    elliptic_curve::sec1::ToSec1Point as _,
};
use zeroize::Zeroizing;

use crate::Failure;

/// The identity of GM/T 0009-2012. The live networks use no other.
const IDENTITY: &str = "1234567812345678";
const POINT_BYTES: usize = 65;

fn secret(seed: &[u8]) -> Result<SecretKey, Failure> {
    for counter in 0..=1024_u32 {
        let mut hash = Sha512::new();
        hash.update(seed);
        hash.update(counter.to_be_bytes());
        let digest = Zeroizing::new(<[u8; 64]>::from(hash.finalize()));
        if let Ok(key) = SecretKey::from_slice(&digest[..32]) {
            return Ok(key);
        }
    }
    Err(Failure::Key)
}

pub fn public_key(seed: &[u8]) -> Result<Vec<u8>, Failure> {
    let mut out = (IDENTITY.len() as u16).to_be_bytes().to_vec();
    out.extend_from_slice(IDENTITY.as_bytes());
    out.extend_from_slice(secret(seed)?.public_key().to_sec1_point(false).as_bytes());
    Ok(out)
}

pub fn sign(seed: &[u8], message: &[u8]) -> Result<Vec<u8>, Failure> {
    let key = SigningKey::new(IDENTITY, &secret(seed)?).map_err(|_| Failure::Key)?;
    let signature: Signature = key.try_sign(message).map_err(|_| Failure::Signature)?;
    Ok(signature.to_bytes().to_vec())
}

fn read(payload: &[u8]) -> Result<VerifyingKey, Failure> {
    let length = usize::from(u16::from_be_bytes([*payload.first().ok_or(Failure::Key)?, *payload.get(1).ok_or(Failure::Key)?]));
    let identity = payload.get(2..2 + length).and_then(|id| std::str::from_utf8(id).ok()).ok_or(Failure::Key)?;
    let point = &payload[2 + length..];
    if point.len() != POINT_BYTES || point[0] != 4 {
        return Err(Failure::Key);
    }
    let key = PublicKey::from_sec1_bytes(point).map_err(|_| Failure::Key)?;
    VerifyingKey::new(identity, key).map_err(|_| Failure::Key)
}

pub fn check(payload: &[u8]) -> Result<(), Failure> {
    read(payload).map(|_| ())
}

pub fn verify(payload: &[u8], message: &[u8], signature: &[u8]) -> Result<(), Failure> {
    let key = read(payload)?;
    let signature = Signature::from_slice(signature).map_err(|_| Failure::Signature)?;
    key.verify(message, &signature).map_err(|_| Failure::Signature)
}
