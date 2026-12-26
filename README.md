# SORA Wallet Android

Build and validate locally with JDK 17 and Android SDK 36:

```sh
./gradlew --dependency-verification=strict :app:assembleProductionDebug
./gradlew --dependency-verification=strict testProductionDebugUnitTest :app:lintProductionDebug
```

See [local validation helpers](scripts/README.md) and the
[release checklist](docs/release-3.9.0/RELEASE-CHECKLIST.md) for emulator tests, signing
inputs, dependency checks and release artifact validation.

## Encrypted preference compatibility

This checkout writes nonempty encrypted preferences in the `v3:` format.
The [reader and writer](common/src/main/java/jp/co/soramitsu/common/util/EncryptionUtil.kt)
use the exact preference name, including the account suffix. Imports
and repairs must encrypt each value for its final destination. Copying
a v3 value to another field makes it unreadable. Keep empty strings as
empty sentinels. Reads leave v2 and older CBC records in place.

**An older APK cannot read a newly written v3 PIN or credential.**
If rollback is required, include the v3 reader in the rollback build
before enabling this writer in a release. A pre-upgrade backup cannot
recover subsequent changes. The preference format is independent of
the database version and the exported wallet file format.

## SORA Nexus signing keys

Open the network’s XOR asset or Receive page and choose **Compare keys**. Each key
has its own address, funds and history. Switching affects only this wallet on this
network and moves no funds. A fresh restore starts with Ed25519. Use the same
12- or 24-word recovery phrase and select the original key type on each network
to return to its address.

Taira supports Ed25519, secp256k1, ML-DSA-65 and ML-DSA-87. Taira enabled
ML-DSA-65 (`ml-dsa`, curve 2) at [block 21,758](https://taira.sora.org/v1/pipeline/transactions/status?hash=e6899d51d7d2865adfb11974c597bd2d20e3ec856f6c909645a9556baad2f6b3)
and ML-DSA-87 (`ml-dsa-87`, curve 16) at [block 21,765](https://taira.sora.org/v1/pipeline/transactions/status?hash=72c6e76837de6372997cfe218bb3de2bc3d893a2469223b8c83655d8e73e7fc3).

For ML-DSA, the wallet checks the chain policy from `iroha.parameters.get`
and the node’s signing algorithms and
curve IDs from `iroha.node.capabilities`. Both must admit the chosen variant.
An upgraded Taira can retain its original `crypto_manifest_meta` alongside a
committed `crypto_admission_policy_v1`. The wallet follows the committed policy
when present. A malformed or out-of-order V1 list blocks ML-DSA until the wallet
can verify a valid response. Only a chain without V1 uses the legacy manifest.

The opt-in tests check all four wallet algorithms on public Taira and read XOR
balances and activity for both long ML-DSA test addresses. They never submit
a transaction. Run them from the Android project directory.

```sh
SORA_LIVE_TAIRA_READS=1 ./gradlew :common:testProductionDebugUnitTest --tests '*NexusLiveTairaReadTest' --rerun
```

**Check again** refreshes those answers. The wallet checks again before saving
a new ML-DSA address and before sending to or from one. If admission changes,
the saved key and history remain recoverable while sending and receiving are
disabled for that key. Copy long ML-DSA addresses as text. IrohaConnect
requires Ed25519. SORA Nexus production (Minamoto) remains address-only before
launch.

For reproducible derivation, the wallet uses the BIP-39 seed with an empty
passphrase and hardened SLIP-0010 children rooted at `ed25519 seed` for all four
algorithms. The network base is `m/44'/617'/0'/0'` on Minamoto and
`m/44'/617'/1'/0'` on Taira. Each path yields a 32-byte child key.

| Algorithm | Path | How the child key is used |
| --- | --- | --- |
| Ed25519 | Base | Ed25519 seed, unchanged for existing wallets |
| secp256k1 | Base + `/1'` | Validated big-endian private scalar, compressed public key |
| ML-DSA-65 | Base + `/4'` | HKDF info `iroha:ml-dsa:fips204:keypair` |
| ML-DSA-87 | Base + `/11'` | HKDF info `iroha:ml-dsa-87:fips204:keypair` |

Both ML-DSA variants use HKDF-SHA512 with salt `iroha:ml-dsa:keygen:v1` to
derive the 32-byte FIPS 204 key generation seed. See the
[cross-platform test vectors](common/src/test/java/jp/co/soramitsu/common/nexus/NexusMlDsaTest.kt).

## License

First-party SORA Wallet code is licensed under [Apache-2.0](LICENSE).
Third-party components retain their own licenses. See [NOTICE](NOTICE)
for copyright and attribution information.
