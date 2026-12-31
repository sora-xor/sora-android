//! ML-DSA (FIPS 204) and Aigis-Sig2 with SM3. Iroha expands the account's secret to the seed of each.

use hkdf::Hkdf;
use ml_dsa::{ExpandedSigningKey, KeyInit as _, MlDsa65, MlDsa87, MlDsaParams, Signature, VerifyingKey};
use rand_core::TryRng as _;
use sha2::Sha512;
use zeroize::Zeroizing;

use crate::Failure;

type Seed = Zeroizing<[u8; 32]>;

fn expand(salt: &[u8], info: &[u8], secret: &[u8]) -> Result<Seed, Failure> {
    let mut seed = Zeroizing::new([0; 32]);
    Hkdf::<Sha512>::new(Some(salt), secret).expand(info, seed.as_mut()).map_err(|_| Failure::Key)?;
    Ok(seed)
}

/// The two parameter sets of ML-DSA that Iroha has.
pub trait Set: MlDsaParams {
    const INFO: &'static [u8];
}

impl Set for MlDsa65 {
    const INFO: &'static [u8] = b"iroha:ml-dsa:fips204:keypair";
}

impl Set for MlDsa87 {
    const INFO: &'static [u8] = b"iroha:ml-dsa-87:fips204:keypair";
}

fn ml_dsa_key<P: Set>(secret: &[u8]) -> Result<ExpandedSigningKey<P>, Failure> {
    let seed = expand(b"iroha:ml-dsa:keygen:v1", P::INFO, secret)?;
    Ok(ExpandedSigningKey::<P>::from_seed(&(*seed).into()))
}

pub fn ml_dsa_public_key<P: Set>(secret: &[u8]) -> Result<Vec<u8>, Failure> {
    Ok(ml_dsa_key::<P>(secret)?.verifying_key().encode().to_vec())
}

/// Signs with fresh randomness, as Iroha does for accounts. FIPS 204 also allows none, but then a
/// fault or a side channel of the device reveals more. A failing source of randomness is refused.
pub fn ml_dsa_sign<P: Set>(secret: &[u8], message: &[u8]) -> Result<Vec<u8>, Failure> {
    let key = ml_dsa_key::<P>(secret)?;
    let mut coins = Zeroizing::new([0; 32]);
    rand::rngs::SysRng.try_fill_bytes(coins.as_mut()).map_err(|_| Failure::Internal)?;
    if coins.iter().all(|byte| *byte == 0) {
        return Err(Failure::Internal);
    }
    // FIPS 204, algorithm 2: 0 for the pure variant, then the length of the empty context.
    Ok(key.sign_internal(&[&[0, 0], message], &(*coins).into()).encode().to_vec())
}

fn ml_dsa_read<P: Set>(public_key: &[u8]) -> Result<VerifyingKey<P>, Failure> {
    if public_key.iter().all(|byte| *byte == 0) {
        return Err(Failure::Key);
    }
    VerifyingKey::<P>::new_from_slice(public_key).map_err(|_| Failure::Key)
}

pub fn ml_dsa_check<P: Set>(public_key: &[u8]) -> Result<(), Failure> {
    ml_dsa_read::<P>(public_key).map(|_| ())
}

pub fn ml_dsa_verify<P: Set>(public_key: &[u8], message: &[u8], signature: &[u8]) -> Result<(), Failure> {
    let key = ml_dsa_read::<P>(public_key)?;
    let signature = Signature::<P>::try_from(signature).map_err(|_| Failure::Signature)?;
    if key.verify_with_context(message, &[], &signature) { Ok(()) } else { Err(Failure::Signature) }
}

fn aigis_seed(secret: &[u8]) -> Result<Seed, Failure> {
    expand(b"iroha:aigis-sig2-sm3:keygen:v1", b"iroha:aigis-sig2-sm3:keypair", secret)
}

pub fn aigis_public_key(secret: &[u8]) -> Result<Vec<u8>, Failure> {
    iroha_aigis::public_key(&*aigis_seed(secret)?).map(|key| key.to_vec()).ok_or(Failure::Key)
}

pub fn aigis_sign(secret: &[u8], message: &[u8]) -> Result<Vec<u8>, Failure> {
    iroha_aigis::sign(&*aigis_seed(secret)?, message).map(|s| s.to_vec()).ok_or(Failure::Signature)
}

pub fn aigis_check(public_key: &[u8]) -> Result<(), Failure> {
    if iroha_aigis::valid_public_key(public_key) { Ok(()) } else { Err(Failure::Key) }
}

pub fn aigis_verify(public_key: &[u8], message: &[u8], signature: &[u8]) -> Result<(), Failure> {
    aigis_check(public_key)?;
    if iroha_aigis::verify(public_key, message, signature) { Ok(()) } else { Err(Failure::Signature) }
}
