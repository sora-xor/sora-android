# nexus-signing

Public keys, signatures and checks for the signing algorithms of Iroha that iOS and Android do not have
themselves: BLS12-381 (normal and small), ML-DSA-65 and -87, five GOST R 34.10-2012 parameter sets, SM2 and
Aigis-Sig2. The wallets keep their own code for Ed25519 and secp256k1; Android also keeps BouncyCastle for ML-DSA,
and iOS uses CryptoKit for it from iOS 26.

The same folder is in sora-ios (`VendorPackages/NexusSigning`) and sora-android (`xcrypto/src/main/rust`). It is
compiled from source in each app's build. No compiled file belongs in either repository.

## What a wallet hands over

One 32-byte secret per account, derived from the recovery phrase, on every call. The key pair follows from it as in
Iroha's `KeyPair::try_from_seed(secret, algorithm)`. The library keeps nothing and wipes its copies. An algorithm is
named by its tag in Iroha (`src/algorithm.rs`). `src/c.rs` is the C interface, whose header sora-ios keeps in
`NexusTransferCodec/Sources/CNexusSigning/include`, and `src/java.rs` the Java one.

Every call runs on a short-lived thread with a stack of its own: ML-DSA needs more than the 512 KiB that a
background thread of iOS has.

ML-DSA and GOST signatures use fresh randomness, as Iroha's account signatures do. BLS, SM2 and Aigis signatures are
deterministic.

## Where each part comes from

All of it follows hyperledger-iroha/iroha `c1fa3a7faf2db472da4ae9f7be703b75b6dfb256` (Apache-2.0).

| Part | Origin |
| --- | --- |
| `src/signature/gost.rs`, `src/signature/gost/` | Iroha's files, unchanged |
| `iroha_aigis/src/` | Iroha's crate, unchanged; only its `Cargo.toml` stands alone |
| `src/bls.rs` | the steps of Iroha's `signature/bls/`, on `blst`, without the arkworks libraries |
| `src/sm2.rs`, `src/lattice.rs`, `src/rng.rs` | the steps of Iroha's `sm.rs`, ML-DSA and Aigis key expansion and `rng.rs`, on the same crates |
| `src/lib.rs`, `src/c.rs`, `src/java.rs`, `src/algorithm.rs` | written for the wallets |

Every other crate is pinned by version and checksum in `Cargo.lock`. None of them ships compiled code.

## How it is checked

`cargo test --release` compares it with `reference.json`: public keys, messages and signatures that Iroha's own
library made from four secrets per algorithm. The public keys must be identical, Iroha's signatures must pass, the
deterministic signatures must be identical, the others must differ on each call, and changed input must fail.
The unit tests of both apps repeat this through their own code. To add an algorithm, or after a change in Iroha,
write a new `reference.json` from that release first.
