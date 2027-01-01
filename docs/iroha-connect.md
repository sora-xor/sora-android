# Android Connect on reset Taira

This wallet speaks the Iroha Connect protocol from Iroha revision
`62e814e6766f34e40692cf2e38c753e23c4ff565`. Connect uses only
`https://taira.sora.org` and
`hash:2536F59628AD89451C8B54A43AD37D59C7A002381D38041A682624624FFAEE5B#21F5`.
Both come from `TairaTestnetContract` in
`common/src/main/java/jp/co/soramitsu/common/nexus/NexusNetwork.kt`. A link that
names another id or another address is refused.
The local Taira wallet record supplies the verified Ed25519 derivation path,
key and address. The address is the test I105 spelling of the account's
50-byte ID, which commits to that key. The wallet's own transfers use the
same network and the same account.

## Pairing and authentication

The app key is a 1,184-byte ML-KEM-768 public key. A version 1 link must carry
it as `app_pk`. A version 2 link, which websites show as a QR code because it
is much shorter, must not. For both versions the wallet uses only the key in
the Open frame, and only if the frame names the link's network and `sid` is
BLAKE2b-256 of `iroha-connect|sid|ml-kem-768|`, the network, that key and the
nonce. A relay therefore cannot put in a key of its own, and no approval is
sent before this check.

A version 2 link must carry `s`, a pairing secret of 16 bytes as unpadded
base64url. A version 1 link must not. The approval of a version 2 link proves
that the wallet read this link. The wallet builds the approval preimage as for
version 1 and takes its HMAC-SHA256 under the secret, with
`iroha-connect|pairing|v1|` before the preimage. The result goes into the
sign-in proof of the approval as `nonce`, with `domain`
`iroha-connect|pairing|v1` and `-` for the other texts. The signed preimage
then holds the BLAKE2b-256 hash of that proof as `proof`, directly before
`relay_auth`. The secret stays in memory. No frame, log or error holds it.
`common/src/test/resources/irohaconnect/pairing_vectors.json` comes from
Iroha and fixes every byte.

Pairing checks the requested network and node, session ID, Open frame,
scopes and selected wallet. Each signing action requires a new PIN approval.
"Connect" and "Sign" are enabled once the request has been in front for a
second. A second link does not replace a request or a connection: the screen
says that it was not opened.
The wallet grants raw requests only alongside `sign_transaction`, with
`sign_raw` second, no events and the single resource
`iroha:torii:canonical-request:v1`. A transaction permission alone never
grants request authentication.

After pairing with this scope the screen shows the public off-chain key.
The corresponding seed is HKDF-SHA256 over the controller seed, with the
32 network bytes as salt and UTF-8 `sora-wallet:connect:offchain:v1` as info.
The public key must already be registered on this network with
`SetAccountSigningKeyV1` before Uranai can authenticate. The wallet never
installs or replaces a registration. It reads the current key and generation
at `GET /v1/accounts/{account_id}/signing-key` on every approved raw request
and refuses a missing, changed or unreadable key.

The wallet accepts canonical network-bound POST authentication messages for
`/v1/contracts/view`, `/v1/contracts/call`, `/v1/contracts/call/batch/prepare`
and `/v1/fees/quote` with an empty query. The review shows the body SHA-256
because the Connect request contains only that digest of the body. The
off-chain signature binds purpose 2, the network, the committed account, the
key generation, the domain and the request bytes.

## Transaction review

A purchase contains one global XOR transfer followed by one
Uranai `buy` in the same batch. The wallet checks the sender, vault derived
from the universal contract address, reviewed code and ABI hashes, argument
record and schema, canonical batch binding, optional simple source label,
authority-paid XOR fee caps, gas limit and validity interval. Only ordered,
unique Nexus and pipeline gas charges are accepted. Each cap must be
positive and use at most nine decimal places. A missing component permits no
charge of that kind under the pinned validator's `validate_signed_charge_limits`.
The screen adds both caps exactly to show the maximum total debit. The entire
unsigned payload must fit within 16 KiB. Market IDs are limited to ASCII
letters, digits, dots, hyphens and underscores. Unknown fields, attachments,
sponsors, unsigned hints, arbitrary transaction digests and other calls
cannot be approved.

