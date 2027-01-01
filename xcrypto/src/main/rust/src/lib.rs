//! The signing algorithms of Iroha that iOS and Android do not have themselves.
//!
//! The wallet derives one 32-byte secret per account from its phrase and hands it over for each call.
//! The key pair follows from it exactly as in Iroha's `KeyPair::try_from_seed`, so the network knows
//! the account under the same key. Nothing is stored, and the copies made here are wiped.
//! README.md says where each part comes from and how it is checked against Iroha.

use ml_dsa::{MlDsa65, MlDsa87};
use zeroize::Zeroizing;

mod algorithm;
mod bls;
pub mod c;
#[cfg(feature = "jni")]
mod java;
mod lattice;
mod rng;
mod signature;
mod sm2;

pub use algorithm::Algorithm;
pub(crate) use algorithm::{Error, ParseError};
use bls::Kind;
use signature::gost;

/// Length of the secret of an account.
pub const SEED_BYTES: usize = 32;
/// Enough for the longest public key and signature of any algorithm.
pub const MAX_OUTPUT_BYTES: usize = 8192;

/// The stack of one call. ML-DSA needs several hundred KiB, and a background thread of iOS has 512 in all.
const STACK_BYTES: usize = 8 << 20;

/// Why a call returned no result. The numbers are part of the interface.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Failure {
    /// The tag names no algorithm of this library.
    Algorithm = -1,
    /// The secret has the wrong length or is all zero, or a pointer is missing.
    Input = -2,
    /// The key is not valid, or no key pair exists for this secret.
    Key = -3,
    /// The signature does not verify.
    Signature = -4,
    /// The output buffer is too small.
    Space = -5,
    /// An unexpected fault inside the library.
    Internal = -6,
}

fn algorithm(tag: u8) -> Result<Algorithm, Failure> {
    Algorithm::ALL.into_iter().find(|a| *a as u8 == tag).ok_or(Failure::Algorithm)
}

fn checked(seed: &[u8]) -> Result<Zeroizing<[u8; SEED_BYTES]>, Failure> {
    let seed = Zeroizing::new(<[u8; SEED_BYTES]>::try_from(seed).map_err(|_| Failure::Input)?);
    if seed.iter().all(|byte| *byte == 0) { Err(Failure::Input) } else { Ok(seed) }
}

/// Runs `work` on a thread of its own with room for every algorithm, however little the caller has left.
fn with_room<T: Send>(work: impl FnOnce() -> Result<T, Failure> + Send) -> Result<T, Failure> {
    std::thread::scope(|scope| {
        let thread = std::thread::Builder::new().stack_size(STACK_BYTES).spawn_scoped(scope, work);
        thread.map_err(|_| Failure::Internal)?.join().unwrap_or(Err(Failure::Internal))
    })
}

/// The public key payload, as it stands in Iroha's addresses and transactions.
pub fn public_key(tag: u8, seed: &[u8]) -> Result<Vec<u8>, Failure> {
    with_room(|| make_public_key(tag, seed))
}

/// Signs `message` and returns the signature only after it verified against the account's own key.
pub fn sign(tag: u8, seed: &[u8], message: &[u8]) -> Result<Vec<u8>, Failure> {
    with_room(|| make_signature(tag, seed, message))
}

/// Checks that `public_key` is a valid key of the algorithm. Its length alone does not tell.
pub fn check_key(tag: u8, public_key: &[u8]) -> Result<(), Failure> {
    with_room(|| key_is_valid(tag, public_key))
}

/// Checks a signature.
pub fn verify(tag: u8, public_key: &[u8], message: &[u8], signature: &[u8]) -> Result<(), Failure> {
    with_room(|| signature_is_valid(tag, public_key, message, signature))
}

fn make_public_key(tag: u8, seed: &[u8]) -> Result<Vec<u8>, Failure> {
    let algorithm = algorithm(tag)?;
    let seed = checked(seed)?;
    let seed = seed.as_slice();
    match algorithm {
        Algorithm::BlsNormal => bls::public_key(Kind::Normal, seed),
        Algorithm::BlsSmall => bls::public_key(Kind::Small, seed),
        Algorithm::MlDsa => lattice::ml_dsa_public_key::<MlDsa65>(seed),
        Algorithm::MlDsa87 => lattice::ml_dsa_public_key::<MlDsa87>(seed),
        Algorithm::Sm2 => sm2::public_key(seed),
        Algorithm::AigisSig2Sm3 => lattice::aigis_public_key(seed),
        Algorithm::Gost3410_2012_256ParamSetA
        | Algorithm::Gost3410_2012_256ParamSetB
        | Algorithm::Gost3410_2012_256ParamSetC
        | Algorithm::Gost3410_2012_512ParamSetA
        | Algorithm::Gost3410_2012_512ParamSetB => gost::generate_seeded_keypair(algorithm, seed)
            .map(|(public, _)| public.as_bytes().to_vec())
            .map_err(|_| Failure::Key),
    }
}

