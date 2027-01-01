//! Iroha's two contextual BLS12-381 signatures, on `blst`.
//!
//! Iroha derives the scalar with w3f-bls 0.3.0 and signs with `blst`
//! (`iroha_crypto/src/signature/bls/{implementation,signing,uncached}.rs`). The same steps stand here
//! without the arkworks libraries. `reference.json` holds keys and signatures that Iroha made.

use blst::*;
use hkdf::Hkdf;
use rand_core::Rng as _;
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::Failure;

/// Which group holds the public key.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    /// Key in G1 (48 bytes), signature in G2 (96 bytes).
    Normal,
    /// Key in G2 (96 bytes), signature in G1 (48 bytes).
    Small,
}

// These prefixes are hashed before the message; the domain tag of the hash is the single byte 1.
const NORMAL_PREFIX: &[u8] = b"BLS_SIG_BLS12381G2_XMD:SHA-256_SSWU_RO_NUL_for signing messages";
const SMALL_PREFIX: &[u8] = b"BLS_SIG_BLS12381G1_XMD:SHA-256_SSWU_RO_NUL_for signing messages";
const HASH_DST: &[u8] = &[1];

/// arkworks' `expand_message_xmd` with an empty domain tag. It pads with the output length (48 bytes)
/// where the standard pads with the block length of the hash (64 bytes).
fn expand(message: &[u8]) -> Zeroizing<[u8; 64]> {
    const LENGTH: usize = 48;
    let mut first = Sha256::new();
    first.update([0; LENGTH]);
    first.update(message);
    first.update((LENGTH as u16).to_be_bytes());
    first.update([0, 0]);
    let b0 = Zeroizing::new(<[u8; 32]>::from(first.finalize()));
    let b1 = Zeroizing::new(<[u8; 32]>::from(Sha256::new().chain_update(*b0).chain_update([1, 0]).finalize()));
    let mixed = Zeroizing::new(std::array::from_fn::<u8, 32, _>(|i| b0[i] ^ b1[i]));
    let b2 = Zeroizing::new(<[u8; 32]>::from(Sha256::new().chain_update(*mixed).chain_update([2, 0]).finalize()));
    let mut out = Zeroizing::new([0; 64]);
    out[..32].copy_from_slice(&*b1);
    out[32..].copy_from_slice(&*b2);
    out
}

fn scalar_from(big_endian: &[u8]) -> Result<Zeroizing<blst_scalar>, Failure> {
    let mut scalar = Zeroizing::new(blst_scalar::default());
    // SAFETY: the pointer and its length belong to one live slice. blst reduces modulo the group
    // order, returns false for zero and keeps no pointer.
    let nonzero = unsafe { blst_scalar_from_be_bytes(&raw mut *scalar, big_endian.as_ptr(), big_endian.len()) };
    if nonzero { Ok(scalar) } else { Err(Failure::Key) }
}

fn secret(seed: &[u8]) -> Result<Zeroizing<blst_scalar>, Failure> {
    let mut material = Zeroizing::new(seed.to_vec());
    material.push(0);
    let mut okm = Zeroizing::new([0; 32]);
    Hkdf::<Sha256>::new(Some(b"BLS-SIG-KEYGEN-SALT-"), &material)
        .expand(&[0, 32], okm.as_mut())
        .map_err(|_| Failure::Key)?;
    scalar_from(&expand(&*okm)[..48])
}

pub fn public_key(kind: Kind, seed: &[u8]) -> Result<Vec<u8>, Failure> {
    let secret = secret(seed)?;
    // SAFETY: every point and output is initialized and has the size its function writes.
    unsafe {
        Ok(match kind {
            Kind::Normal => {
                let (mut point, mut out) = (blst_p1::default(), vec![0; 48]);
                blst_sk_to_pk_in_g1(&raw mut point, &raw const *secret);
                blst_p1_compress(out.as_mut_ptr(), &raw const point);
                out
            }
            Kind::Small => {
                let (mut point, mut out) = (blst_p2::default(), vec![0; 96]);
                blst_sk_to_pk_in_g2(&raw mut point, &raw const *secret);
                blst_p2_compress(out.as_mut_ptr(), &raw const point);
                out
            }
        })
    }
}

fn hash_g2(message: &[u8]) -> blst_p2 {
    let mut hash = blst_p2::default();
    // SAFETY: each pointer goes with the length of its own live slice.
    unsafe {
        blst_hash_to_g2(&raw mut hash, message.as_ptr(), message.len(), HASH_DST.as_ptr(), HASH_DST.len(),
                        NORMAL_PREFIX.as_ptr(), NORMAL_PREFIX.len());
    }
    hash
}

fn hash_g1(message: &[u8]) -> blst_p1 {
    let mut hash = blst_p1::default();
    // SAFETY: as in `hash_g2`.
    unsafe {
        blst_hash_to_g1(&raw mut hash, message.as_ptr(), message.len(), HASH_DST.as_ptr(), HASH_DST.len(),
                        SMALL_PREFIX.as_ptr(), SMALL_PREFIX.len());
    }
    hash
}