Verify the displayed contract address against the deployed release. The
reviewed code can be deployed at multiple valid addresses. The screen shows
the exact address and derived vault for this purchase. The Ed25519 controller
signs the marked BLAKE2b-256 digest of the original, fully reviewed bytes.

A sale requires exactly one call to `sell`. The wallet checks the sell
argument schema, the share count, the positive minimum XOR proceeds and
the canonical single-call binding. The review shows proceeds before fees.
Only fees can debit the seller’s XOR. A funding instruction, second call
or zero minimum blocks approval.

Orders preserve the full positive signed 512-bit range for shares and
minimum proceeds. A purchase still caps the XOR input at 2^53 − 1.

## Bridge transfers

The TONSWAP bridge will lock XOR and KUSD on the next Taira network, which is not
founded yet. `HAS_BRIDGE` in `TairaTestnetContract` says whether the wallet's network
has the bridge. It is `false`, and the wallet refuses every bridge transfer. Set it to
`true` together with the id and the address of the new network, in the same file.
Nothing else changes.

With the bridge the wallet signs Uranai orders and bridge transfers on the same network.
Each has its own reader, which accepts only a whole transaction of its kind: an order is
a batch of instructions and calls, and a transfer a list with one instruction. Anything
that is not exactly one of the two is refused, a mixture too. The title of the review
says which one it is.

A bridge transfer is a transaction with exactly one `RecordSccpMessage`. The route's
tag decides the token and the destination, so no request can show another one:

| Tag | Token | Destination | Recipient |
| --- | --- | --- | --- |
| 69 | XOR | TON Testnet | workchain 0, not bounceable |
| 70 | KUSD | TON Testnet | workchain 0, not bounceable |
| 71 | XOR | Solana Testnet | Base58 |
| 72 | XOR | Ethereum Sepolia Testnet | EIP-55 |

The wallet decodes the bytes that it signs and shows the amount, token, destination,
recipient and largest fee. It refuses every other tag, a second instruction, metadata,
a sponsor, a wrong checksum, any missing or extra byte, an amount that the
destination cannot count in 10^-9 and a recipient that the bridge cannot pay. The first
limit of 1,000 for one transfer is only mentioned, because the SORA Parliament can change it.
`bridge-transfer.json` holds transfers from the website's own encoder with a made-up network id.
The JVM peer below signs bridge transfers with `-Dconnect.test.bridge=true`.

## Local tests

With the Android SDK, Java 17 toolchain and dependencies cached, run from
the Android directory using a Gradle-compatible JVM.

```sh
./gradlew --offline :common:testProductionReleaseUnitTest --tests '*IrohaConnect*' --tests '*IrohaAddress*'
./gradlew --offline :app:testProductionDebugUnitTest --tests '*IrohaConnect*'
./gradlew --offline :app:compileProductionDebugAndroidTestKotlin
./gradlew --offline :app:assembleProductionDebug
```

For an isolated JVM peer run `./gradlew --offline --quiet :common:connectInterop`.
Feed a wallet invitation on the first line and standard Base64 binary frames
one per line. Each response is a Base64 line. The test peer uses only the
published fixture seed from Uranai's `apps/web/src/lib/irohaBatch.test.ts`,
generation 1 and a test clock of 1800000000000 ms. It handles test prompts
directly and never opens a transport, reads wallet storage or queries Torii.
The fixture `common/src/test/resources/irohaconnect/uranai-buy.bin` is the
unsigned payload emitted by the Uranai TypeScript batch builder at that time.
The app test fixture `app/src/test/resources/irohaconnect/vm-buy.bin` uses
the same builder with the public test mnemonic in the view-model test.
That test updates the creation timestamp to the current time before review.


The unsigned `uranai-sell.bin` fixture uses the same public test account and
clock with a sale of seven shares on outcome index 1 and a floor of four
XOR. The `uranai-sell-zero-floor.bin` fixture changes the floor to zero
and recomputes the binding to check that the wallet still refuses.