fn make_signature(tag: u8, seed: &[u8], message: &[u8]) -> Result<Vec<u8>, Failure> {
    let public = make_public_key(tag, seed)?;
    let algorithm = algorithm(tag)?;
    let signature = match algorithm {
        Algorithm::BlsNormal => bls::sign(Kind::Normal, seed, message),
        Algorithm::BlsSmall => bls::sign(Kind::Small, seed, message),
        Algorithm::MlDsa => lattice::ml_dsa_sign::<MlDsa65>(seed, message),
        Algorithm::MlDsa87 => lattice::ml_dsa_sign::<MlDsa87>(seed, message),
        Algorithm::Sm2 => sm2::sign(seed, message),
        Algorithm::AigisSig2Sm3 => lattice::aigis_sign(seed, message),
        Algorithm::Gost3410_2012_256ParamSetA
        | Algorithm::Gost3410_2012_256ParamSetB
        | Algorithm::Gost3410_2012_256ParamSetC
        | Algorithm::Gost3410_2012_512ParamSetA
        | Algorithm::Gost3410_2012_512ParamSetB => gost::generate_seeded_keypair(algorithm, seed)
            .and_then(|(_, private)| gost::sign(algorithm, message, &private))
            .map_err(|_| Failure::Key),
    }?;
    signature_is_valid(tag, &public, message, &signature)?;
    Ok(signature)
}

fn key_is_valid(tag: u8, public_key: &[u8]) -> Result<(), Failure> {
    let algorithm = algorithm(tag)?;
    match algorithm {
        Algorithm::BlsNormal => bls::check(Kind::Normal, public_key),
        Algorithm::BlsSmall => bls::check(Kind::Small, public_key),
        Algorithm::MlDsa => lattice::ml_dsa_check::<MlDsa65>(public_key),
        Algorithm::MlDsa87 => lattice::ml_dsa_check::<MlDsa87>(public_key),
        Algorithm::Sm2 => sm2::check(public_key),
        Algorithm::AigisSig2Sm3 => lattice::aigis_check(public_key),
        Algorithm::Gost3410_2012_256ParamSetA
        | Algorithm::Gost3410_2012_256ParamSetB
        | Algorithm::Gost3410_2012_256ParamSetC
        | Algorithm::Gost3410_2012_512ParamSetA
        | Algorithm::Gost3410_2012_512ParamSetB => {
            gost::validate_public_key(algorithm, public_key).map_err(|_| Failure::Key)
        }
    }
}

fn signature_is_valid(tag: u8, public_key: &[u8], message: &[u8], signature: &[u8]) -> Result<(), Failure> {
    let algorithm = algorithm(tag)?;
    match algorithm {
        Algorithm::BlsNormal => bls::verify(Kind::Normal, public_key, message, signature),
        Algorithm::BlsSmall => bls::verify(Kind::Small, public_key, message, signature),
        Algorithm::MlDsa => lattice::ml_dsa_verify::<MlDsa65>(public_key, message, signature),
        Algorithm::MlDsa87 => lattice::ml_dsa_verify::<MlDsa87>(public_key, message, signature),
        Algorithm::Sm2 => sm2::verify(public_key, message, signature),
        Algorithm::AigisSig2Sm3 => lattice::aigis_verify(public_key, message, signature),
        Algorithm::Gost3410_2012_256ParamSetA
        | Algorithm::Gost3410_2012_256ParamSetB
        | Algorithm::Gost3410_2012_256ParamSetC
        | Algorithm::Gost3410_2012_512ParamSetA
        | Algorithm::Gost3410_2012_512ParamSetB => {
            key_is_valid(tag, public_key)?;
            gost::verify_bytes(algorithm, message, signature, public_key).map_err(|_| Failure::Signature)
        }
    }
}

fn guarded<T>(work: impl FnOnce() -> Result<T, Failure>) -> Result<T, Failure> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(work)).unwrap_or(Err(Failure::Internal))
}