/// Signs with the secret in two random shares, as Iroha does. The signature does not depend on them.
pub fn sign(kind: Kind, seed: &[u8], message: &[u8]) -> Result<Vec<u8>, Failure> {
    let whole = secret(seed)?;
    let mut entropy = Zeroizing::new([0; 32]);
    rand_core::TryRng::try_fill_bytes(&mut rand::rngs::SysRng, entropy.as_mut()).map_err(|_| Failure::Internal)?;
    let mut mask = Zeroizing::new([0; 48]);
    crate::rng::rng_from_seed_slice(&*entropy).fill_bytes(mask.as_mut());
    let second = scalar_from(&*mask)?;
    let mut first = Zeroizing::new(blst_scalar::default());
    // SAFETY: all three scalars are initialized and below the group order. blst returns false for zero.
    if !unsafe { blst_sk_sub_n_check(&raw mut *first, &raw const *whole, &raw const *second) } {
        return Err(Failure::Internal);
    }
    // SAFETY: as in `public_key`.
    unsafe {
        Ok(match kind {
            Kind::Normal => {
                let hash = hash_g2(message);
                let (mut left, mut right, mut sum) = (blst_p2::default(), blst_p2::default(), blst_p2::default());
                blst_sign_pk_in_g1(&raw mut left, &raw const hash, &raw const *first);
                blst_sign_pk_in_g1(&raw mut right, &raw const hash, &raw const *second);
                blst_p2_add_or_double(&raw mut sum, &raw const left, &raw const right);
                let mut out = vec![0; 96];
                blst_p2_compress(out.as_mut_ptr(), &raw const sum);
                out
            }
            Kind::Small => {
                let hash = hash_g1(message);
                let (mut left, mut right, mut sum) = (blst_p1::default(), blst_p1::default(), blst_p1::default());
                blst_sign_pk_in_g2(&raw mut left, &raw const hash, &raw const *first);
                blst_sign_pk_in_g2(&raw mut right, &raw const hash, &raw const *second);
                blst_p1_add_or_double(&raw mut sum, &raw const left, &raw const right);
                let mut out = vec![0; 48];
                blst_p1_compress(out.as_mut_ptr(), &raw const sum);
                out
            }
        })
    }
}

fn g1(bytes: &[u8]) -> Option<blst_p1_affine> {
    let bytes: &[u8; 48] = bytes.try_into().ok()?;
    let mut point = blst_p1_affine::default();
    // SAFETY: the input has the 48 bytes blst reads. It refuses any encoding but the canonical one;
    // the group and the identity are checked here.
    unsafe {
        (blst_p1_uncompress(&raw mut point, bytes.as_ptr()) == BLST_ERROR::BLST_SUCCESS
            && !blst_p1_affine_is_inf(&raw const point)
            && blst_p1_affine_in_g1(&raw const point))
        .then_some(point)
    }
}

fn g2(bytes: &[u8]) -> Option<blst_p2_affine> {
    let bytes: &[u8; 96] = bytes.try_into().ok()?;
    let mut point = blst_p2_affine::default();
    // SAFETY: as in `g1`, for 96 bytes.
    unsafe {
        (blst_p2_uncompress(&raw mut point, bytes.as_ptr()) == BLST_ERROR::BLST_SUCCESS
            && !blst_p2_affine_is_inf(&raw const point)
            && blst_p2_affine_in_g2(&raw const point))
        .then_some(point)
    }
}

pub fn check(kind: Kind, public_key: &[u8]) -> Result<(), Failure> {
    let valid = match kind {
        Kind::Normal => g1(public_key).is_some(),
        Kind::Small => g2(public_key).is_some(),
    };
    if valid { Ok(()) } else { Err(Failure::Key) }
}

pub fn verify(kind: Kind, public_key: &[u8], message: &[u8], signature: &[u8]) -> Result<(), Failure> {
    // e(key, H(message)) = e(generator, signature), with the two groups swapped for `Small`.
    let (mut left, mut right) = (blst_fp12::default(), blst_fp12::default());
    // SAFETY: every point is initialized and was checked above; blst keeps no pointer.
    let equal = unsafe {
        match kind {
            Kind::Normal => {
                let key = g1(public_key).ok_or(Failure::Key)?;
                let signature = g2(signature).ok_or(Failure::Signature)?;
                let (hash, mut hash_affine) = (hash_g2(message), blst_p2_affine::default());
                blst_p2_to_affine(&raw mut hash_affine, &raw const hash);
                blst_miller_loop(&raw mut left, &raw const hash_affine, &raw const key);
                blst_miller_loop(&raw mut right, &raw const signature, blst_p1_affine_generator());
                blst_fp12_finalverify(&raw const left, &raw const right)
            }
            Kind::Small => {
                let key = g2(public_key).ok_or(Failure::Key)?;
                let signature = g1(signature).ok_or(Failure::Signature)?;
                let (hash, mut hash_affine) = (hash_g1(message), blst_p1_affine::default());
                blst_p1_to_affine(&raw mut hash_affine, &raw const hash);
                blst_miller_loop(&raw mut left, &raw const key, &raw const hash_affine);
                blst_miller_loop(&raw mut right, blst_p2_affine_generator(), &raw const signature);
                blst_fp12_finalverify(&raw const left, &raw const right)
            }
        }
    };
    if equal { Ok(()) } else { Err(Failure::Signature) }
}
