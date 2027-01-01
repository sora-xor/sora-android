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

The wallet supports Ed25519, secp256k1, ML-DSA-65 and ML-DSA-87. The Taira network
started on 2026-12-22 has admitted all of them since block 20,593.

A Taira address is a 50-byte commitment to the public key, 69 characters for every
algorithm. It begins with `testR` for ML-DSA-87 and with `testQ` for the other three.
The key itself travels in the transaction's authority witness. Addresses from before
2026-12-11 (`testu…`) held the key. The network refuses them, so the wallet shows
and pays the current address of the same key instead. Minamoto still uses the older
layout. The
[provenance file](config/taira-portable-codec-provenance.json) names the Iroha
revision whose vectors the tests compare.

For ML-DSA, the wallet checks the chain policy from `iroha.parameters.get`
and the node’s signing algorithms and
curve IDs from `iroha.node.capabilities`. Both must admit the chosen variant.
An upgraded Taira can retain its original `crypto_manifest_meta` alongside a
committed `crypto_admission_policy_v1`. The wallet follows the committed policy
when present. A malformed or out-of-order V1 list blocks ML-DSA until the wallet
can verify a valid response. Only a chain without V1 uses the legacy manifest.

The opt-in tests check all four wallet algorithms on public Taira and read XOR
balances and activity for a test address of each. They never submit a transaction.
Run them from the Android project directory. `taira.sora.org` takes only TLS 1.3.

```sh
SORA_LIVE_TAIRA_READS=1 ./gradlew :common:testProductionDebugUnitTest --tests '*NexusLiveTairaReadTest' --rerun
```

**Check again** refreshes those answers. The wallet checks again before saving
a new ML-DSA address and before sending to or from one. If admission changes,
the saved key and history remain recoverable while sending and receiving are
disabled for that key. Copy long ML-DSA addresses of Minamoto as text. IrohaConnect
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
