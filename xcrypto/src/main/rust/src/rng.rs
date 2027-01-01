//! The seed stream of Iroha's `rng.rs`.

use rand_chacha::ChaCha20Rng;
use rand_core::SeedableRng;
use sha2::{Digest, Sha256};
use zeroize::Zeroize;

/// ChaCha20 keyed with SHA-256 of the seed.
pub fn rng_from_seed_slice(seed: &[u8]) -> ChaCha20Rng {
    let mut key: [u8; 32] = Sha256::digest(seed).into();
    let rng = ChaCha20Rng::from_seed(key);
    key.zeroize();
    rng
}
